package com.tabletdiag

/** Stable identifiers for independently managed hardware and software services. */
enum class EngineId {
    USB_DETECTION, USB_SERIAL, UART_TRANSPORT, BLE_TRANSPORT, NORDIC_UART,
    USB_BULK, USB_CONTROL, ADB_BRIDGE, FASTBOOT_BRIDGE, OTG_STORAGE,
    ETHERNET_BRIDGE, ROOT_DIAGNOSTICS, FIRMWARE_ENGINE, MEMORY_ENGINE,
    FILE_MANAGER, PROTOCOL_ANALYZER, COMMAND_LEARNER, DEVICE_INTELLIGENCE,
    PERSISTENT_LOGGER, SECURITY_POLICY_ENGINE, HEALTH_MONITOR
}

/** Acquire shared bus locks in ascending lockPriority and release in reverse order.
 * Priorities are explicit and must remain unique; never rely on declaration ordinal.
 */
enum class PhysicalBusId(val lockPriority: Int) {
    USB_HOST_BUS(10),
    SERIAL_UART_ENDPOINT(20),
    BLUETOOTH_ADAPTER(30),
    ADB_FASTBOOT_TRANSPORT(40),
    INTERNAL_SOFTWARE(50)
}

enum class EngineHealthState {
    OPERATIONAL, ONLINE, STANDBY, OFFLINE, DISCONNECTED, NOT_RESPONDING,
    DEGRADED, FAILED, DISABLED, LOCKED, UNSUPPORTED, UNVERIFIED,
    NOT_IMPLEMENTED, RECOVERING, UNKNOWN, AWAITING_RESPONSE
}

/** Immutable observation, not an authorization or proof of hardware compatibility. */
data class EngineHealthReport(
    val engineId: EngineId,
    val status: EngineHealthState,
    val failureReason: String?,
    val dependencyStatus: String,
    val lastSuccessEpochMs: Long?,
    val recoveryEligible: Boolean,
    val observedEpochMs: Long
)

/** Outcome of a lifecycle operation; success must reflect actual backend evidence. */
data class EngineOperationResult(
    val engineId: EngineId,
    val success: Boolean,
    val status: EngineHealthState,
    val failureReason: String? = null
)

/** Recovery is distinct from authorization and must never replay uncertain writes. */
data class RecoveryAttemptResult(
    val engineId: EngineId,
    val attempted: Boolean,
    val recovered: Boolean,
    val status: EngineHealthState,
    val failureReason: String? = null
) {
    init {
        require(!recovered || attempted) { "Recovery success requires an actual attempt" }
    }
}

/**
 * Contract for real backend adapters. The registry owns scheduling, dependency
 * ordering, bus locks, timeouts and generation checks. Implementations must
 * cooperate with coroutine cancellation and report unavailable capabilities honestly.
 * Health checks must not arm writes. Recovery must not restore authorization,
 * replay commands, or retry writes with uncertain outcomes. Existing security
 * gates remain authoritative. Shutdown must be safe after partial initialization
 * and on repeated calls.
 */
interface ManagedHardwareEngine {
    val engineId: EngineId
    val requiredBuses: Set<PhysicalBusId>
    val dependencies: Set<EngineId>

    suspend fun initialize(): EngineOperationResult
    suspend fun performHealthCheck(): EngineHealthReport
    suspend fun safeRecover(): RecoveryAttemptResult
    suspend fun shutdown(): EngineOperationResult
}
