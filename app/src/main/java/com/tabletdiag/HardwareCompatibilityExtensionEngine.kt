package com.tabletdiag

import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private fun <T> extensionListCopy(items: Collection<T>): List<T> =
    Collections.unmodifiableList(ArrayList(items))

/** Only checksum/schema admission is verified; no hardware or publisher is verified. */
class ExtensionFrameworkSnapshot internal constructor(
    statuses: Map<String, ExtensionPackStatus>,
    enabledManifests: List<ExtensionPackManifest>
) {
    val packStatuses: Map<String, ExtensionPackStatus> =
        Collections.unmodifiableMap(LinkedHashMap(statuses))
    val enabledPacks: List<ExtensionPackManifest> = extensionListCopy(enabledManifests)
    val candidateProfiles: List<DeclarativeDeviceProfile> =
        extensionListCopy(enabledPacks.flatMap { it.deviceProfiles })
    val protocolRules: List<DeclarativeProtocolRule> =
        extensionListCopy(enabledPacks.flatMap { it.protocolRules })
    val controlBlueprints: List<DeclarativeControlBlueprint> =
        extensionListCopy(enabledPacks.flatMap { it.controlBlueprints })
}

/**
 * Inert, in-memory declarative registry. No executable extension loading, transport
 * operations, authorization changes, or downstream device verification.
 */
class HardwareCompatibilityExtensionEngine(
    private val maxPacks: Int = 32,
    private val maxItemsPerPack: Int = 256
) {
    init {
        require(maxPacks in 1..128)
        require(maxItemsPerPack in 1..1024)
    }

    private val mutex = Mutex()
    private val manifests = LinkedHashMap<String, ExtensionPackManifest>()
    private val statuses = LinkedHashMap<String, ExtensionPackStatus>()
    private val mutableSnapshot = MutableStateFlow(ExtensionFrameworkSnapshot(emptyMap(), emptyList()))
    val snapshot: StateFlow<ExtensionFrameworkSnapshot> = mutableSnapshot.asStateFlow()

    private fun boundedText(value: String) = value.length <= 4096
    private fun boundedStrings(values: Collection<String>) =
        values.size <= maxItemsPerPack && values.all(::boundedText)

    private fun withinLimits(m: ExtensionPackManifest): Boolean =
        listOf(m.packId, m.displayName, m.version).all(::boundedText) &&
        m.deviceProfiles.size.toLong() + m.protocolRules.size + m.controlBlueprints.size <= maxItemsPerPack &&
        m.deviceProfiles.all {
            boundedText(it.profileId) && boundedText(it.hardwareFamily) &&
            boundedStrings(it.matchingVidPids) && boundedStrings(it.capabilities) &&
            boundedStrings(it.limitations) && it.candidateBaudRates.size <= maxItemsPerPack &&
            (it.defaultCandidateFraming?.let(::boundedText) ?: true)
        } && m.protocolRules.all {
            boundedText(it.ruleId) && boundedText(it.protocolName) &&
            boundedText(it.lineDelimiter) && boundedStrings(it.errorTokens)
        } && m.controlBlueprints.all {
            boundedText(it.blueprintId) && boundedText(it.title) && boundedText(it.commandToken)
        }

    private fun validate(m: ExtensionPackManifest): ExtensionPackStatus = when {
        m.schemaVersion != EXTENSION_PACK_SCHEMA_VERSION -> ExtensionPackStatus.REJECTED_SCHEMA_UNSUPPORTED
        !withinLimits(m) -> ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY
        !m.verifyChecksum() -> ExtensionPackStatus.REJECTED_CHECKSUM_INVALID
        m.grantsSecurityBypass || m.controlBlueprints.any {
            it.riskTier != OperationRiskTier.READ_ONLY && !it.requiresExplicitConfirmation
        } -> ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY
        else -> ExtensionPackStatus.ENABLED_VERIFIED
    }

    private fun publish() {
        val enabled = manifests.values.filter {
            statuses[it.packId] == ExtensionPackStatus.ENABLED_VERIFIED
        }
        mutableSnapshot.value = ExtensionFrameworkSnapshot(statuses, enabled)
    }

    /**
     * Rejects new IDs when full, without evicting active packs. Rejected replacement
     * of an existing ID removes its old active content (fail closed).
     */
    suspend fun registerExtensionPack(manifest: ExtensionPackManifest): ExtensionPackStatus = mutex.withLock {
        val id = manifest.packId
        if (!boundedText(id) || (id !in statuses && statuses.size >= maxPacks)) {
            return@withLock ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY
        }
        val result = validate(manifest)
        val status = if (result == ExtensionPackStatus.ENABLED_VERIFIED &&
            statuses[id] == ExtensionPackStatus.DISABLED_BY_USER)
            ExtensionPackStatus.DISABLED_BY_USER else result
        if (result == ExtensionPackStatus.ENABLED_VERIFIED) manifests[id] = manifest
        else manifests.remove(id)
        statuses[id] = status
        publish()
        status
    }

    suspend fun enablePack(packId: String): ExtensionPackStatus? = mutex.withLock {
        val manifest = manifests[packId] ?: return@withLock statuses[packId]
        val result = validate(manifest)
        statuses[packId] = result
        if (result != ExtensionPackStatus.ENABLED_VERIFIED) manifests.remove(packId)
        publish()
        result
    }

    suspend fun disablePack(packId: String): ExtensionPackStatus? = mutex.withLock {
        if (packId !in manifests) return@withLock statuses[packId]
        statuses[packId] = ExtensionPackStatus.DISABLED_BY_USER
        publish()
        ExtensionPackStatus.DISABLED_BY_USER
    }

    suspend fun removePack(packId: String): Boolean = mutex.withLock {
        manifests.remove(packId)
        val removed = statuses.remove(packId) != null
        if (removed) publish()
        removed
    }

    /** VID/PID matching is a hint only, never verified downstream identity. */
    suspend fun findCandidateProfilesForVidPid(vidPid: String): List<DeclarativeDeviceProfile> = mutex.withLock {
        if (!vidPid.matches(Regex("[0-9A-Fa-f]{4}:[0-9A-Fa-f]{4}"))) return@withLock emptyList()
        extensionListCopy(mutableSnapshot.value.candidateProfiles.filter { profile ->
            profile.matchingVidPids.any { it.equals(vidPid, ignoreCase = true) }
        })
    }
}
