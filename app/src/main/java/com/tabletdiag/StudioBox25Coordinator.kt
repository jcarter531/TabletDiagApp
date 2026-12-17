package com.tabletdiag

import android.content.Context
import android.bluetooth.BluetoothAdapter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.Locale
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Shared attachment scope. Storage identity is never a hardware authorization token.
 * Consumers must still use their existing transport, SecurityPolicy and Confirmation checks.
 * No hardware operation is performed or authorized by this coordinator.
 */
class StudioBox25Coordinator(context: Context) : AutoCloseable {
    enum class Workspace { COMMAND_DISCOVERY, COMMAND_CENTER, W960_THERMOSTAT, MEMORY_EXPLORER, SESSION_HISTORY_EXPORT }
    enum class Capability { OFFLINE_ONLY, USB_PERMISSION_MISSING, USB_CONNECTED_UNVERIFIED, USB_SERIAL_READY, BLE_CONNECTING, BLE_READY, BLE_PERMISSION_MISSING }
    enum class Transport { USB, USB_SERIAL, BLE, ADB, FASTBOOT, ROOT }
    data class LiveBinding(val scope: Scope, val transport: Transport, val generation: UUID)
    private var liveBinding: LiveBinding? = null
    private val mutableTransportObservation = MutableStateFlow(TransportOwnerObservation())
    val transportObservation: StateFlow<TransportOwnerObservation> =
        mutableTransportObservation.asStateFlow()

    /** Publish immutable owner evidence under the coordinator's existing lock.
     * StateFlow conveys immutable evidence; consumers do not own transport I/O.
     */
    // A serial callback may hold the manager lock. Never acquire the coordinator
    // lock from that callback or call a transport from inside this evidence lock.
    private val evidenceLock = Any()
    private fun publishTransportObservation(capability: Capability, authorization: Authorization) = synchronized(evidenceLock) {
        val previous = mutableTransportObservation.value
        val binding = liveBinding?.takeIf { it.scope === scope }
        val target = device?.let { WriteGate.identity(it) }
            ?: bleAddress?.let { BluetoothAuthorization.identity(it) }
            ?: if (binding?.transport == Transport.ROOT) "tablet-host-root" else null
        val owner = if (binding == null || target == null) TransportOwnerObservation(previous.revision)
            else TransportOwnerObservation(
                revision = previous.revision,
                bindingId = binding.generation.toString(),
                sessionId = binding.scope.sessionId.toString(),
                transportType = binding.transport.name,
                targetDeviceId = target,
                transportReady = (binding.transport == Transport.USB_SERIAL && capability == Capability.USB_SERIAL_READY) ||
                    (binding.transport == Transport.BLE && capability == Capability.BLE_READY),
                gateArmed = authorization == Authorization.EXTERNAL_GATE_ARMED
            )
        val next = previous.withOwner(owner)
        if (next != previous)
            mutableTransportObservation.value = next.copy(revision = Math.addExact(previous.revision, 1L))
        Unit
    }

    private fun observed(result: State): State {
        publishTransportObservation(result.capability, result.authorization)
        return result
    }
    private var rootAvailable: (() -> Boolean)? = null
    enum class Authorization { LOCKED, EXTERNAL_GATE_ARMED }
    data class Scope internal constructor(
        val identity: DeviceIdentity,
        val sessionId: UUID,
        val logger: PersistentLoggingEngine,
        internal val attachment: UUID
    )
    data class State(val capability: Capability, val authorization: Authorization,
                     val scope: Scope?, val workspace: Workspace?, val cleanupPending: Boolean,
                     val loggingHealthy: Boolean)
    private val app = context.applicationContext
    private val root = app.noBackupFilesDir
    private val usb = app.getSystemService(UsbManager::class.java)
    private val workRoot = File(app.cacheDir, "studiobox25-working")
    private val instanceRoot = File(workRoot, UUID.randomUUID().toString())
    private var device: UsbDevice? = null
    private var serialOwner: SerialConsoleManager? = null
    private var bleAddress: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val monitor = object : Runnable {
        override fun run() {
            synchronized(this@StudioBox25Coordinator) {
                if (closed || scope == null) return
                state()
                if (scope != null) handler.postDelayed(this, 500)
            }
        }
    }
    private fun blePermitted(): Boolean =
        Build.VERSION.SDK_INT < 31 || app.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Coordinator owns the manager it creates; callers must not reconnect it independently. */
    @Synchronized fun attachUsbSerial(d: UsbDevice, identity: DeviceIdentity,
        hardware: UsbHardwareManager, framing: SerialBleConnectionEngine.Framing,
        receive: (ByteArray)->Unit, status: (String)->Unit): Scope =
        attachUsbSerial(d,identity,hardware,framing,null,receive,status)

