package com.tabletdiag

import java.util.Collections
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Observes evidence only; never grants authorization or executes recovery. */
class SystemHealthMonitor(
    private val clock: () -> Long = System::currentTimeMillis,
    private val defaultStaleAfterMs: Long = 30000L
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private var closed = false
    private var bindingGeneration = 0L
    private var collectors = emptyList<Job>()
    private val self = MonitoredComponentId.HEALTH_MONITOR_SELF
    private val records = MonitoredComponentId.values().associateWith { id ->
        MonitoredComponentRecord(id, id.name.replace('_', ' '),
            if (EngineId.values().any { it.name == id.name }) "Engine" else "Component",
            EngineHealthState.UNKNOWN, ImplementationStatus.UNKNOWN, AvailabilityStatus.UNKNOWN,
            AuthorizationStatus.UNKNOWN, VerificationLevel.UNVERIFIED, null, 0L, 0L,
            defaultStaleAfterMs, null, emptyList(), emptySet(), emptyList(), null, 0, null,
            "Await actual evidence")
    }.toMutableMap()
    private val mutableSnapshot = MutableStateFlow(aggregate(0L))
    val snapshot: StateFlow<SystemHealthSnapshot> = mutableSnapshot.asStateFlow()

    private fun freeze(r: MonitoredComponentRecord) = r.copy(
        affectedFunctions = Collections.unmodifiableList(ArrayList(r.affectedFunctions)),
        dependencies = Collections.unmodifiableSet(LinkedHashSet(r.dependencies)),
        missingPermissions = Collections.unmodifiableList(ArrayList(r.missingPermissions))
    )

    private fun availability(status: EngineHealthState): AvailabilityStatus = when (status) {
        EngineHealthState.OPERATIONAL, EngineHealthState.ONLINE -> AvailabilityStatus.AVAILABLE
        EngineHealthState.STANDBY -> AvailabilityStatus.STANDBY
        EngineHealthState.DISCONNECTED -> AvailabilityStatus.DISCONNECTED
        EngineHealthState.OFFLINE, EngineHealthState.FAILED -> AvailabilityStatus.UNAVAILABLE
        EngineHealthState.DISABLED -> AvailabilityStatus.DISABLED
        EngineHealthState.UNSUPPORTED -> AvailabilityStatus.UNSUPPORTED
        EngineHealthState.DEGRADED -> AvailabilityStatus.DEGRADED
        EngineHealthState.NOT_RESPONDING -> AvailabilityStatus.NOT_RESPONDING
        else -> AvailabilityStatus.UNKNOWN
    }

    private fun aggregate(now: Long): SystemHealthSnapshot {
        val copy = Collections.unmodifiableMap(LinkedHashMap(records))
        val values = copy.values
        fun count(vararg states: EngineHealthState) = values.count { it.status in states }
        fun severity(r: MonitoredComponentRecord): Int = when {
            r.status == EngineHealthState.FAILED -> 5
            r.status == EngineHealthState.NOT_RESPONDING -> 4
            r.status == EngineHealthState.DEGRADED -> 3
            r.status in setOf(EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED) && r.failureReason != null -> 2
            r.isEvidenceStale(now) && r.lastObservedEpochMs > 0 -> 1
            else -> 0
        }
        val alert = values.filter { severity(it) > 0 }.sortedWith(
            compareByDescending<MonitoredComponentRecord> { severity(it) }.thenBy { it.componentId.name }
        ).firstOrNull()
        return SystemHealthSnapshot(copy, count(EngineHealthState.OPERATIONAL),
            count(EngineHealthState.STANDBY), count(EngineHealthState.DEGRADED, EngineHealthState.NOT_RESPONDING),
            count(EngineHealthState.FAILED), count(EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED),
            count(EngineHealthState.LOCKED), values.count { it.verificationLevel == VerificationLevel.UNVERIFIED },
            values.count { it.isEvidenceStale(now) }, alert != null,
            alert?.let { "${it.displayName}: ${if (severity(it) == 1) "Evidence stale" else it.failureReason ?: it.status.name}" }, now)
    }

    private fun put(r: MonitoredComponentRecord, now: Long) {
        val old = records.getValue(r.componentId)
        records[r.componentId] = freeze(r.copy(lastTransitionEpochMs =
            if (old.status != r.status) now else old.lastTransitionEpochMs))
    }

    private fun evaluateLocked(now: Long) {
        val old = records.getValue(self)
        put(old.copy(status = EngineHealthState.OPERATIONAL,
            implementationStatus = ImplementationStatus.IMPLEMENTED,
            availabilityStatus = AvailabilityStatus.AVAILABLE,
            authorizationStatus = AuthorizationStatus.NOT_REQUIRED,
            lastSuccessEpochMs = now, lastObservedEpochMs = now,
            failureReason = null, recommendedNextAction = "No action required"), now)
        mutableSnapshot.value = aggregate(now)
    }

    private fun failureLocked(e: Exception) {
        val now = mutableSnapshot.value.generatedEpochMs
        val old = records.getValue(self)
        put(old.copy(status = EngineHealthState.FAILED, availabilityStatus = AvailabilityStatus.DEGRADED,
            failureReason = "Monitor evaluation failed: ${e.javaClass.simpleName}",
            recommendedNextAction = "Inspect monitor diagnostics"), now)
        mutableSnapshot.value = aggregate(now)
    }

    private suspend fun update(now: Long? = null, binding: Long? = null, action: (Long) -> Unit) = mutex.withLock {
        if (closed || (binding != null && binding != bindingGeneration)) return@withLock
        try {
            val timestamp = now ?: clock()
            action(timestamp)
            evaluateLocked(timestamp)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failureLocked(e) }
    }

    /** Generic observations cannot establish new operational success or verification. */
    suspend fun recordObservation(record: MonitoredComponentRecord) = update { now ->
        val old = records.getValue(record.componentId)
        if (record.componentId != self) {
            val locked = record.authorizationStatus in setOf(AuthorizationStatus.LOCKED,
                AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED, AuthorizationStatus.REVOKED)
            val state = when {
                locked -> EngineHealthState.LOCKED
                record.status == EngineHealthState.OPERATIONAL -> EngineHealthState.ONLINE
                else -> record.status
            }
            put(record.copy(status = state, lastSuccessEpochMs = old.lastSuccessEpochMs,
                verificationLevel = old.verificationLevel,
                lastObservedEpochMs = now), now)
        }
    }

    /** Caller must supply genuine demonstrated success, not initialization or detection. */
    suspend fun recordSuccess(id: MonitoredComponentId, verificationLevel: VerificationLevel,
                              evidence: String) = update { now ->
        require(evidence.isNotBlank() && verificationLevel != VerificationLevel.UNVERIFIED)
        val old = records.getValue(id)
        val locked = old.authorizationStatus in setOf(AuthorizationStatus.LOCKED, AuthorizationStatus.REVOKED,
            AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
        put(old.copy(status = if (locked) EngineHealthState.LOCKED else EngineHealthState.OPERATIONAL,
            implementationStatus = ImplementationStatus.IMPLEMENTED, availabilityStatus = AvailabilityStatus.AVAILABLE,
            verificationLevel = verificationLevel, lastSuccessEpochMs = now, lastObservedEpochMs = now,
            failureReason = null, errorCode = null, recommendedNextAction = if (locked) "Obtain authorization" else "No action required"), now)
    }

    suspend fun recordFailure(id: MonitoredComponentId, reason: String, errorCode: String? = null) = update { now ->
        val old = records.getValue(id)
        val locked = old.authorizationStatus in setOf(AuthorizationStatus.LOCKED, AuthorizationStatus.REVOKED,
            AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
        put(old.copy(status = if (locked) EngineHealthState.LOCKED else EngineHealthState.FAILED,
            availabilityStatus = AvailabilityStatus.UNAVAILABLE, failureReason = reason, errorCode = errorCode,
            lastObservedEpochMs = now, recommendedNextAction = "Inspect reported cause"), now)
    }

    suspend fun recordPermissionState(id: MonitoredComponentId, authorization: AuthorizationStatus,
                                      missingPermissions: List<String> = emptyList()) = update { now ->
        val old = records.getValue(id)
        val locked = missingPermissions.isNotEmpty() || authorization in setOf(AuthorizationStatus.LOCKED,
            AuthorizationStatus.REVOKED, AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
        put(old.copy(authorizationStatus = if (missingPermissions.isNotEmpty()) AuthorizationStatus.PERMISSION_REQUIRED else authorization,
            status = if (locked) EngineHealthState.LOCKED else if (old.status == EngineHealthState.LOCKED) EngineHealthState.UNKNOWN else old.status,
            missingPermissions = missingPermissions, lastObservedEpochMs = now,
            recommendedNextAction = if (locked) "Obtain required permission or target authorization" else "Await functional evidence"), now)
    }

    suspend fun recordRecoveryAttempt(id: MonitoredComponentId, result: String) = update { now ->
        val old = records.getValue(id)
        put(old.copy(recoveryAttempts = old.recoveryAttempts + 1, lastRecoveryResult = result), now)
    }

    suspend fun recordBluetoothScan(resultCount: Int) = update { now ->
        require(resultCount >= 0)
        val old = records.getValue(MonitoredComponentId.BLE_TRANSPORT)
        val locked = old.authorizationStatus in setOf(AuthorizationStatus.LOCKED, AuthorizationStatus.REVOKED,
            AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
        val state = if (resultCount == 0) EngineHealthState.STANDBY else EngineHealthState.ONLINE
        put(old.copy(status = if (locked) EngineHealthState.LOCKED else state,
            availabilityStatus = availability(state), lastObservedEpochMs = now, failureReason = null,
            recommendedNextAction = if (locked) "Obtain permission" else "Await target connection"), now)
    }

    suspend fun recordBridgeDetected() = update { now ->
        for (id in listOf(MonitoredComponentId.UART_TRANSPORT, MonitoredComponentId.UART_FRAMING_CONFIG,
            MonitoredComponentId.PROTOCOL_ANALYZER, MonitoredComponentId.PROTOCOL_DECODER,
            MonitoredComponentId.SERIAL_TX_PATH, MonitoredComponentId.SERIAL_RX_PATH)) {
            val old = records.getValue(id)
            val locked = old.authorizationStatus in setOf(AuthorizationStatus.LOCKED, AuthorizationStatus.REVOKED,
                AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
            put(old.copy(status = if (locked) EngineHealthState.LOCKED else EngineHealthState.AWAITING_RESPONSE,
                verificationLevel = VerificationLevel.UNVERIFIED, availabilityStatus = AvailabilityStatus.UNKNOWN,
                lastSuccessEpochMs = null, lastObservedEpochMs = now,
                recommendedNextAction = "Validate genuine downstream response"), now)
        }
    }

    suspend fun evaluateStaleness(nowEpochMs: Long = clock()) = update(nowEpochMs) { }

    suspend fun bindTo(sessionController: CentralSessionController, serviceRegistry: HardwareServiceRegistry) {
        mutex.withLock {
            if (closed) return@withLock
            collectors.forEach { it.cancel() }
            val token = ++bindingGeneration
            collectors = listOf(scope.launch {
                sessionController.state.collect { session ->
                    update(binding = token) { now ->
                        val id = MonitoredComponentId.CENTRAL_SESSION_CONTROLLER
                        val old = records.getValue(id)
                        val state = when (session.connectionState) {
                            CentralConnectionState.CONNECTED -> EngineHealthState.ONLINE
                            CentralConnectionState.ATTACHING, CentralConnectionState.DISCONNECTING -> EngineHealthState.STANDBY
                            CentralConnectionState.DISCONNECTED -> EngineHealthState.DISCONNECTED
                            CentralConnectionState.FAULTED -> EngineHealthState.FAILED
                        }
                        put(old.copy(status = state, availabilityStatus = availability(state),
                            lastObservedEpochMs = session.lastUpdatedEpochMs,
                            failureReason = if (state == EngineHealthState.FAILED) session.lastTransitionReason else null), now)
                        val gate = records.getValue(MonitoredComponentId.CONFIRMATION_GATE)
                        val auth = when (session.authorizationState) {
                            CentralAuthorizationState.ARMED -> AuthorizationStatus.UNKNOWN
                            CentralAuthorizationState.DISARMED -> AuthorizationStatus.LOCKED
                            CentralAuthorizationState.REVOKED -> AuthorizationStatus.REVOKED
                        }
                        put(gate.copy(status = if (session.authorizationState == CentralAuthorizationState.ARMED)
                            EngineHealthState.UNVERIFIED else EngineHealthState.LOCKED,
                            authorizationStatus = auth, lastObservedEpochMs = session.lastUpdatedEpochMs,
                            recommendedNextAction = "Verify target-specific single-use confirmation"), now)
                    }
                }
            }, scope.launch {
                var previous = emptyMap<EngineId, EngineHealthReport>()
                serviceRegistry.healthReports.collect { reports ->
                    update(binding = token) { now ->
                        for ((engine, report) in reports) {
                            if (previous[engine] == report) continue
                            val id = MonitoredComponentId.fromEngineId(engine)
                            val old = records.getValue(id)
                            val locked = old.authorizationStatus in setOf(AuthorizationStatus.LOCKED, AuthorizationStatus.REVOKED,
                                AuthorizationStatus.PERMISSION_REQUIRED, AuthorizationStatus.PERMISSION_DENIED)
                            val state = if (locked) EngineHealthState.LOCKED else if (report.status == EngineHealthState.OPERATIONAL)
                                EngineHealthState.ONLINE else report.status
                            put(old.copy(status = state, availabilityStatus = availability(state),
                                failureReason = report.failureReason, lastObservedEpochMs = report.observedEpochMs), now)
                        }
                        previous = reports.toMap()
                    }
                }
            })
        }
    }

    suspend fun shutdown() {
        val jobs = mutex.withLock {
            if (closed) return
            closed = true
            bindingGeneration++
            collectors.toList().also { collectors = emptyList() }
        }
        scope.cancel()
        withContext(NonCancellable) { jobs.joinAll() }
    }
}
