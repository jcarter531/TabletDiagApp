package com.tabletdiag

/** Stable incident categories; classification alone does not establish root cause. */
enum class IncidentCategory {
    BLUETOOTH_ADAPTER_OR_SCAN_FAILURE,
    BLE_CONNECTION_OR_SUBSCRIPTION_FAILURE,
    USB_DETECTION_OR_PERMISSION_FAILURE,
    SERIAL_OPEN_OR_IO_TIMEOUT,
    DOWNSTREAM_TARGET_NONRESPONSE,
    ADB_OR_FASTBOOT_INIT_FAILURE,
    MISSING_BINARY_OR_LIBRARY,
    SERVICE_CRASH_OR_EXCEPTION,
    BACKGROUND_QUEUE_TIMEOUT_OR_OVERFLOW,
    DATABASE_OR_STORAGE_FAILURE,
    INVALID_OR_STALE_SESSION,
    AUTHORIZATION_REVOCATION,
    REPEATED_COMMUNICATION_FAILURE,
    MONITOR_SELF_FAILURE,
    UNCLASSIFIED_HARDWARE_FAULT
}

enum class IncidentSeverity { INFO, WARNING, ERROR, CRITICAL }

enum class IncidentResolutionState { OPEN, RECOVERING, RESOLVED, ESCALATED_MANUAL }

/**
 * Read-only incident value. Producers must defensively copy collection inputs
 * before publication. Possible causes are hypotheses, not confirmed diagnoses.
 * Incident records do not grant authorization or initiate hardware operations.
 */
data class HardwareIncident(
    val incidentId: String,
    val dedupKey: String,
    val category: IncidentCategory,
    val componentId: MonitoredComponentId,
    val sessionId: String?,
    val firstSeenEpochMs: Long,
    val lastSeenEpochMs: Long,
    val occurrenceCount: Int,
    val severity: IncidentSeverity,
    val evidenceSummary: String,
    val knownReason: String?,
    val possibleCauses: List<String>,
    val recoveryStatus: String,
    val resolutionState: IncidentResolutionState,
    val recommendedNextAction: String,
    val occurrenceTimestamps: List<Long>
)

/** Point-in-time incident summary; producers must publish defensive snapshots. */
data class IncidentSnapshot(
    val incidents: List<HardwareIncident>,
    val openCount: Int,
    val criticalCount: Int,
    val warningCount: Int,
    val resolvedCount: Int,
    val generatedEpochMs: Long
)
