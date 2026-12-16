package com.tabletdiag

import java.util.Collections
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest

const val EXTENSION_PACK_SCHEMA_VERSION = 1

enum class ExtensionPackStatus {
    ENABLED_VERIFIED, DISABLED_BY_USER, REJECTED_CHECKSUM_INVALID,
    REJECTED_SCHEMA_UNSUPPORTED, REJECTED_UNSAFE_CAPABILITY
}

private fun extensionText(value: String) =
    value.isNotBlank() && value.none { it.isISOControl() }
private fun <T> frozenList(values: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))
private fun <T> frozenSet(values: Set<T>): Set<T> =
    Collections.unmodifiableSet(LinkedHashSet(values))

/** Declarative matching hints only; never evidence of a verified downstream device. */
class DeclarativeDeviceProfile(
    val profileId: String,
    val hardwareFamily: String,
    matchingVidPids: Set<String>,
    candidateBaudRates: List<Int>,
    val defaultCandidateFraming: String?,
    capabilities: Set<String>,
    limitations: List<String>
) {
    val matchingVidPids = frozenSet(matchingVidPids)
    val candidateBaudRates = frozenList(candidateBaudRates)
    val capabilities = frozenSet(capabilities)
    val limitations = frozenList(limitations)
    init {
        require(extensionText(profileId) && extensionText(hardwareFamily))
        require(this.matchingVidPids.all { it.matches(Regex("[0-9A-Fa-f]{4}:[0-9A-Fa-f]{4}")) })
        require(this.candidateBaudRates.all { it > 0 })
        require(defaultCandidateFraming == null || extensionText(defaultCandidateFraming))
        require(this.capabilities.all(::extensionText) && this.limitations.all(::extensionText))
    }
}

class DeclarativeProtocolRule(
    val ruleId: String,
    val protocolName: String,
    val encodingFormat: FrameEncodingFormat,
    val lineDelimiter: String,
    errorTokens: Set<String>
) {
    val errorTokens = frozenSet(errorTokens)
    init {
        require(extensionText(ruleId) && extensionText(protocolName))
        require(lineDelimiter.length <= 16)
        require(this.errorTokens.all(::extensionText))
    }
}

/** A command token is inert metadata, not an executable command or authorization. */
class DeclarativeControlBlueprint(
    val blueprintId: String,
    val title: String,
    val commandToken: String,
    val riskTier: OperationRiskTier,
    val requiresExplicitConfirmation: Boolean
) {
    init {
        require(listOf(blueprintId, title, commandToken).all(::extensionText))
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
    }
}

/** Checksum integrity is not publisher authentication or permission to execute. */
class ExtensionPackManifest(
    val packId: String,
    val displayName: String,
    val version: String,
    val schemaVersion: Int,
    deviceProfiles: List<DeclarativeDeviceProfile>,
    protocolRules: List<DeclarativeProtocolRule>,
    controlBlueprints: List<DeclarativeControlBlueprint>,
    val canonicalSha256: String,
    val grantsSecurityBypass: Boolean = false
) {
    val deviceProfiles = frozenList(deviceProfiles)
    val protocolRules = frozenList(protocolRules)
    val controlBlueprints = frozenList(controlBlueprints)
    init {
        require(listOf(packId, displayName, version).all(::extensionText))
        require(schemaVersion > 0)
        require(!grantsSecurityBypass)
        require(canonicalSha256.matches(Regex("[0-9a-f]{64}")))
        require(this.deviceProfiles.map { it.profileId }.distinct().size == this.deviceProfiles.size)
        require(this.protocolRules.map { it.ruleId }.distinct().size == this.protocolRules.size)
        require(this.controlBlueprints.map { it.blueprintId }.distinct().size == this.controlBlueprints.size)
        require(this.controlBlueprints.all { it.riskTier == OperationRiskTier.READ_ONLY || it.requiresExplicitConfirmation })
    }

    fun computeCanonicalSha256(): String = canonicalSha256(
        packId, displayName, version, schemaVersion, deviceProfiles, protocolRules,
        controlBlueprints, grantsSecurityBypass
    )

    fun verifyChecksum(): Boolean = MessageDigest.isEqual(
        canonicalSha256.toByteArray(Charsets.US_ASCII),
        computeCanonicalSha256().toByteArray(Charsets.US_ASCII)
    )

    companion object {
        fun canonicalSha256(
            packId: String, displayName: String, version: String, schemaVersion: Int,
            deviceProfiles: List<DeclarativeDeviceProfile>,
            protocolRules: List<DeclarativeProtocolRule>,
            controlBlueprints: List<DeclarativeControlBlueprint>,
            grantsSecurityBypass: Boolean = false
        ): String {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun field(s: String) { out.writeInt(s.length); out.writeChars(s) }
                fun strings(values: Collection<String>) {
                    out.writeInt(values.size); values.forEach { field(it) }
                }
                field("StudioBox.ExtensionPack.v1")
                field(packId); field(displayName); field(version)
                out.writeInt(schemaVersion); out.writeBoolean(grantsSecurityBypass)
                out.writeInt(deviceProfiles.size)
                deviceProfiles.sortedBy { it.profileId }.forEach {
                    field(it.profileId); field(it.hardwareFamily)
                    strings(it.matchingVidPids.sorted())
                    out.writeInt(it.candidateBaudRates.size)
                    it.candidateBaudRates.forEach { rate -> out.writeInt(rate) }
                    out.writeBoolean(it.defaultCandidateFraming != null)
                    it.defaultCandidateFraming?.let { framing -> field(framing) }
                    strings(it.capabilities.sorted()); strings(it.limitations)
                }
                out.writeInt(protocolRules.size)
                protocolRules.sortedBy { it.ruleId }.forEach {
                    field(it.ruleId); field(it.protocolName); field(it.encodingFormat.name)
                    field(it.lineDelimiter); strings(it.errorTokens.sorted())
                }
                out.writeInt(controlBlueprints.size)
                controlBlueprints.sortedBy { it.blueprintId }.forEach {
                    field(it.blueprintId); field(it.title); field(it.commandToken)
                    field(it.riskTier.name); out.writeBoolean(it.requiresExplicitConfirmation)
                }
            }
            return MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun create(
            packId: String, displayName: String, version: String, schemaVersion: Int,
            deviceProfiles: List<DeclarativeDeviceProfile>,
            protocolRules: List<DeclarativeProtocolRule>,
            controlBlueprints: List<DeclarativeControlBlueprint>
        ): ExtensionPackManifest {
            val profiles = frozenList(deviceProfiles)
            val rules = frozenList(protocolRules)
            val controls = frozenList(controlBlueprints)
            return ExtensionPackManifest(packId, displayName, version, schemaVersion,
                profiles, rules, controls, canonicalSha256(packId, displayName, version,
                    schemaVersion, profiles, rules, controls))
        }
    }
}
