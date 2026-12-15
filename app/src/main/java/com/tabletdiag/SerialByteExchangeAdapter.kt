package com.tabletdiag

/**
 * Low-level transport seam, not an authorization or command execution API.
 * SerialConsoleManager must invoke this only beneath its existing authorization,
 * single-use confirmation, framing, bounded timeout, persistent logging and
 * disconnect-revocation guards. Implementations must honor the timeout and
 * propagate transport failures; they must not fabricate target responses.
 */
internal fun interface SerialByteExchangeAdapter {
    fun exchangeBytes(txBytes: ByteArray, timeoutMs: Long): ByteArray
}

/**
 * Bridge identification suggests framing but does not identify or verify
 * the downstream target. Independent genuine target-response evidence must
 * be evaluated separately by the guarded discovery layer.
 */
internal data class SerialFramingCandidate(
    val vendorId: Int,
    val productId: Int,
    val baudRate: Int,
    val dataBits: Int,
    val parity: String,
    val stopBits: Int
) {
    enum class Status { CANDIDATE }

    val status: Status
        get() = Status.CANDIDATE

    companion object {
        fun cp210x(): SerialFramingCandidate =
            SerialFramingCandidate(0x10C4, 0xEA60, 115200, 8, "N", 1)
    }
}