    @Synchronized fun attachUsbSerial(d:UsbDevice, identity:DeviceIdentity,
        hardware:UsbHardwareManager, framing:SerialBleConnectionEngine.Framing, portIndex:Int?,
        receive:(ByteArray)->Unit, status:(String)->Unit):Scope {
        check(hardware.supportsSerial(d)) { "USB serial interface unavailable" }
        val next = attach(d, identity)
        liveBinding = LiveBinding(next, Transport.USB_SERIAL, UUID.randomUUID())
        publishTransportObservation(Capability.USB_CONNECTED_UNVERIFIED, Authorization.LOCKED)
        val manager = ownedManager(next, hardware, receive, status)
        try {
            manager.connect(d, framing, portIndex)
            handler.removeCallbacks(monitor)
            handler.postDelayed(monitor, 500)
            return next
        } catch (e: Exception) { reset(); throw e }
    }

    @Synchronized fun attachBle(address: String, identity: DeviceIdentity,
        hardware: UsbHardwareManager, receive: (ByteArray)->Unit, status: (String)->Unit): Scope {
        check(!closed && blePermitted())
        val normalized = address.uppercase(Locale.ROOT)
        require(BluetoothAdapter.checkBluetoothAddress(normalized))
        reset()
        check(!cleanupPending)
        val session = UUID.randomUUID()
        val next = Scope(identity, session, PersistentLoggingEngine(root,
            BluetoothAuthorization.identity(normalized), session, identity = identity), UUID.randomUUID())
        scope = next
        bleAddress = normalized
        liveBinding = LiveBinding(next, Transport.BLE, UUID.randomUUID())
        publishTransportObservation(Capability.BLE_CONNECTING, Authorization.LOCKED)
        val manager = ownedManager(next, hardware, receive, status)
        try {
            manager.connectBle(normalized)
            next.logger.operation("BLE attachment session opened")
            handler.postDelayed(monitor, 500)
            return next
        } catch (e: Exception) { reset(); throw e }
    }

    private fun ownedManager(expected: Scope, hardware: UsbHardwareManager,
        receive: (ByteArray)->Unit, status: (String)->Unit): SerialConsoleManager {
        val manager = SerialConsoleManager(app, hardware, { bytes ->
            val copy = bytes.copyOf()
            handler.post { if (current(expected)) receive(copy) else copy.fill(0) }
        }, { message ->
            handler.post { if (current(expected)) status(message) }
        })
        manager.bindSession(expected) { handler.post { onSerialDisconnected(expected) } }
        val ownerId = expected.sessionId.toString()
        manager.observeWrites { id, completed ->
            synchronized(evidenceLock) {
                val old = mutableTransportObservation.value
                mutableTransportObservation.value = if (completed == null) old.writeStarted(ownerId, id)
                    else old.writeEnded(ownerId, id, completed)
            }
        }
        serialOwner = manager
        return manager
    }

    /** Reflect external authorization only; payload confirmation remains in the manager. */
    @Synchronized fun armBle(expected: Scope) {
        check(current(expected))
        val address = checkNotNull(bleAddress)
        checkNotNull(serialOwner).armBluetooth(address)
        state()
    }
    @Synchronized fun revokeSerial(expected: Scope) {
        if (scope === expected) reset()
    }
    @Synchronized fun sendSerial(expected: Scope, bytes: ByteArray, token: String) {
        check(current(expected))
        checkNotNull(serialOwner).send(bytes, token)
    }
    @Synchronized fun onPermissionChanged() { state() }
    @Synchronized fun onSerialDisconnected(expected: Scope) {
        if (scope === expected) reset()
    }
    private var scope: Scope? = null
    private var workspace: Workspace? = null
    private var closed = false
    private var cleanupPending = false
    val commandDiscovery = CommandDiscoveryEngine()
    val commandCenter = CommandCenterEngine()
    val thermostat = W960ThermostatEngine()
    // Index both current private storage and legacy serial/BLE storage without moving logs.
    val history = SessionHistoryEngine(root, listOf(app.filesDir))
    val exports = SessionExportManager(history)

    private fun present(d: UsbDevice): Boolean = usb?.deviceList?.values?.any {
        WriteGate.identity(it) == WriteGate.identity(d)
    } == true
    private fun permitted(d: UsbDevice): Boolean = present(d) && usb?.hasPermission(d) == true

