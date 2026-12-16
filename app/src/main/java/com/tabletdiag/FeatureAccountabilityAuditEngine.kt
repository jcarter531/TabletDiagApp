package com.tabletdiag

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Evidence supplied by the actual wiring owner, never inferred from a class name. */
data class FeatureBackendEvidence(
    val isWired: Boolean,
    val isReady: Boolean,
    val evidenceSummary: String,
    val limitation: String
) {
    init {
        require(!isReady || isWired)
        require(evidenceSummary.isNotBlank() && limitation.isNotBlank())
    }
}

/** Audit-only registry. Does not execute operations or grant authorization. */
class FeatureAccountabilityAuditEngine {
    private val mutex = Mutex()
    private val mutableReport = MutableStateFlow<FeatureAccountabilityReport?>(null)
    val latestReport: StateFlow<FeatureAccountabilityReport?> = mutableReport.asStateFlow()

    private fun feature(id: String, name: String, owner: String,
                        session: Boolean = false, write: Boolean = false): FeatureAuditEntry =
        FeatureAuditEntry(id, "37", name, owner, FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN,
            if (write) OperationRiskTier.STATE_MUTATING else OperationRiskTier.READ_ONLY,
            session, write, "Backend wiring evidence required.", "Expected capability; wiring not yet verified.")

    private val builtins = listOf(
        feature("HOME", "Home navigation", "Home"),
        feature("DEVICES", "Devices navigation", "Devices"),
        feature("TOOLS", "Tools navigation", "Tools"),
        feature("ACTIVITY", "Activity navigation", "Activity"),
        feature("HEALTH", "Health navigation", "Health"),
        feature("SETTINGS", "Settings navigation", "Settings"),
        feature("session-security", "Session and security control", "CentralSessionController"),
        feature("service-registry", "21-engine service registry", "Service registry"),
        feature("health-monitor", "36-component health monitor", "Health monitor"),
        feature("incident-detection", "Incident detection", "IncidentDetectionEngine"),
        feature("safe-recovery", "Safe recovery", "RecoverySupervisor"),
        feature("crash-sentinel", "Crash sentinel", "Crash sentinel"),
        feature("topology", "Visual topology map", "Topology map"),
        feature("protocol-intelligence", "Adaptive protocol intelligence", "Protocol intelligence", true),
        feature("command-learning", "Adaptive command learning", "Command learning", true),
        feature("offline-intelligence", "Persistent offline intelligence v3", "Offline intelligence"),
        feature("dynamic-controls", "Verified dynamic controls", "VerifiedDynamicControlManager", true),
        feature("dynamic-control-write", "Verified mutating dynamic controls", "VerifiedDynamicControlManager", true, true),
        feature("file-explorer", "File explorer", "SpecializedWorkspaceEngine", true),
        feature("firmware-manager", "Firmware manager", "SpecializedWorkspaceEngine", true),
        feature("memory-partitions", "Memory and partitions", "SpecializedWorkspaceEngine", true),
        feature("usb-bulk-control", "USB bulk and control", "SpecializedWorkspaceEngine", true),
        feature("otg-storage", "OTG storage", "SpecializedWorkspaceEngine", true),
        feature("serial-hex", "Serial HEX terminal", "SpecializedWorkspaceEngine", true),
        feature("adb-fastboot", "ADB/Fastboot diagnostics", "SpecializedWorkspaceEngine", true),
        feature("root-ethernet", "Root and Ethernet", "SpecializedWorkspaceEngine", true),
        feature("workspace-write", "Specialized workspace mutating operations", "SpecializedWorkspaceEngine", true, true),
        feature("configuration-snapshots", "Configuration snapshots", "ConfigurationRollbackEngine", true),
        feature("rollback", "Safe rollback", "ConfigurationRollbackEngine", true, true),
        feature("extension-packs", "Compatibility extension packs", "HardwareCompatibilityExtensionEngine"),
        feature("dependency-manager", "Tool and dependency manager", "OperationsSupportEngine"),
        feature("sanitized-reports", "Sanitized reports", "OperationsSupportEngine"),
        feature("offline-help", "Offline help", "OperationsSupportEngine")
    ).associateBy { it.featureId }
    private val custom = LinkedHashMap<String, FeatureAuditEntry>()
    private val evidence = LinkedHashMap<String, FeatureBackendEvidence>()

    suspend fun registerCustomFeatureAudit(entry: FeatureAuditEntry) = mutex.withLock {
        require(entry.featureId !in builtins && entry.featureId !in custom)
        require(custom.size < 256)
        custom[entry.featureId] = entry
        mutableReport.value = null
    }

    suspend fun registerBackendEvidence(featureId: String, backend: FeatureBackendEvidence) = mutex.withLock {
        require(featureId in builtins || featureId in custom)
        evidence[featureId] = backend
        mutableReport.value = null
    }

    suspend fun clearBackendEvidence(featureId: String) = mutex.withLock {
        evidence.remove(featureId)
        mutableReport.value = null
    }

    /**
     * Inputs are current observations from the session owner, not authorization tokens.
     * Missing wiring evidence is a stub violation even when disconnected; a gate must
     * never conceal an unwired feature. Explicitly wired features are gated first.
     */
    suspend fun runAccountabilityAudit(
        hasActiveSession: Boolean,
        isWriteGateArmed: Boolean,
        generatedEpochMs: Long = System.currentTimeMillis()
    ): FeatureAccountabilityReport = mutex.withLock {
        val entries = (builtins.values + custom.values).map { entry ->
            val backend = evidence[entry.featureId]
            val needsWrite = entry.requiresWriteGateArm || entry.minimumRiskTier != OperationRiskTier.READ_ONLY
            val needsSession = entry.requiresActiveSession || needsWrite
            val (status, explanation) = when {
                backend == null || !backend.isWired ->
                    FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN to "No verified backend wiring evidence registered."
                needsSession && !hasActiveSession ->
                    FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE to "An active target session is required."
                needsWrite && !isWriteGateArmed ->
                    FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE to "WriteGate is disarmed; target authorization is required."
                !backend.isReady ->
                    FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE to backend.limitation
                else -> FeatureWiringStatus.WIRED_OPERATIONAL to
                    "Backend reported ready for audit; execution still requires all applicable guards."
            }
            entry.copy(wiringStatus = status, unavailabilityExplanation = explanation,
                evidenceSummary = backend?.evidenceSummary ?: "No registered backend evidence.")
        }
        FeatureAccountabilityReport.create(STUDIOBOX_PRODUCT_NAME, entries, generatedEpochMs)
            .also { mutableReport.value = it }
    }
}
