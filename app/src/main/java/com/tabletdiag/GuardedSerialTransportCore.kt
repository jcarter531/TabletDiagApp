package com.tabletdiag

/**
 * Platform-independent execution boundary. The platform owner supplies live
 * permission/attachment evidence and serializes lifecycle callbacks.
 * No session is armed here and no response is generated here.
 */
internal class GuardedSerialTransportCore(
    private val engine: SerialBleConnectionEngine,
    private val bluetooth: BluetoothAuthorization
) {
    internal data class AppliedFraming(
        val framing: SerialBleConnectionEngine.Framing,
        val candidate: SerialFramingCandidate?
    ) {
        fun matchesCandidate(): Boolean {
            framing.validate()
            val c = candidate ?: return false
            return c.baudRate == framing.baud && c.dataBits == framing.bits &&
                c.stopBits == framing.stops && c.parity == when (framing.parity) {
                    SerialBleConnectionEngine.Parity.NONE -> "N"
                    SerialBleConnectionEngine.Parity.EVEN -> "E"
                    SerialBleConnectionEngine.Parity.ODD -> "O"
                }
        }
    }

    private fun remaining(deadlineNanos: Long): Long {
        val nanos = deadlineNanos - System.nanoTime()
        check(nanos > 0) { "Request deadline expired" }
        return (nanos / 1_000_000L).coerceIn(1L, 1000L)
    }

    /** Synchronous USB byte boundary; asynchronous RX remains with the owner.
     * Caller must serialize this with disconnect and log TX/RX through its
     * existing persistent logger. A thrown exception means delivery uncertain.
     */
    fun exchangeUsb(generation: Long, identity: String, framing: AppliedFraming,
        payload: ByteArray, confirmation: String, deadlineNanos: Long,
        connected: () -> Boolean, adapter: SerialByteExchangeAdapter): ByteArray {
        require(payload.size in 1..65536)
        framing.framing.validate()
        check(engine.currentState() == SerialBleConnectionEngine.State.TransportReady)
        val bytes = payload.copyOf()
        try {
            check(WriteGate.allowed(identity, connected()))
            check(Confirmation.consume(confirmation, identity, PayloadAction.serial(bytes)))
            check(engine.authorizeUsbSerial(generation, true))
            try {
                check(WriteGate.allowed(identity, connected()))
                val response = adapter.exchangeBytes(bytes, remaining(deadlineNanos))
                check(connected() && WriteGate.allowed(identity, true))
                remaining(deadlineNanos)
                require(response.size <= 65536)
                return response.copyOf()
            } finally {
                engine.revokeUsbSerial(generation)
            }
        } finally {
            bytes.fill(0)
        }
    }

    /** BLE uses the existing sequential GATT queue, not synchronous USB I/O.
     * The platform must deliver real write callbacks and enforce the deadline
     * while awaiting completion.
     */
    fun enqueueBle(generation: Long, address: String, payload: ByteArray,
        confirmation: String, deadlineNanos: Long, connected: () -> Boolean,
        send: (Long, Long, ByteArray) -> Boolean, complete: (Boolean) -> Unit) {
        require(payload.size in 1..65536)
        val identity = BluetoothAuthorization.identity(address)
        val bytes = payload.copyOf()
        try {
            bluetooth.withAuthorized(address) {
                check(engine.currentState() == SerialBleConnectionEngine.State.UserAuthorized)
                check(WriteGate.allowed(identity, connected()))
                remaining(deadlineNanos)
                check(Confirmation.consume(confirmation, identity, PayloadAction.serial(bytes)))
                check(engine.enqueue(generation, bytes, { gen, id, chunk ->
                    connected() && WriteGate.allowed(identity, true) &&
                        deadlineNanos - System.nanoTime() > 0 && send(gen, id, chunk)
                }, complete))
            }
        } finally {
            bytes.fill(0)
        }
    }

    /** Owner calls on transport loss, cancellation requiring teardown or timeout. */
    fun disconnect(generation: Long) {
        if (engine.invalidateOutstandingWrites(generation)) {
            bluetooth.reset()
            WriteGate.disarm()
        }
    }
}
