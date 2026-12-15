package com.tabletdiag

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Additive lifecycle foundation. Existing transport owners remain authoritative
 * until integration. Never use snapshot authorization as a hardware write grant.
 */
class CentralSessionController(
    private val disarmHook: () -> Unit = { WriteGate.disarm() },
    private val revokeHook: () -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(CentralSessionSnapshot())
    val state: StateFlow<CentralSessionSnapshot> = mutableState.asStateFlow()
    private var closed = false
    private var revoking = false
    private var operationId: String? = null
    private val listeners = linkedSetOf<() -> Unit>()

    private fun publish(next: CentralSessionSnapshot, reason: String) {
        mutableState.value = next.copy(lastTransitionReason = reason,
            lastUpdatedEpochMs = System.currentTimeMillis())
    }

    suspend fun beginSession(transportType: String, targetDeviceId: String): Long =
        mutex.withLock {
            check(!closed && !revoking)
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
        if (closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.ATTACHING) return@withLock false
        publish(s.copy(connectionState = CentralConnectionState.CONNECTED), "Connected")
        true
    }

    /** Reflect an already authorized external gate; never arm it implicitly. */
    suspend fun armSession(generation: Long, expectedIdentity: String): Boolean = mutex.withLock {
        val s = state.value
        if (closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.CONNECTED ||
            s.targetDeviceId != expectedIdentity || !WriteGate.allowed(expectedIdentity, true))
            return@withLock false
        publish(s.copy(authorizationState = CentralAuthorizationState.ARMED), "External gate armed")
        true
    }

    suspend fun beginOperation(generation: Long, id: String): Boolean = mutex.withLock {
        val s = state.value
        if (closed || revoking || !s.isGenerationCurrent(generation) ||
            s.connectionState != CentralConnectionState.CONNECTED ||
            s.authorizationState != CentralAuthorizationState.ARMED ||
            s.isOperationInFlight || s.uncertainInFlightOperationId != null || id.isBlank())
            return@withLock false
        operationId = id
        publish(s.copy(isOperationInFlight = true), "Operation started")
        true
    }

    suspend fun finishOperation(generation: Long, id: String, deliveryCertain: Boolean): Boolean =
        mutex.withLock {
            val s = state.value
            if (closed || revoking || !s.isGenerationCurrent(generation) || operationId != id)
                return@withLock false
            operationId = null
            publish(s.copy(isOperationInFlight = false,
                uncertainInFlightOperationId = if (deliveryCertain) s.uncertainInFlightOperationId else id),
                "Operation ended")
            true
        }

    suspend fun addRevocationListener(listener: () -> Unit): Boolean = mutex.withLock {
        if (closed || revoking) false else listeners.add(listener)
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

    private suspend fun revoke(reason: String, destination: CentralConnectionState?,
        shuttingDown: Boolean, expectedGeneration: Long?) = withContext(NonCancellable) {
        val callbacks = mutex.withLock {
            if (closed || revoking || (expectedGeneration != null &&
                    !state.value.isGenerationCurrent(expectedGeneration))) return@withLock null
            revoking = true
            if (shuttingDown) closed = true
            val s = state.value
            publish(s.copy(generation = Math.addExact(s.generation, 1L),
                authorizationState = CentralAuthorizationState.REVOKED,
                connectionState = if (destination != null) CentralConnectionState.DISCONNECTING else s.connectionState,
                isOperationInFlight = false,
                uncertainInFlightOperationId = operationId ?: s.uncertainInFlightOperationId), reason)
            operationId = null
            listeners.toList().also { listeners.clear() }
        } ?: return@withContext
        var failed = false
        try {
            // Always disarm the real gate even when an injected hook fails.
            WriteGate.disarm()
            runCatching { disarmHook() }.onFailure { failed = true }
            runCatching { revokeHook() }.onFailure { failed = true }
            callbacks.forEach { callback -> runCatching { callback() }.onFailure { failed = true } }
        } finally {
            mutex.withLock {
                val s = state.value
                publish(s.copy(connectionState = if (failed) CentralConnectionState.FAULTED
                    else destination ?: s.connectionState,
                    targetDeviceId = if (destination != null) null else s.targetDeviceId,
                    transportType = if (destination != null) null else s.transportType),
                    if (failed) "Revocation hook failed" else reason)
                revoking = false
            }
            if (shuttingDown) scope.cancel()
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
        revoke("Shutdown", CentralConnectionState.DISCONNECTED, true, null)
    }
}
