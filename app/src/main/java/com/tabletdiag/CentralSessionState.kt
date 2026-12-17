package com.tabletdiag

enum class CentralConnectionState { DISCONNECTED, ATTACHING, CONNECTED, DISCONNECTING, FAULTED }
enum class CentralAuthorizationState { DISARMED, ARMED, REVOKED }

data class CentralSessionSnapshot(
    val sessionId: String = "",
    val generation: Long = 0,
    val connectionState: CentralConnectionState = CentralConnectionState.DISCONNECTED,
    val authorizationState: CentralAuthorizationState = CentralAuthorizationState.DISARMED,
    val transportType: String? = null,
    val targetDeviceId: String? = null,
    val isOperationInFlight: Boolean = false,
    val uncertainInFlightOperationId: String? = null,
    val lastTransitionReason: String = "Initial state",
    val lastUpdatedEpochMs: Long = System.currentTimeMillis(),
    /** Non-null only for a live, coordinator-owned attachment projection. */
    val ownerBindingId: String? = null
) {
    fun isGenerationCurrent(callbackGeneration: Long): Boolean =
        generation == callbackGeneration &&
            connectionState in setOf(CentralConnectionState.ATTACHING, CentralConnectionState.CONNECTED)
}

/**
 * Immutable evidence from the sole transport owner. A descriptor, permission,
 * or selected native interface is ATTACHING, not a successful handshake.
 * gateArmed describes an existing external gate and cannot grant a write.
 */
data class TransportOwnerObservation(
    val revision: Long = 0L,
    val bindingId: String? = null,
    val sessionId: String? = null,
    val transportType: String? = null,
    val targetDeviceId: String? = null,
    val transportReady: Boolean = false,
    val gateArmed: Boolean = false,
    val activeWriteId: String? = null,
    val uncertainWriteId: String? = null
) {
    init {
        require(revision >= 0)
        require(uncertainWriteId == null || uncertainWriteId.isNotBlank())
        require(activeWriteId == null || (activeWriteId.isNotBlank() && bindingId != null &&
            transportType in setOf("USB_SERIAL", "BLE") && activeWriteId != uncertainWriteId))
        if (bindingId == null) {
            require(sessionId == null && transportType == null && targetDeviceId == null)
            require(!transportReady && !gateArmed)
        } else {
            require(bindingId.isNotBlank() && !sessionId.isNullOrBlank() &&
                !transportType.isNullOrBlank() && !targetDeviceId.isNullOrBlank())
            require(transportType in setOf("USB", "USB_SERIAL", "BLE", "ADB", "FASTBOOT", "ROOT"))
            require(!transportReady || transportType in setOf("USB_SERIAL", "BLE"))
            require(!gateArmed || transportType != "ROOT")
            require(transportType != "BLE" || !gateArmed || transportReady)
        }
    }
}

/** Metadata only. Never grants authorization, retries a request, or records payloads.
 * The first unresolved delivery remains visible for this coordinator's lifetime.
 */
internal fun TransportOwnerObservation.withOwner(next: TransportOwnerObservation): TransportOwnerObservation {
    val retained = bindingId != null && bindingId == next.bindingId && sessionId == next.sessionId &&
        targetDeviceId == next.targetDeviceId && transportType == next.transportType
    return next.copy(revision = revision,
        activeWriteId = if (retained) activeWriteId else null,
        uncertainWriteId = uncertainWriteId ?: if (retained) null else activeWriteId)
}

internal fun TransportOwnerObservation.writeStarted(owner: String, id: String): TransportOwnerObservation {
    if (sessionId != owner || activeWriteId != null || id.isBlank() || uncertainWriteId == id ||
        transportType !in setOf("USB_SERIAL", "BLE")) return this
    return copy(revision = Math.addExact(revision, 1L), activeWriteId = id)
}

internal fun TransportOwnerObservation.writeEnded(owner: String, id: String, completed: Boolean): TransportOwnerObservation {
    if (sessionId != owner || activeWriteId != id) return this
    return copy(revision = Math.addExact(revision, 1L), activeWriteId = null,
        uncertainWriteId = uncertainWriteId ?: if (completed) null else id)
}
