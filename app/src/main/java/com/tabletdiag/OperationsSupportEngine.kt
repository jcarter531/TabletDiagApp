package com.tabletdiag

import java.security.MessageDigest
import java.util.Collections
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Offline metadata registry; never downloads, launches, or authorizes a tool. */
class OperationsSupportEngine(private val maxDependencies: Int = 128) {
    init { require(maxDependencies in 1..1024) }
    private val mutex = Mutex()
    private val dependencies = LinkedHashMap<String, ToolDependencyStatus>()
    private val mutableStatuses = MutableStateFlow<List<ToolDependencyStatus>>(emptyList())
    val dependencyStatuses: StateFlow<List<ToolDependencyStatus>> = mutableStatuses.asStateFlow()

    /**
     * Evidence is supplied by the local discovery layer. expectedSha256 must come
     * from a trusted local manifest, not from the binary being evaluated.
     * Verification describes the supplied bytes only, not future execution safety.
     */
    suspend fun evaluateDependency(
        toolId: String, displayName: String, category: String,
        builtIn: Boolean = false, builtInReady: Boolean = false,
        requiresPrivilege: Boolean = false, privilegeAvailable: Boolean = false,
        binaryBytes: ByteArray? = null, expectedSha256: String? = null,
        versionSummary: String = ""
    ): ToolDependencyStatus = mutex.withLock {
        require(toolId in dependencies || dependencies.size < maxDependencies)
        val availability = when {
            requiresPrivilege && !privilegeAvailable -> DependencyAvailability.UNAVAILABLE_PRIVILEGE_REQUIRED
            builtIn && builtInReady -> DependencyAvailability.BUILTIN_READY
            builtIn || binaryBytes == null -> DependencyAvailability.MISSING_OPTIONAL
            expectedSha256 == null || !expectedSha256.matches(Regex("[0-9a-fA-F]{64}")) ->
                DependencyAvailability.CHECKSUM_INVALID
            else -> {
                val digest = MessageDigest.getInstance("SHA-256").digest(binaryBytes.copyOf())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                if (digest.equals(expectedSha256, ignoreCase = true))
                    DependencyAvailability.AVAILABLE_VERIFIED else DependencyAvailability.CHECKSUM_INVALID
            }
        }
        val note = when (availability) {
            DependencyAvailability.BUILTIN_READY -> "Local capability reported ready; target authorization still required."
            DependencyAvailability.AVAILABLE_VERIFIED -> "Supplied bytes match expected checksum; execution not authorized."
            DependencyAvailability.MISSING_OPTIONAL -> "Capability or optional package unavailable; no automatic download."
            DependencyAvailability.UNAVAILABLE_PRIVILEGE_REQUIRED -> "Required privilege unavailable; no escalation attempted."
            DependencyAvailability.CHECKSUM_INVALID -> "Missing trusted checksum or byte mismatch; do not execute."
        }
        val status = ToolDependencyStatus(toolId, displayName, category, availability, versionSummary, note)
        dependencies[toolId] = status
        mutableStatuses.value = Collections.unmodifiableList(ArrayList(dependencies.values))
        status
    }

    suspend fun removeDependency(toolId: String): Boolean = mutex.withLock {
        val removed = dependencies.remove(toolId) != null
        if (removed) mutableStatuses.value = Collections.unmodifiableList(ArrayList(dependencies.values))
        removed
    }

    /*
     * Free-form diagnostic strings cannot reliably be classified as secret-free.
     * Export only fixed, allowlisted summary phrases; omit all other text, including
     * unknown credential formats, multiline dumps and unlabeled identifiers.
     * No original report ID is exported.
     */
    private val safeSummaries = setOf(
        "USB connected", "USB disconnected", "USB OTG unavailable",
        "Bluetooth connected", "Bluetooth disconnected", "BLE permission required",
        "ADB available", "Fastboot available", "No device detected",
        "Healthy", "Degraded", "Offline", "Unknown", "No incidents",
        "Transport disconnected", "Timeout", "Permission denied",
        "Recovery required", "Uncertain write pending", "Manual review required"
    )

    private fun sanitizeSummary(value: String): String =
        safeSummaries.firstOrNull { it.equals(value.trim(), ignoreCase = true) } ?: "[REDACTED]"

    /** Conservative export: arbitrary free text and caller IDs are never retained. */
    fun generateSanitizedReport(
        reportId: String, generatedEpochMs: Long, topologySummary: String,
        healthSummary: String, incidentSummaries: List<String>
    ): SanitizedDiagnosticReport {
        require(reportId.isNotBlank())
        require(generatedEpochMs >= 0)
        require(incidentSummaries.size <= 256)
        return SanitizedDiagnosticReport.create(
            "report-$generatedEpochMs", STUDIOBOX_PRODUCT_NAME, generatedEpochMs,
            sanitizeSummary(topologySummary), sanitizeSummary(healthSummary),
            incidentSummaries.map(::sanitizeSummary))
    }

    private val helpTopics: List<OfflineHelpTopic> = Collections.unmodifiableList(listOf(
        OfflineHelpTopic("usb-otg", "USB", "USB OTG detection",
            "Check Android USB host support, cable, power and permission.",
            listOf("Use a data-capable OTG adapter.", "Check device enumeration and grant USB permission.",
                "Confirm transport readiness before diagnostics."),
            "Do not infer target identity or write authorization from USB enumeration."),
        OfflineHelpTopic("cp210x", "Serial", "CP210x 10C4:EA60 bridge and framing",
            "A CP210x VID/PID identifies a USB serial bridge, not the downstream target.",
            listOf("Treat 115200 8N1 as a candidate only.", "Check electrical compatibility and target documentation.",
                "Require an independently verified downstream response before confirming framing."),
            "Never send guessed commands or assume bridge identity verifies the downstream target."),
        OfflineHelpTopic("ble", "Bluetooth", "BLE permissions",
            "Check Bluetooth state and Android scan/connect permissions.",
            listOf("Enable Bluetooth.", "Grant applicable Nearby devices permissions.",
                "Verify the selected service and characteristic before authorized communication."),
            "Pairing or connection alone does not authorize writes."),
        OfflineHelpTopic("adb-fastboot", "Android", "ADB and Fastboot modes",
            "ADB and Fastboot are distinct interfaces with different device states.",
            listOf("Identify the current mode using read-only discovery.",
                "Check debugging authorization or bootloader state as appropriate.",
                "Use only verified, compatible tools."),
            "Do not unlock, flash or erase without explicit authorization and preflight."),
        OfflineHelpTopic("recovery", "Recovery", "Safe recovery and non-retry rules",
            "Bounded recovery requires health verification and explicit handling of uncertain writes.",
            listOf("Disarm writes on disconnect or uncertain state.", "Never automatically retry an uncertain write.",
                "Verify target health after safe recovery; escalate unresolved incidents for manual review."),
            "Never automatically rearm WriteGate or retry a potentially completed mutation.")
    ))

    fun searchHelpTopics(query: String): List<OfflineHelpTopic> {
        val q = query.trim()
        return Collections.unmodifiableList(helpTopics.filter { topic ->
            q.isEmpty() || (listOf(topic.topicId, topic.category, topic.title, topic.summary,
                topic.safetyWarning) + topic.steps).any { it.contains(q, ignoreCase = true) }
        })
    }

    fun getProductIdentityBanner(): String = "$STUDIOBOX_PRODUCT_NAME — $STUDIOBOX_EDITION_LABEL"
}
