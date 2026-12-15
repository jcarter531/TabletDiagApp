package com.tabletdiag

/** Stable component identifiers; engine-backed entries map by exact name. */
enum class MonitoredComponentId {
    USB_DETECTION, USB_SERIAL, UART_TRANSPORT, BLE_TRANSPORT, NORDIC_UART,
    USB_BULK, USB_CONTROL, ADB_BRIDGE, FASTBOOT_BRIDGE, OTG_STORAGE,
    ETHERNET_BRIDGE, ROOT_DIAGNOSTICS, FIRMWARE_ENGINE, MEMORY_ENGINE,
    FILE_MANAGER, PROTOCOL_ANALYZER, COMMAND_LEARNER, DEVICE_INTELLIGENCE,
    PERSISTENT_LOGGER, SECURITY_POLICY_ENGINE, HEALTH_MONITOR,
    CENTRAL_SESSION_CONTROLLER, USB_PERMISSION_GATE, BLUETOOTH_ADAPTER_STATE,
    BLE_NOTIFICATION_SUBSCRIPTIONS, UART_FRAMING_CONFIG, SERIAL_TX_PATH,
    SERIAL_RX_PATH, PROTOCOL_DECODER, CONFIRMATION_GATE, INTELLIGENCE_DATABASE,
    OFFLINE_STORAGE, NATIVE_BINARIES, BACKGROUND_QUEUES, DEVICE_RESOURCES,
    HEALTH_MONITOR_SELF;

    companion object {
        fun fromEngineId(engineId: EngineId): MonitoredComponentId = valueOf(engineId.name)
    }
}

/** Implementation, availability, authorization and evidence are independent axes. */
enum class ImplementationStatus {
    UNKNOWN, NOT_IMPLEMENTED, PARTIALLY_IMPLEMENTED, IMPLEMENTED
}

enum class AvailabilityStatus {
    UNKNOWN, AVAILABLE, STANDBY, UNAVAILABLE, DISCONNECTED, DISABLED,
    UNSUPPORTED, DEGRADED, NOT_RESPONDING
}

enum class AuthorizationStatus {
    UNKNOWN, NOT_REQUIRED, PERMISSION_REQUIRED, PERMISSION_DENIED,
    LOCKED, AUTHORIZED, REVOKED
}

/** Higher levels require actual evidence; software tests never imply physical verification. */
enum class VerificationLevel {
    UNVERIFIED, LEVEL_1_SOURCE, LEVEL_2_AUTOMATED, LEVEL_3_ANDROID, LEVEL_4_PHYSICAL
}

/**
 * Immutable health observation. Authorization here is informational only;
 * existing security gates remain authoritative. Collection inputs must be
 * immutable snapshots; publishers must not retain mutable aliases.
 */
data class MonitoredComponentRecord(
    val componentId: MonitoredComponentId,
    val displayName: String,
    val category: String,
    val status: EngineHealthState,
    val implementationStatus: ImplementationStatus,
    val availabilityStatus: AvailabilityStatus,
    val authorizationStatus: AuthorizationStatus,
    val verificationLevel: VerificationLevel,
    val lastSuccessEpochMs: Long?,
    val lastTransitionEpochMs: Long,
    val lastObservedEpochMs: Long,
    val staleAfterMs: Long,
    val failureReason: String?,
    val affectedFunctions: List<String>,
    val dependencies: Set<MonitoredComponentId>,
    val missingPermissions: List<String>,
    val errorCode: String?,
    val recoveryAttempts: Int,
    val lastRecoveryResult: String?,
    val recommendedNextAction: String
) {
    init {
        require(staleAfterMs > 0) { "Evidence freshness interval must be positive" }
        require(recoveryAttempts >= 0) { "Recovery attempts cannot be negative" }
    }

    /** Unknown observation times and clock rollback fail closed as stale. */
    fun isEvidenceStale(nowEpochMs: Long): Boolean {
        if (lastObservedEpochMs <= 0L || nowEpochMs < lastObservedEpochMs) return true
        return nowEpochMs - lastObservedEpochMs >= staleAfterMs
    }
}

/**
 * Point-in-time health summary. Counts are independent where appropriate:
 * stale evidence and verification level can overlap operational status.
 * Producers must compute counts from the same immutable records snapshot.
 */
data class SystemHealthSnapshot(
    val records: Map<MonitoredComponentId, MonitoredComponentRecord>,
    val operationalCount: Int,
    val standbyCount: Int,
    val degradedCount: Int,
    val failedCount: Int,
    val offlineOrDisconnectedCount: Int,
    val lockedCount: Int,
    val unverifiedCount: Int,
    val staleCount: Int,
    val hasActiveAlert: Boolean,
    val primaryAlertSummary: String?,
    val generatedEpochMs: Long
)
