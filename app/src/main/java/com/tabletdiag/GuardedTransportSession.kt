package com.tabletdiag

import java.util.UUID

/**
 * Session-owner contract, not a grant or a hardware verification mechanism.
 * Implementations must use GuardedSerialTransportCore for transmission,
 * preserve platform permission checks, collect bounded actual RX, and persist
 * transfer events with the existing sensitive-data logging policy.
 * A session instance must never be rebound to a different connection.
 */
internal interface GuardedTransportSession : AutoCloseable {
    val sessionId: UUID
    val protocol: DiscoveryTransport

    fun activeDeviceIdentity(): DeviceIdentity?

    /** Live passive intelligence only; null when unavailable or disconnected.
     * Default fails closed until the platform owner supplies its live profile. */
    fun activeIntelligenceProfile(): HardwareIntelligenceProfile? = null
    fun isSessionActive(): Boolean
    fun activePortFraming(): SerialBleConnectionEngine.Framing?
    fun candidateFraming(): SerialFramingCandidate?

    /** Current external authorization, not permission to skip confirmation. */
    fun isAuthorized(expectedIdentity: String): Boolean

    /**
     * Worker-thread exchange. The implementation must check the live session,
     * consume the exact-payload token once through the guarded core, enforce
     * deadline/cancellation and reject stale callbacks. No fabricated RX or
     * successful result on transport failure is permitted in production.
     */
    fun confirmedSerialRequest(
        expectedIdentity: String,
        payload: ByteArray,
        token: String,
        timeoutMillis: Long = 5000,
        maxRxBytes: Int = 65536,
        usageQuery: Boolean = false,
        sensitivePayload: Boolean = true,
        cancelled: () -> Boolean = { false },
        observed: (SerialConsoleManager.IntelligenceObservation) -> Unit
    ): SerialConsoleManager.ExchangeResult

    /**
     * Register an invalidation listener. Notify on disconnect or authorization
     * revocation; invoke outside transport locks. The returned handle removes
     * the listener without changing session authorization.
     */
    fun addRevocationListener(listener: () -> Unit): AutoCloseable

    /** Revoke pending confirmations and transport authorization before notifying. */
    fun revoke()

    override fun close()
}