    @Synchronized fun attach(d: UsbDevice, identity: DeviceIdentity): Scope {
        check(!closed)
        require(identity.vendorId == d.vendorId && identity.productId == d.productId)
        check(permitted(d)) { "USB target absent or permission missing" }
        reset()
        check(!cleanupPending) { "Temporary working file cleanup pending" }
        val session = UUID.randomUUID()
        val logger = PersistentLoggingEngine(root, WriteGate.identity(d), session, identity = identity)
        val next = Scope(identity, session, logger, UUID.randomUUID())
        device = d
        scope = next
        liveBinding = LiveBinding(next, Transport.USB, UUID.randomUUID())
        publishTransportObservation(Capability.USB_CONNECTED_UNVERIFIED, Authorization.LOCKED)
        handler.removeCallbacks(monitor)
        handler.postDelayed(monitor, 500)
        logger.operation("Attachment session opened")
        return next
    }

    /** Select a native transport only after descriptor and permission checks.
     * This binds ownership, not authorization or a successful protocol handshake.
     */
    @Synchronized fun attachNative(d: UsbDevice, identity: DeviceIdentity,
        hardware: UsbHardwareManager, transport: Transport): LiveBinding {
        require(transport == Transport.ADB || transport == Transport.FASTBOOT)
        check(if (transport == Transport.ADB) hardware.supportsAdb(d) else hardware.supportsFastboot(d)) {
            "Requested native interface unavailable"
        }
        val next = attach(d, identity)
        return LiveBinding(next, transport, UUID.randomUUID()).also {
            liveBinding = it
            publishTransportObservation(Capability.USB_CONNECTED_UNVERIFIED, Authorization.LOCKED)
            next.logger.operation("Native interface selected: "+transport.name)
        }
    }

    /** Root is a local diagnostic session, not evidence of downstream access. */
    @Synchronized fun attachRoot(identity: DeviceIdentity, available: () -> Boolean): LiveBinding {
        check(!closed && available()) { "Root access unavailable" }
        reset()
        check(!cleanupPending)
        check(available()) { "Root access unavailable" }
        val session = UUID.randomUUID()
        val next = Scope(identity, session, PersistentLoggingEngine(root, "tablet-host-root", session), UUID.randomUUID())
        scope = next
        rootAvailable = available
        return LiveBinding(next, Transport.ROOT, UUID.randomUUID()).also {
            liveBinding = it
            publishTransportObservation(Capability.OFFLINE_ONLY, Authorization.LOCKED)
            next.logger.operation("Local root diagnostic session opened")
            handler.postDelayed(monitor, 500)
        }
    }

    /** Local native tool diagnostics have a separate host journal, never a USB
     * authorization or a root session. Availability must be checked by the caller. */
    @Synchronized fun openNativeHostJournal(available: () -> Boolean): PersistentLoggingEngine {
        check(!closed && available()) { "Native host tool unavailable" }
        return PersistentLoggingEngine(root, "tablet-host-native").also {
            it.operation("Local native diagnostic session opened")
        }
    }

    /** Return the root journal only while its original binding and permission remain valid. */
    @Synchronized fun rootJournal(expected: LiveBinding): PersistentLoggingEngine {
        check(expected.transport == Transport.ROOT && currentBinding(expected)) { "Root session unavailable" }
        return expected.scope.logger
    }

    @Synchronized fun activeBinding(): LiveBinding? {
        state()
        return liveBinding
    }
    @Synchronized fun currentBinding(expected: LiveBinding): Boolean {
        state()
        return !closed && liveBinding === expected && scope === expected.scope
    }
    @Synchronized fun recordTransport(expected: LiveBinding, success: Boolean): Boolean {
        if (!currentBinding(expected)) return false
        val label = "Transport "+expected.transport.name+" operation "+if(success) "completed" else "failed"
        return if(success) expected.scope.logger.operation(label) else expected.scope.logger.error(label)
    }
    @Synchronized fun revokeTransport(expected: LiveBinding) {
        if (liveBinding === expected) reset()
    }
    @Synchronized fun serialManager(expected: LiveBinding): SerialConsoleManager {
        check(currentBinding(expected))
        check(expected.transport == Transport.USB_SERIAL || expected.transport == Transport.BLE)
        return checkNotNull(serialOwner)
    }

