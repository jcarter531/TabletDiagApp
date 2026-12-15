package com.tabletdiag

import kotlinx.coroutines.CancellationException

/**
 * Non-owning adapters over the existing coordinators. The registry schedules
 * checks and owns bus locking. These adapters never send bytes, open transports,
 * grant authorization, or close a shared coordinator.
 */
abstract class StudioBox30EngineAdapter(
    final override val engineId: EngineId,
    final override val requiredBuses: Set<PhysicalBusId>,
    final override val dependencies: Set<EngineId> = emptySet()
) : ManagedHardwareEngine {
    @Volatile private var stopped = false

    protected data class Observation(val status: EngineHealthState, val reason: String? = null)
    protected abstract fun observe(): Observation

    final override suspend fun initialize(): EngineOperationResult {
        stopped = false
        val report = performHealthCheck()
        return EngineOperationResult(engineId,
            report.status != EngineHealthState.FAILED, report.status, report.failureReason)
    }

    final override suspend fun performHealthCheck(): EngineHealthReport {
        val now = System.currentTimeMillis()
        val observation = if (stopped) Observation(EngineHealthState.DISABLED, "Adapter stopped")
        else try { observe() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { Observation(EngineHealthState.FAILED, "Coordinator observation failed") }
        return EngineHealthReport(engineId, observation.status, observation.reason,
            if (dependencies.isEmpty()) "No engine dependencies" else
                "Registry must evaluate: " + dependencies.joinToString { it.name },
            if (observation.status == EngineHealthState.OPERATIONAL) now else null,
            !stopped && observation.status == EngineHealthState.FAILED, now)
    }

    /** Refresh only. No reconnect, replay, gate arm or physical recovery.
     * Coordinator state() may enforce existing disconnect/permission revocation.
     * A refresh is not proof that a hardware fault has been repaired.
     */
    final override suspend fun safeRecover(): RecoveryAttemptResult {
        if (stopped) return RecoveryAttemptResult(engineId,false,false,EngineHealthState.DISABLED,"Adapter stopped")
        val report = performHealthCheck()
        return RecoveryAttemptResult(engineId,true,false,report.status,
            report.failureReason ?: "State refreshed; recovery not independently verified")
    }

    final override suspend fun shutdown(): EngineOperationResult {
        stopped = true
        return EngineOperationResult(engineId,true,EngineHealthState.DISABLED)
    }
}

class UsbDetectionEngineAdapter(private val owner: StudioBox25Coordinator) :
    StudioBox30EngineAdapter(EngineId.USB_DETECTION,setOf(PhysicalBusId.USB_HOST_BUS)) {
    override fun observe(): Observation = when(owner.state().capability) {
        StudioBox25Coordinator.Capability.USB_PERMISSION_MISSING ->
            Observation(EngineHealthState.LOCKED,"USB permission missing")
        StudioBox25Coordinator.Capability.USB_CONNECTED_UNVERIFIED,
        StudioBox25Coordinator.Capability.USB_SERIAL_READY ->
            Observation(EngineHealthState.ONLINE,"USB attachment observed; downstream identity not verified")
        else -> Observation(EngineHealthState.UNKNOWN,"No USB attachment evidence from coordinator; full inventory not queried")
    }
}

class UsbSerialEngineAdapter(private val owner: StudioBox25Coordinator) :
    StudioBox30EngineAdapter(EngineId.USB_SERIAL,setOf(PhysicalBusId.USB_HOST_BUS),setOf(EngineId.USB_DETECTION)) {
    override fun observe(): Observation = when(owner.state().capability) {
        StudioBox25Coordinator.Capability.USB_SERIAL_READY ->
            Observation(EngineHealthState.ONLINE,"Serial transport ready; downstream response not verified")
        StudioBox25Coordinator.Capability.USB_CONNECTED_UNVERIFIED ->
            Observation(EngineHealthState.UNVERIFIED,"USB attached; serial transport readiness not established")
        StudioBox25Coordinator.Capability.USB_PERMISSION_MISSING ->
            Observation(EngineHealthState.LOCKED,"USB permission missing")
        else -> Observation(EngineHealthState.OFFLINE,"No active USB serial transport reported")
    }
}

class UartTransportEngineAdapter(private val owner: StudioBox25Coordinator) :
    StudioBox30EngineAdapter(EngineId.UART_TRANSPORT,setOf(PhysicalBusId.SERIAL_UART_ENDPOINT),setOf(EngineId.USB_SERIAL)) {
    override fun observe(): Observation {
        val state = owner.state()
        if (state.capability == StudioBox25Coordinator.Capability.USB_PERMISSION_MISSING)
            return Observation(EngineHealthState.LOCKED,"USB permission missing")
        if (state.capability != StudioBox25Coordinator.Capability.USB_SERIAL_READY)
            return Observation(EngineHealthState.OFFLINE,"USB serial transport not ready")
        val identity = state.scope?.identity
        val bridge = identity?.vendorId == 0x10C4 && identity.productId == 0xEA60
        return Observation(EngineHealthState.UNVERIFIED,
            if (bridge) "10C4:EA60 bridge detected; CANDIDATE framing is not downstream verification"
            else "Serial transport ready; no independently verified downstream response supplied")
    }
}

class BleTransportEngineAdapter(private val owner: StudioBox25Coordinator) :
    StudioBox30EngineAdapter(EngineId.BLE_TRANSPORT,setOf(PhysicalBusId.BLUETOOTH_ADAPTER)) {
    override fun observe(): Observation = when(owner.state().capability) {
        StudioBox25Coordinator.Capability.BLE_READY ->
            Observation(EngineHealthState.ONLINE,"BLE transport ready; downstream protocol not verified")
        StudioBox25Coordinator.Capability.BLE_CONNECTING ->
            Observation(EngineHealthState.AWAITING_RESPONSE,"BLE connection pending")
        StudioBox25Coordinator.Capability.BLE_PERMISSION_MISSING ->
            Observation(EngineHealthState.LOCKED,"Bluetooth permission missing")
        else -> Observation(EngineHealthState.OFFLINE,"No active BLE transport reported")
    }
}

class DeviceIntelligenceEngineAdapter(private val owner: StudioBox26Coordinator) :
    StudioBox30EngineAdapter(EngineId.DEVICE_INTELLIGENCE,setOf(PhysicalBusId.INTERNAL_SOFTWARE)) {
    override fun observe(): Observation {
        val snapshot = owner.refresh()
        return if (snapshot == null)
            Observation(EngineHealthState.STANDBY,"No intelligence snapshot available; attachment or stored profile may be absent")
        else Observation(EngineHealthState.UNVERIFIED,"Intelligence metadata loaded; historical profile is not current execution evidence")
    }
}

class SecurityPolicyEngineAdapter(private val owner: StudioBox25Coordinator) :
    StudioBox30EngineAdapter(EngineId.SECURITY_POLICY_ENGINE,setOf(PhysicalBusId.INTERNAL_SOFTWARE)) {
    override fun observe(): Observation {
        // Use the owner's scoped authorization observation. Calling WriteGate.allowed
        // with a guessed identity can revoke a different active target.
        val state = owner.state()
        return if (state.authorization == StudioBox25Coordinator.Authorization.LOCKED)
            Observation(EngineHealthState.LOCKED,"No external write authorization reported")
        else Observation(EngineHealthState.ONLINE,"External gate armed; every operation still requires existing policy and confirmation checks")
    }
}
