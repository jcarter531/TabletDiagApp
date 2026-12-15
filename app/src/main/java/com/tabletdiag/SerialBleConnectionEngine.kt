package com.tabletdiag

import java.util.Locale
import java.util.UUID

/** Transport adapter must serialize callbacks and supply the original generation and write ID. */
class SerialBleConnectionEngine(private val authorization: BluetoothAuthorization) {
    enum class State { Disconnected, DeviceDetected, PermissionGranted, Connecting, TransportReady, UserAuthorized }
    enum class Parity { NONE, EVEN, ODD }
    data class Framing(val baud: Int = 115200, val bits: Int = 8,
                       val parity: Parity = Parity.NONE, val stops: Int = 1) {
        fun validate(): Framing {
            require(baud in setOf(9600, 19200, 38400, 57600, 115200, 230400) &&
                bits in 7..8 && stops in 1..2) { "Unsupported USB serial framing" }
            return this
        }
    }
    data class ScanResult(val address: String, val rssi: Int)
    companion object {
        val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val RX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val TX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
    private var state = State.Disconnected
    private var generation = 0L
    private var target: String? = null
    private var scanGeneration = 0L
    private var scanning = false
    private val results = LinkedHashMap<String, ScanResult>()
    private var characteristicsVerified = false
    private var usbSerial = false
    data class ActiveWrite(val generation: Long, val chunkId: Long)
    private var sequence = 0L
    private var pending: Transfer? = null
    private class Transfer(val bytes: ByteArray, val send: (Long, Long, ByteArray) -> Boolean,
                           val complete: (Boolean) -> Unit, var offset: Int = 0,
                           var inFlight: Long = 0, var size: Int = 0)
    @Synchronized fun currentState(): State {
        if (!usbSerial && state == State.UserAuthorized && target?.let { authorization.allowed(it) } != true)
            revoke()
        return state
    }
    @Synchronized fun detect(address: String): Long {
        require(address.isNotBlank())
        disconnect()
        target = address
        state = State.DeviceDetected
        return generation
    }
    @Synchronized fun detectUsbSerial(identity: String): Long {
        val token = detect(identity)
        usbSerial = true
        return token
    }
    @Synchronized fun markUsbSerialTransportReady(token: Long): Boolean =
        usbSerial && transition(token, State.Connecting, State.TransportReady)

    /** Caller must enforce WriteGate and consume the payload-specific Confirmation before writing.
     * This state transition does not itself grant hardware write permission. */
    @Synchronized fun authorizeUsbSerial(token: Long, authorized: Boolean): Boolean =
        usbSerial && authorized && transition(token, State.TransportReady, State.UserAuthorized)

    @Synchronized fun revokeUsbSerial(token: Long) {
        if (usbSerial && token == generation && state == State.UserAuthorized)
            state = State.TransportReady
    }
    @Synchronized fun activeWrite(token: Long): ActiveWrite? {
        if (usbSerial || token != generation || currentState() != State.UserAuthorized) return null
        return pending?.let { ActiveWrite(generation, it.inFlight) }
    }
    /** Close the old GATT session before accepting new writes: Android callbacks have no chunk ID.
     * Call synchronously on external authorization revocation or transport loss. */
    @Synchronized fun invalidateOutstandingWrites(token: Long): Boolean {
        if (token != generation) return false
        disconnect()
        return true
    }
    @Synchronized fun permission(token: Long): Boolean = transition(token, State.DeviceDetected, State.PermissionGranted)
    @Synchronized fun connecting(token: Long): Boolean = transition(token, State.PermissionGranted, State.Connecting)
    private fun transition(token: Long, from: State, to: State): Boolean {
        if (token != generation || state != from) return false
        state = to
        return true
    }
    @Synchronized fun verifyNordic(token: Long, service: UUID, rx: UUID, tx: UUID,
        rxProperties: Int, txProperties: Int, descriptor: UUID?): Boolean {
        if (usbSerial || token != generation || state != State.Connecting) return false
        characteristicsVerified = service == SERVICE && rx == RX && tx == TX &&
            rxProperties and 0x08 != 0 && txProperties and 0x10 != 0 && descriptor == CCCD
        return characteristicsVerified
    }
    @Synchronized fun notificationCompleted(token: Long, descriptor: UUID, status: Int,
        enabled: Boolean): Boolean {
        if (usbSerial || token != generation || state != State.Connecting || !characteristicsVerified ||
            descriptor != CCCD) return false
        if (status != 0 || !enabled) { disconnect(); return false }
        authorization.connected(checkNotNull(target))
        state = State.TransportReady
        return true
    }
    /** Call only after the existing explicit user confirmation flow succeeds. */
    @Synchronized fun authorizationGranted(token: Long): Boolean {
        if (usbSerial || token != generation || state != State.TransportReady ||
            target?.let { authorization.allowed(it) } != true) return false
        state = State.UserAuthorized
        return true
    }
    @Synchronized fun startScan(): Long {
        results.clear()
        scanning = true
        return ++scanGeneration
    }
    @Synchronized fun scanResult(token: Long, address: String, rssi: Int): Boolean {
        if (!scanning || token != scanGeneration || address.isBlank()) return false
        val key = address.uppercase(Locale.ROOT)
        if (key !in results && results.size >= 128) return false
        results[key] = ScanResult(key, rssi)
        return true
    }
    @Synchronized fun stopScan(token: Long) {
        if (token == scanGeneration) scanning = false
    }
    @Synchronized fun scanSnapshot(): List<ScanResult> = results.values.toList()
    @Synchronized fun enqueue(token: Long, bytes: ByteArray,
        send: (Long, Long, ByteArray) -> Boolean, complete: (Boolean) -> Unit): Boolean {
        if (usbSerial || token != generation || currentState() != State.UserAuthorized ||
            pending != null || bytes.isEmpty() || bytes.size > 65536) return false
        pending = Transfer(bytes.copyOf(), send, complete)
        dispatch()
        return true
    }
    private fun dispatch() {
        val transfer = pending ?: return
        val address = target
        if (state != State.UserAuthorized || address == null || !authorization.allowed(address)) {
            revoke(); return
        }
        transfer.size = minOf(20, transfer.bytes.size - transfer.offset)
        transfer.inFlight = ++sequence
        val accepted = try {
            authorization.withAuthorized(address) {
                transfer.send(generation, transfer.inFlight,
                    transfer.bytes.copyOfRange(transfer.offset, transfer.offset + transfer.size))
            }
        } catch (_: Exception) { false }
        if (!accepted && pending === transfer) disconnect()
    }
    @Synchronized fun writeCompleted(token: Long, writeId: Long, status: Int) {
        val transfer = pending ?: return
        if (token != generation || writeId != transfer.inFlight) return
        if (currentState() != State.UserAuthorized) return
        if (status != 0) { disconnect(); return }
        transfer.offset += transfer.size
        if (transfer.offset == transfer.bytes.size) finish(true) else dispatch()
    }
    private fun finish(success: Boolean) {
        val transfer = pending ?: return
        pending = null
        transfer.bytes.fill(0)
        transfer.complete(success)
    }
    @Synchronized fun revoke() {
        if (pending != null) { disconnect(); return }
        authorization.disarm()
        if (state == State.UserAuthorized) state = State.TransportReady
        finish(false)
    }
    @Synchronized fun disconnect() {
        generation++
        target?.let { authorization.disconnect(it) }
        target = null
        state = State.Disconnected
        characteristicsVerified = false
        usbSerial = false
        finish(false)
    }
}