    /** A session view is permanently bound to one attachment, never to the
     * coordinator's next connection. The manager remains the sole I/O owner. */
    @Synchronized internal fun guardedSession(expected: LiveBinding): GuardedTransportSession {
        val manager = serialManager(expected)
        return object : GuardedTransportSession {
            override val sessionId = expected.scope.sessionId
            override val protocol = if (expected.transport == Transport.USB_SERIAL)
                DiscoveryTransport.USB_SERIAL else DiscoveryTransport.BLE_UART

            override fun isSessionActive(): Boolean = synchronized(this@StudioBox25Coordinator) {
                currentBinding(expected) && serialOwner === manager
            }

            override fun activeDeviceIdentity(): DeviceIdentity? =
                if (isSessionActive()) expected.scope.identity else null

            override fun activePortFraming(): SerialBleConnectionEngine.Framing? =
                if (isSessionActive()) manager.activeSerialFraming() else null

            override fun candidateFraming(): SerialFramingCandidate? =
                if (isSessionActive()) manager.serialFramingCandidate() else null

            override fun isAuthorized(expectedIdentity: String): Boolean =
                synchronized(this@StudioBox25Coordinator) {
                    if (!isSessionActive()) return@synchronized false
                    val actual = device?.let { WriteGate.identity(it) }
                        ?: bleAddress?.let { BluetoothAuthorization.identity(it) }
                    actual == expectedIdentity &&
                        state().authorization == Authorization.EXTERNAL_GATE_ARMED &&
                        WriteGate.allowed(expectedIdentity, true)
                }

            override fun confirmedSerialRequest(expectedIdentity: String, payload: ByteArray,
                token: String, timeoutMillis: Long, maxRxBytes: Int, usageQuery: Boolean,
                sensitivePayload: Boolean, cancelled: () -> Boolean,
                observed: (SerialConsoleManager.IntelligenceObservation) -> Unit
            ): SerialConsoleManager.ExchangeResult {
                val stop = { cancelled() || !isSessionActive() }
                check(!stop() && isAuthorized(expectedIdentity))
                try {
                    return manager.executeIntelligenceRequest(expectedIdentity, payload, token,
                        usageQuery=usageQuery, sensitivePayload=sensitivePayload,
                        timeoutMillis=timeoutMillis, maxRxBytes=maxRxBytes, cancelled=stop) {
                        if (!stop()) observed(it)
                    }
                } finally {
                    if (stop()) revoke()
                }
            }

            override fun addRevocationListener(listener: () -> Unit): AutoCloseable {
                val removed = java.util.concurrent.atomic.AtomicBoolean(false)
                val watch = object : Runnable {
                    override fun run() {
                        if (removed.get()) return
                        val active = isSessionActive()
                        val authorized = synchronized(this@StudioBox25Coordinator) {
                            val id = device?.let { WriteGate.identity(it) }
                                ?: bleAddress?.let { BluetoothAuthorization.identity(it) }
                            active && id != null && isAuthorized(id)
                        }
                        if (!active || (wasAuthorized && !authorized)) {
                            if (removed.compareAndSet(false,true)) listener()
                        } else {
                            wasAuthorized = authorized
                            if (!removed.get()) handler.postDelayed(this, 100)
                        }
                    }
                    private var wasAuthorized = synchronized(this@StudioBox25Coordinator) {
                        val id = device?.let { WriteGate.identity(it) }
                            ?: bleAddress?.let { BluetoothAuthorization.identity(it) }
                        id != null && isAuthorized(id)
                    }
                }
                handler.post(watch)
                return AutoCloseable { removed.set(true); handler.removeCallbacks(watch) }
            }

            override fun revoke() { revokeTransport(expected) }
            override fun close() { revoke() }
        }
    }

