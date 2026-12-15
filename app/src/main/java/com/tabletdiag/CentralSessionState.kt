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
    val lastUpdatedEpochMs: Long = System.currentTimeMillis()
) {
    fun isGenerationCurrent(callbackGeneration: Long): Boolean =
        generation == callbackGeneration &&
            connectionState in setOf(CentralConnectionState.ATTACHING, CentralConnectionState.CONNECTED)
}
