package com.tabletdiag

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Central lifecycle foundation. Existing transport owners remain authoritative.
 * Never use snapshot authorization as a hardware write grant. The Activity uses
 * owner projection mode; manual central authorization APIs are unavailable there.
 */
class CentralSessionController(
    private val disarmHook: () -> Unit = {},
    private val revokeHook: () -> Unit = {}
) {
    companion object {
        /** The observed owner remains the sole authority for actual transport I/O. */
        fun forTransportOwner(): CentralSessionController =
            CentralSessionController().apply { ownerManaged = true }
    }

    private var ownerManaged = false
    private var lastOwnerRevision = -1L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(CentralSessionSnapshot())
    val state: StateFlow<CentralSessionSnapshot> = mutableState.asStateFlow()
    private var closed = false
    @Volatile private var revoking = false
    private var revocationDone: CompletableDeferred<Unit>? = null
    private var pendingDisconnect = false
    private var pendingShutdown = false
    private var revokingGeneration: Long? = null
    private val taskLock = Any()
    private var generationJob = SupervisorJob(scope.coroutineContext[Job])
    private var operationId: String? = null
    private val listeners = linkedSetOf<() -> Unit>()

    private fun publish(next: CentralSessionSnapshot, reason: String) {
        mutableState.value = next.copy(lastTransitionReason = reason,
            lastUpdatedEpochMs = System.currentTimeMillis())
    }

    /**
     * Serialize owner observations, discard stale callbacks and bind each
     * projection to the owner's actual attachment generation. No gate calls,
     * commands, or revocation hooks are executed here: replacement ownership
     * may already have been established by the real transport.
     */
    suspend fun observeTransportOwner(observation: TransportOwnerObservation): Boolean = mutex.withLock {
        if (!ownerManaged || closed || revoking || observation.revision <= lastOwnerRevision)
            return@withLock false
        val previous = state.value
        // A binding cannot silently change physical identity or its protocol.
        if (observation.bindingId != null && observation.bindingId == previous.ownerBindingId &&
            (observation.sessionId != previous.sessionId ||
                observation.targetDeviceId != previous.targetDeviceId ||
                observation.transportType != previous.transportType)) return@withLock false
        // StateFlow can conflate intermediate transitions; invalidate conservatively
        // whenever a previously observed owner skipped an evidence revision.
        val revisionGap = lastOwnerRevision >= 0 && observation.revision - lastOwnerRevision > 1 &&
            previous.ownerBindingId != null
        lastOwnerRevision = observation.revision
        val connection = when {
            observation.bindingId == null -> CentralConnectionState.DISCONNECTED
            observation.transportReady -> CentralConnectionState.CONNECTED
            else -> CentralConnectionState.ATTACHING
        }
        val replacement = observation.bindingId != previous.ownerBindingId
        val authorityLost = previous.authorizationState == CentralAuthorizationState.ARMED &&
            !observation.gateArmed
        val readinessLost = previous.connectionState == CentralConnectionState.CONNECTED &&
            connection != CentralConnectionState.CONNECTED
        val invalidate = replacement || authorityLost || readinessLost || revisionGap
        val generation = if (invalidate) Math.addExact(previous.generation, 1L)
                         else previous.generation
        val authorization = when {
            observation.gateArmed -> CentralAuthorizationState.ARMED
            observation.bindingId == null -> CentralAuthorizationState.DISARMED
            authorityLost || (!replacement && previous.authorizationState == CentralAuthorizationState.REVOKED) ->
                CentralAuthorizationState.REVOKED
            else -> CentralAuthorizationState.DISARMED
        }
        val next = previous.copy(
            sessionId = observation.sessionId ?: "",
            generation = generation,
            connectionState = connection,
            authorizationState = authorization,
            transportType = observation.transportType,
            targetDeviceId = observation.targetDeviceId,
            ownerBindingId = observation.bindingId,
            isOperationInFlight = observation.activeWriteId != null,
            uncertainInFlightOperationId = previous.uncertainInFlightOperationId ?: observation.uncertainWriteId
        )
        val reason = when (connection) {
            CentralConnectionState.DISCONNECTED -> "Owner disconnected"
            CentralConnectionState.CONNECTED -> "Owner reported transport ready"
            else -> "Owner attached; transport not verified"
        }
        if (invalidate) synchronized(taskLock) {
            generationJob.cancel()
            publish(next, reason)
            generationJob = SupervisorJob(scope.coroutineContext[Job])
        } else publish(next, reason)
        true
    }

    suspend fun beginSession(transportType: String, targetDeviceId: String): Long =
        mutex.withLock {
            check(!ownerManaged && !closed && !revoking)
            check(state.value.connectionState == CentralConnectionState.DISCONNECTED)
            require(transportType.isNotBlank() && targetDeviceId.isNotBlank())
            val generation = Math.addExact(state.value.generation, 1L)
            publish(CentralSessionSnapshot(sessionId = UUID.randomUUID().toString(),
                generation = generation, connectionState = CentralConnectionState.ATTACHING,
                transportType = transportType, targetDeviceId = targetDeviceId,
                uncertainInFlightOperationId = state.value.uncertainInFlightOperationId), "Attaching")
            generation
        }

    suspend fun markConnected(generation: Long): Boolean = mutex.withLock {
        val s = state.value
        if (ownerManaged || closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.ATTACHING) return@withLock false
        publish(s.copy(connectionState = CentralConnectionState.CONNECTED), "Connected")
        true
    }

    /** Reflect an already authorized external gate; never arm it implicitly. */
    suspend fun armSession(generation: Long, expectedIdentity: String): Boolean = mutex.withLock {
        val s = state.value
        if (ownerManaged || closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.CONNECTED ||
            s.targetDeviceId != expectedIdentity || !WriteGate.allowed(expectedIdentity, true))
            return@withLock false
        publish(s.copy(authorizationState = CentralAuthorizationState.ARMED), "External gate armed")
        true
    }

    suspend fun beginOperation(generation: Long, id: String): Boolean = mutex.withLock {
        val s = state.value
        if (ownerManaged || closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.CONNECTED ||
            s.authorizationState != CentralAuthorizationState.ARMED ||
            s.isOperationInFlight || s.uncertainInFlightOperationId != null || id.isBlank())
            return@withLock false
        operationId = id
        publish(s.copy(isOperationInFlight = true), "Operation started")
        true
    }

    suspend fun finishOperation(generation: Long, id: String, deliveryCertain: Boolean): Boolean {
        val accepted = mutex.withLock {
            val s = state.value
            if (ownerManaged || closed || revoking || !s.isGenerationCurrent(generation) || operationId != id)
                return@withLock false
            operationId = null
            if (!deliveryCertain) WriteGate.disarm()
            publish(s.copy(isOperationInFlight = false,
                authorizationState = if (deliveryCertain) s.authorizationState else CentralAuthorizationState.REVOKED,
                uncertainInFlightOperationId = if (deliveryCertain) s.uncertainInFlightOperationId else id),
                "Operation ended")
            true
        }
        if (accepted && !deliveryCertain) {
            revoke("Uncertain operation delivery", null, false, generation)
        }
        return accepted
    }

    suspend fun addRevocationListener(listener: () -> Unit): Boolean = mutex.withLock {
        if (ownerManaged || closed || revoking) false else listeners.add(listener)
    }

    suspend fun removeRevocationListener(listener: () -> Unit) {
        mutex.withLock { listeners.remove(listener) }
    }

    suspend fun disarmAndRevoke(reason: String) { revoke(reason, null, false, null) }
    suspend fun onPermissionRevoked(generation: Long, reason: String = "Permission revoked") {
        revoke(reason, CentralConnectionState.DISCONNECTED, false, generation)
    }
    suspend fun onTransportDisconnected(generation: Long, reason: String = "Transport disconnected") {
        revoke(reason, CentralConnectionState.DISCONNECTED, false, generation)
    }

    fun launchSupervised(block: suspend CoroutineScope.() -> Unit): Job = synchronized(taskLock) {
        val generation = state.value.generation
        val job = scope.launch(generationJob, start = CoroutineStart.LAZY) {
            if (!revoking && state.value.isGenerationCurrent(generation)) block()
        }
        if (revoking || !state.value.isGenerationCurrent(generation)) job.cancel() else job.start()
        job
    }

    private suspend fun revoke(reason: String, destination: CentralConnectionState?,
        shuttingDown: Boolean, expectedGeneration: Long?) = withContext(NonCancellable) {
        var owner = false
        var callbacks = emptyList<() -> Unit>()
        val done = mutex.withLock {
            // Activity actions already revoke the real owner synchronously.
            // A delayed central callback must not revoke its replacement.
            if (ownerManaged || closed) return@withLock null
            val s = state.value
            if (expectedGeneration != null && !s.isGenerationCurrent(expectedGeneration) &&
                !(revoking && expectedGeneration == revokingGeneration)) return@withLock null
            if (revoking) {
                pendingDisconnect = pendingDisconnect || destination != null
                pendingShutdown = pendingShutdown || shuttingDown
                return@withLock revocationDone
            }
            owner = true
            revoking = true
            revokingGeneration = s.generation
            pendingDisconnect = destination != null
            pendingShutdown = shuttingDown
            val completion = CompletableDeferred<Unit>()
            revocationDone = completion
            // Gate is synchronous and performs no hardware I/O.
            WriteGate.disarm()
            publish(s.copy(generation = Math.addExact(s.generation, 1L),
                authorizationState = CentralAuthorizationState.REVOKED,
                connectionState = if (destination != null) CentralConnectionState.DISCONNECTING else s.connectionState,
                isOperationInFlight = false,
                uncertainInFlightOperationId = operationId ?: s.uncertainInFlightOperationId), reason)
            operationId = null
            callbacks = listeners.toList()
            completion
        } ?: return@withContext
        if (!owner) {
            done.await()
            return@withContext
        }
        var failed = false
        try {
            synchronized(taskLock) { generationJob.cancel() }
            runCatching { disarmHook() }.onFailure { failed = true }
            runCatching { revokeHook() }.onFailure { failed = true }
            callbacks.forEach { callback -> runCatching { callback() }.onFailure { failed = true } }
        } finally {
            mutex.withLock {
                val s = state.value
                val terminal = pendingDisconnect || pendingShutdown
                closed = pendingShutdown
                publish(s.copy(connectionState = if (terminal) CentralConnectionState.DISCONNECTED
                    else if (failed) CentralConnectionState.FAULTED else s.connectionState,
                    targetDeviceId = if (terminal) null else s.targetDeviceId,
                    transportType = if (terminal) null else s.transportType),
                    if (failed) "Revocation hook failed" else if (closed) "Shutdown"
                    else if (terminal) "Transport disconnected" else reason)
                if (closed) listeners.clear()
                synchronized(taskLock) {
                    if (closed) scope.cancel()
                    else generationJob = SupervisorJob(scope.coroutineContext[Job])
                    revoking = false
                }
                revokingGeneration = null
                revocationDone = null
                done.complete(Unit)
            }
        }
    }

    /** Short state-only callback, serialized with transitions. No hardware I/O,
     * blocking work or re-entry into this controller is permitted in block. */
    suspend fun executeGuardedCallback(generation: Long, block: () -> Unit): Boolean =
        mutex.withLock {
            if (closed || revoking || !state.value.isGenerationCurrent(generation))
                return@withLock false
            block()
            true
        }

    suspend fun shutdown() {
        if (!ownerManaged) {
            revoke("Shutdown", CentralConnectionState.DISCONNECTED, true, null)
            return
        }
        // The host closes its real owners before releasing this projection.
        // Never disarm an external gate that may belong to a recreated Activity.
        mutex.withLock {
            if (closed) return@withLock
            closed = true
            val generation = Math.addExact(state.value.generation, 1L)
            publish(CentralSessionSnapshot(generation = generation), "Owner projection shut down")
            synchronized(taskLock) { scope.cancel() }
        }
    }
}