    @Synchronized fun state(): State {
        if (liveBinding?.transport == Transport.ROOT) {
            if (runCatching { rootAvailable?.invoke() == true }.getOrDefault(false).not()) reset()
            return observed(State(Capability.OFFLINE_ONLY, Authorization.LOCKED, scope, workspace,
                cleanupPending, scope?.logger?.storageFailure == false))
        }
        val d = device
        val owner = serialOwner
        val address = bleAddress
        val transport = owner?.connectionState()
        val ready = transport == SerialBleConnectionEngine.State.TransportReady ||
            transport == SerialBleConnectionEngine.State.UserAuthorized
        if (address != null) {
            val capability = when {
                !blePermitted() -> Capability.BLE_PERMISSION_MISSING
                transport == SerialBleConnectionEngine.State.Disconnected || owner == null -> Capability.OFFLINE_ONLY
                ready -> Capability.BLE_READY
                else -> Capability.BLE_CONNECTING
            }
            if (capability == Capability.BLE_PERMISSION_MISSING || capability == Capability.OFFLINE_ONLY) reset()
            val armed = capability == Capability.BLE_READY && scope != null &&
                transport == SerialBleConnectionEngine.State.UserAuthorized && owner?.bluetoothArmed(address) == true
            return observed(State(capability, if (armed) Authorization.EXTERNAL_GATE_ARMED else Authorization.LOCKED,
                scope, workspace, cleanupPending, scope?.logger?.storageFailure == false))
        }
        val capability = when {
            d == null || !present(d) -> Capability.OFFLINE_ONLY
            !permitted(d) -> Capability.USB_PERMISSION_MISSING
            owner != null && transport == SerialBleConnectionEngine.State.Disconnected -> Capability.OFFLINE_ONLY
            owner != null && ready -> Capability.USB_SERIAL_READY
            else -> Capability.USB_CONNECTED_UNVERIFIED
        }
        if (d != null && capability !in setOf(Capability.USB_CONNECTED_UNVERIFIED, Capability.USB_SERIAL_READY)) reset()
        val armed = d != null && scope != null &&
            capability in setOf(Capability.USB_CONNECTED_UNVERIFIED, Capability.USB_SERIAL_READY) &&
            WriteGate.allowed(WriteGate.identity(d), permitted(d))
        return observed(State(capability, if (armed) Authorization.EXTERNAL_GATE_ARMED else Authorization.LOCKED,
            scope, workspace, cleanupPending, scope?.logger?.storageFailure == false))
    }

    /** All workspaces receive the same attachment scope, never a new session on navigation. */
    @Synchronized fun enter(next: Workspace): Scope? {
        check(!closed)
        state()
        workspace = next
        scope?.logger?.operation("Workspace entered: ${next.name}")
        return scope
    }

    @Synchronized fun current(expected: Scope): Boolean {
        state()
        return !closed && scope === expected
    }

    /** Fixed event labels only; do not route credentials or raw command payloads here. */
    @Synchronized fun record(expected: Scope, source: Workspace, success: Boolean): Boolean {
        if (!current(expected)) return false
        val label = "Workspace ${source.name} operation " + if (success) "completed" else "failed"
        return if (success) expected.logger.operation(label) else expected.logger.error(label)
    }

    /** Copies only into an instance-owned cache directory; never deletes user source files. */
    @Synchronized fun importWorkingFile(input: InputStream, maxBytes: Long): File {
        check(!closed)
        state()
        check(!cleanupPending)
        require(maxBytes in 1..(512L * 1024 * 1024))
        if (!instanceRoot.isDirectory && !instanceRoot.mkdirs()) throw IOException("Working directory unavailable")
        check(instanceRoot.canonicalFile.parentFile == workRoot.canonicalFile)
        val file = File.createTempFile("import-", ".bin", instanceRoot)
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException("Import stream made no progress")
                    if (n.toLong() > maxBytes - total) throw IOException("Import exceeds limit")
                    output.write(buffer, 0, n)
                    total += n
                }
            }
            return file
        } catch (e: Exception) {
            if (!file.delete()) cleanupPending = true
            throw e
        }
    }

    /** Global disarm must cover the separate coordinator-owned Bluetooth gate as well as USB.
     * BLE revocation disconnects the owned transport (its existing fail-closed behavior).
     * A USB attachment remains available for read-only work.
     */
    @Synchronized fun disarmWrites() {
        WriteGate.disarm()
        if (bleAddress != null) reset()
        else state()
    }

    /** Call from the USB detach receiver; unrelated detach events do not end the session. */
    @Synchronized fun onDetach(detached: UsbDevice) {
        if (device?.let { WriteGate.identity(it) == WriteGate.identity(detached) } == true) reset()
    }

    @Synchronized fun reset() {
        WriteGate.disarm()
        val old = scope
        scope = null
        liveBinding = null
        publishTransportObservation(Capability.OFFLINE_ONLY, Authorization.LOCKED)
        rootAvailable = null
        val owner = serialOwner
        serialOwner = null
        bleAddress = null
        handler.removeCallbacks(monitor)
        runCatching { owner?.close() }.onFailure { old?.logger?.error("Serial transport cleanup failed") }
        device = null
        workspace = null
        old?.logger?.operation("Attachment session closed")
        cleanupPending = !cleanWorkingFiles()
    }

    private fun cleanWorkingFiles(): Boolean = try {
        val path = instanceRoot.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            // walk does not follow symbolic links by default.
            Files.walk(path).use { entries ->
                entries.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
        !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) { false } catch (_: SecurityException) { false }

    @Synchronized override fun close() {
        reset()
        closed = true
    }
}
