package com.tabletdiag

import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import android.bluetooth.*
import android.content.Context
import android.hardware.usb.UsbDevice
import com.hoho.android.usbserial.driver.*
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.util.Locale

/** A multi-port adapter requires an explicit valid zero-based port selection. */
internal fun resolveSerialPortIndex(portCount:Int,requested:Int?):Int {
    require(portCount>0) { "No USB serial ports available" }
    val index=requested ?: if(portCount==1) 0 else error("Select a USB serial port")
    require(index in 0 until portCount) { "Selected USB serial port unavailable" }
    return index
}

internal fun canStartTransportConnection(launching:Boolean,state:SerialBleConnectionEngine.State):Boolean =
    !launching && state !in setOf(SerialBleConnectionEngine.State.DeviceDetected,
        SerialBleConnectionEngine.State.PermissionGranted,SerialBleConnectionEngine.State.Connecting)

class SerialConsoleManager(private val context: Context, private val hardware: UsbHardwareManager, private val receive: (ByteArray)->Unit, private val status: (String)->Unit): AutoCloseable {
    private val passiveDiscovery = AutomaticHardwareDiscoveryEngine()
    private val responseDecoder = AutomaticResponseDecoder()
    private val adaptiveLearning = AdaptiveCommandLearningEngine()
    private var passiveProfile: HardwareIntelligenceProfile? = null
    @Synchronized fun intelligenceProfile(): HardwareIntelligenceProfile? = passiveProfile

    /** No default baud is guessed. Only an independently verified downstream profile is used. */
    @Synchronized fun connectVerified(d: UsbDevice, downstream: DeviceIdentity,
        profiles: List<AutomaticHardwareDiscoveryEngine.VerifiedSerialProfile>, portIndex:Int?=null): Boolean {
        val profile = hardware.passiveIntelligence(d,downstream,profiles)
        val framing = profile.framing.framing
        if (framing == null || profile.framing.confidence != IntelligenceConfidence.Verified) {
            status(profile.framing.limitations.joinToString("; "))
            return false
        }
        connect(d,framing,portIndex)
        passiveProfile = profile
        return true
    }

    data class IntelligenceObservation(val decoded: AutomaticResponseDecoder.Result,
        val learned: List<AdaptiveCommandLearningEngine.LearnedCommand>)
    /** Explicit confirmed exchange, never an automatic transmission. Unknown responses default
     * to sensitive; caller must establish that the response is safe for ephemeral display.
     * Learning is limited to explicit usage queries and current owned sessions. */
    fun executeIntelligenceRequest(expectedIdentity: String, bytes: ByteArray, token: String,
        usageQuery: Boolean = false, sensitivePayload: Boolean = true,
        timeoutMillis: Long = 5000, maxRxBytes: Int = 65536,
        cancelled: () -> Boolean = { false },
        observed: (IntelligenceObservation) -> Unit): ExchangeResult {
        val snapshot = synchronized(this) {
            Triple(generation,ownerScope?.sessionId,
                if (serialDevice != null) DiscoveryTransport.USB_SERIAL else DiscoveryTransport.BLE_UART)
        }
        val payload = bytes.copyOf()
        try {
            val result = executeRequest(expectedIdentity,payload,token,timeoutMillis=timeoutMillis,
                idleMillis=minOf(250L,timeoutMillis),maxRxBytes=maxRxBytes,cancelled=cancelled)
            val complete = result.txSucceeded && !result.deliveryUncertain &&
                result.end in setOf(ResponseEnd.IDLE,ResponseEnd.DELIMITER)
            val decoded = responseDecoder.decode(result.rx,truncated=!complete,sensitivePayload=sensitivePayload)
            val query = payload.toString(Charsets.US_ASCII).trimEnd('\r','\n')
            val learned = if (complete && usageQuery && !decoded.rawViewSuppressed &&
                snapshot.second != null && query in setOf("help","?","custom ?"))
                adaptiveLearning.learn(result.rx,snapshot.second!!,snapshot.third) else emptyList()
            if (!cancelled()) synchronized(this) {
                if (generation == snapshot.first && ownerScope?.sessionId == snapshot.second &&
                    transportPermitted() && snapshot.second != null)
                    observed(IntelligenceObservation(decoded,learned))
            }
            return result
        } finally { payload.fill(0) }
    }
    private var appliedSerialFraming: SerialBleConnectionEngine.Framing? = null

    /** Last successfully applied USB port parameters, not downstream verification. */
    @Synchronized fun activeSerialFraming(): SerialBleConnectionEngine.Framing? {
        val p = port ?: return null
        if (!p.isOpen || !transportPermitted()) return null
        return appliedSerialFraming?.copy()
    }

    private var framingCandidate: SerialFramingCandidate? = null
    @Synchronized internal fun serialFramingCandidate(): SerialFramingCandidate? = framingCandidate

    // USB writes are synchronous; genuine RX remains owned by the existing
    // asynchronous listener and bounded Exchange accumulator. Never read the
    // port concurrently with SerialInputOutputManager or fabricate a reply.
    private var byteExchangeAdapter: SerialByteExchangeAdapter? = null
    private var port: UsbSerialPort? = null
    private var serialDevice: UsbDevice? = null
    private var io: SerialInputOutputManager? = null
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private val bleAuthorization = BluetoothAuthorization()
    private val engine = SerialBleConnectionEngine(bleAuthorization)
    private val guardedCore = GuardedSerialTransportCore(engine, bleAuthorization)
    private var generation = 0L
    private var logger: PersistentLoggingEngine? = null
    private var ownerScope: StudioBox25Coordinator.Scope? = null
    private var writeObserver: ((String, Boolean?) -> Unit)? = null
    private var observedWrite: String? = null

    /** null signals start. true means transport completion only, never a device response. */
    @Synchronized internal fun observeWrites(observer: (String, Boolean?) -> Unit) {
        check(port == null && gatt == null && ownerScope != null && writeObserver == null)
        writeObserver = observer
    }

    private fun writing() {
        if (observedWrite != null) return // One identity across all BLE chunks.
        val observer = writeObserver ?: return
        val id = java.util.UUID.randomUUID().toString()
        observedWrite = id
        observer(id, null)
    }

    private fun endWrite(completed: Boolean) {
        val id = observedWrite ?: return
        observedWrite = null
        writeObserver?.invoke(id, completed)
    }
    private var ownerInvalidated: (() -> Unit)? = null
    /** Bind before connecting; callback is dispatched outside the manager lock. */
    @Synchronized fun bindSession(scope: StudioBox25Coordinator.Scope, onInvalidated: () -> Unit) {
        check(port == null && gatt == null && exchange == null)
        ownerScope = scope
        ownerInvalidated = onInvalidated
    }
    private var active: SerialBleConnectionEngine.ActiveWrite? = null
    private var chunk: ByteArray? = null
    enum class ResponseEnd { IDLE, DELIMITER, TIMEOUT, CANCELLED, DISCONNECTED, FAILED, LIMIT }
    data class ExchangeResult(val txBytes: Int, val rx: ByteArray, val txSucceeded: Boolean,
        val end: ResponseEnd, val deliveryUncertain: Boolean) {
        val rxBytes: Int get() = rx.size
    }
    private class Exchange(val generation: Long, val limit: Int, val delimiter: ByteArray?, val deadline: Long) {
        val rx = ByteArrayOutputStream()
        var txBytes = 0
        var txSucceeded = false
        var uncertain = false
        var end: ResponseEnd? = null
        var lastRx = System.nanoTime()
        var matched = 0
        val prefix = IntArray(delimiter?.size ?: 0).also { p ->
            if (delimiter != null) for (i in 1 until delimiter.size) {
                var j = p[i-1]
                while (j > 0 && delimiter[i] != delimiter[j]) j = p[j-1]
                if (delimiter[i] == delimiter[j]) j++
                p[i] = j
            }
        }
    }
    private var exchange: Exchange? = null
    private fun acceptRx(data: ByteArray) {
        val e = exchange ?: return
        if (e.generation != generation || e.end != null) return
        for (b in data) {
            if (e.rx.size() == e.limit) { e.end = ResponseEnd.LIMIT; break }
            e.rx.write(b.toInt())
            e.lastRx = System.nanoTime()
            val d = e.delimiter
            if (d != null) {
                while (e.matched > 0 && b != d[e.matched]) e.matched = e.prefix[e.matched-1]
                if (b == d[e.matched]) e.matched++
                if (e.matched == d.size) { e.end = ResponseEnd.DELIMITER; break }
            }
        }
    }
    private fun hasBlePermission() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    private fun requireBlePermission() { if (!hasBlePermission()) throw SecurityException("Bluetooth connect permission required") }
    /** Blocking worker-thread API. Counts confirmed TX bytes, not attempted bytes.
     * RX is bounded observed stream data, not proof of a causal device reply. */
    fun executeRequest(expectedIdentity: String, bytes: ByteArray, token: String,
        timeoutMillis: Long = 5000, idleMillis: Long = 250, delimiter: ByteArray? = null,
        maxRxBytes: Int = 65536, cancelled: () -> Boolean = { false }): ExchangeResult {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        require(bytes.size in 1..65536 && maxRxBytes in 1..65536)
        require(timeoutMillis in 1..60000 && idleMillis in 1..timeoutMillis)
        require(delimiter == null || delimiter.size in 1..256)
        val payload = bytes.copyOf()
        val deadline = System.nanoTime() + timeoutMillis * 1000000L
        check(!cancelled()) { "Cancelled" }
        val e = synchronized(this) {
            check(exchange == null && active == null) { "Transport busy" }
            check((serialDevice?.let { WriteGate.identity(it) } ?: bleIdentity) == expectedIdentity) 
            Exchange(generation,maxRxBytes,delimiter?.copyOf(),deadline).also { exchange = it }
        }
        try {
            val cancelledBeforeSend = cancelled()
            synchronized(this) {
                if (e.generation != generation || e.end != null) e.end = ResponseEnd.DISCONNECTED
                else if (cancelledBeforeSend) e.end = ResponseEnd.CANCELLED
                else try { sendInternal(payload,token) } catch (_: Exception) {
                    e.end = ResponseEnd.FAILED
                }
            }
            while (true) {
                val stop = cancelled()
                val result = synchronized(this) {
                    val now = System.nanoTime()
                    if (e.generation != generation) { if(e.end == null) e.end = ResponseEnd.DISCONNECTED }
                    else if (!transportPermitted()) { e.end = ResponseEnd.DISCONNECTED; event("Transport detached or permission revoked", true); close() }
                    else if (stop && (e.end == null || active != null)) e.end = ResponseEnd.CANCELLED
                    else if (now >= deadline && (e.end == null || active != null)) e.end = ResponseEnd.TIMEOUT
                    else if (e.txSucceeded && e.end == null && e.rx.size() > 0 && now-e.lastRx >= idleMillis*1000000L) e.end = ResponseEnd.IDLE
                    if (e.end != null && (!e.txSucceeded && active != null)) {
                        if (e.end != ResponseEnd.DELIMITER && e.end != ResponseEnd.LIMIT) { e.uncertain = true; close() }
                    }
                    if (e.end != null && active == null) ExchangeResult(e.txBytes,e.rx.toByteArray(),e.txSucceeded,e.end!!,e.uncertain) else null
                }
                if (result != null) return result
                Thread.sleep(10)
            }
        } finally {
            synchronized(this) {
                if (exchange === e) {
                    if (active != null) close()
                    exchange = null
                }
            }
            payload.fill(0)
        }
    }
    private fun transportPermitted(): Boolean {
        val d = serialDevice
        return if(d != null) hardware.usb.hasPermission(d) && hardware.devices().any { WriteGate.identity(it)==WriteGate.identity(d) }
        else gatt != null && hasBlePermission() && bleAuthorization.allowed(bleAddress ?: "")
    }
    private var bleAddress: String? = null
    private val bleIdentity: String? get() = bleAddress?.let { BluetoothAuthorization.identity(it) }
    private fun event(message: String, failure: Boolean = false) {
        if (failure) logger?.error(message) else logger?.operation(message)
        status(message)
    }
    private fun record(direction: PersistentLoggingEngine.Direction, bytes: ByteArray) {
        // Arbitrary serial streams may contain credentials spanning multiple packets.
        logger?.transfer(direction, bytes, bytes.size, sensitivity = PersistentLoggingEngine.Sensitivity.SECRET)
    }
    @Synchronized fun connectionState() = engine.currentState()
    @Synchronized fun armBluetooth(address: String) {
        requireBlePermission()
        check(gatt != null && bleAddress.equals(address, true))
        bleAuthorization.arm(address)
        if (!engine.authorizationGranted(generation) && engine.currentState() != SerialBleConnectionEngine.State.UserAuthorized) {
            bleAuthorization.disarm()
            error("BLE transport not ready")
        }
        event("BLE user authorized")
    }
    @Synchronized fun disarmBluetooth() {
        if (gatt != null) close() else bleAuthorization.disarm()
    }
    @Synchronized fun bluetoothArmed(address: String) = bleAuthorization.allowed(address)
    fun connect(d: UsbDevice, baud: Int) = connect(d, SerialBleConnectionEngine.Framing(baud))
    @Synchronized fun connect(d: UsbDevice, framing: SerialBleConnectionEngine.Framing, portIndex:Int?=null) {
        framing.validate()
        check(exchange == null) { "Command exchange busy" }
        val driver = UsbSerialProber.getDefaultProber().probeDevice(d) ?: error("Unsupported serial device")
        val selectedPort=resolveSerialPortIndex(driver.ports.size,portIndex)
        val p = driver.ports[selectedPort]
        closeTransport(false)
        passiveProfile = runCatching { hardware.passiveIntelligence(d) }.getOrNull()
        status("Serial framing configured by caller; passive descriptors do not verify baud or framing.")
        logger = ownerScope?.logger ?: PersistentLoggingEngine(context.filesDir, WriteGate.identity(d))
        val token = engine.detectUsbSerial(WriteGate.identity(d))
        generation = token
        event("USB device detected")
        event("USB serial port ${selectedPort+1} of ${driver.ports.size} selected")
        try {
            val c = hardware.open(d)
            try {
                check(engine.permission(token))
                check(engine.connecting(token))
                p.open(c)
                p.setParameters(framing.baud, framing.bits,
                    if (framing.stops == 1) UsbSerialPort.STOPBITS_1 else UsbSerialPort.STOPBITS_2,
                    when (framing.parity) {
                        SerialBleConnectionEngine.Parity.NONE -> UsbSerialPort.PARITY_NONE
                        SerialBleConnectionEngine.Parity.EVEN -> UsbSerialPort.PARITY_EVEN
                        SerialBleConnectionEngine.Parity.ODD -> UsbSerialPort.PARITY_ODD
                    })
                port = p
                serialDevice = d
                appliedSerialFraming = framing.copy()
                framingCandidate = if (d.vendorId == 0x10C4 && d.productId == 0xEA60)
                    SerialFramingCandidate.cp210x() else null
                byteExchangeAdapter = SerialByteExchangeAdapter { data, timeoutMs ->
                    check(generation == token && port === p && serialDevice === d)
                    check(transportPermitted())
                    require(timeoutMs in 1..1000)
                    writing()
                    p.write(data, timeoutMs.toInt())
                    // No synchronous RX: the guarded listener delivers real bytes.
                    ByteArray(0)
                }
                check(engine.markUsbSerialTransportReady(token))
                io = SerialInputOutputManager(p, object: SerialInputOutputManager.Listener {
                    override fun onNewData(data: ByteArray) {
                        synchronized(this@SerialConsoleManager) {
                            if (generation == token && port === p) {
                                if (!transportPermitted()) { event("USB permission lost or device detached",true); close(); return }
                                record(PersistentLoggingEngine.Direction.RX, data)
                                acceptRx(data)
                                receive(data)
                            }
                        }
                    }
                    override fun onRunError(e: Exception) {
                        synchronized(this@SerialConsoleManager) {
                            if (generation == token && port === p) {
                                event("USB serial transport error", true)
                                close()
                            }
                        }
                    }
                }).also { it.start() }
                event("USB serial connected")
            } catch (e: Exception) {
                runCatching { p.close() }
                c.close()
                throw e
            }
        } catch (e: Exception) {
            event("USB connection failed", true)
            close()
            throw e
        }
    }
    @Synchronized fun connectBle(address: String) {
        val normalized = address.uppercase(Locale.ROOT)
        require(BluetoothAdapter.checkBluetoothAddress(normalized))
        if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Bluetooth connect permission required")
        }
        check(exchange == null) { "Command exchange busy" }
        closeTransport(false)
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: error("Bluetooth unavailable")
        logger = ownerScope?.logger ?: PersistentLoggingEngine(context.filesDir, BluetoothAuthorization.identity(normalized))
        bleAddress = normalized
        val token = engine.detect(normalized)
        generation = token
        check(engine.permission(token))
        check(engine.connecting(token))
        event("BLE connecting")
        try {
            gatt = adapter.getRemoteDevice(normalized).connectGatt(context, false, object: BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, s: Int, n: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation) return
                        if (!hasBlePermission()) { event("BLE permission revoked",true); close(); return }
                        try {
                        if (s != 0 || n != BluetoothProfile.STATE_CONNECTED || !g.discoverServices()) {
                            event("BLE connection lost or discovery failed", true)
                            close()
                        }
                        } catch (_: SecurityException) { close() }
                    }
                }
                override fun onServicesDiscovered(g: BluetoothGatt, s: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation) return
                        if (!hasBlePermission()) { close(); return }
                        try {
                        if (s == 0) {
                            val identity = ownerScope?.identity ?: DeviceIdentity.usb(0,0,"BLE device",null,false,java.util.UUID.randomUUID())
                            passiveProfile = runCatching { passiveDiscovery.inspectBle(identity,g.services) }.getOrNull()
                            passiveProfile?.let { status("Passive BLE candidates: "+it.transportCandidates.joinToString()+"; "+it.limitations.joinToString("; ")) }
                        }
                        val svc = g.getService(SerialBleConnectionEngine.SERVICE)
                        val write = svc?.getCharacteristic(SerialBleConnectionEngine.RX)
                        val notify = svc?.getCharacteristic(SerialBleConnectionEngine.TX)
                        val d = notify?.getDescriptor(SerialBleConnectionEngine.CCCD)
                        if (s != 0 || svc == null || write == null || notify == null || d == null ||
                            !engine.verifyNordic(token, svc.uuid, write.uuid, notify.uuid, write.properties, notify.properties, d.uuid) ||
                            !g.setCharacteristicNotification(notify, true)) {
                            event("Nordic UART verification failed", true)
                            close()
                            return
                        }
                        tx = write
                        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        if (!g.writeDescriptor(d)) { event("BLE subscription rejected", true); close() }
                        } catch (_: SecurityException) { close() }
                    }
                }
                override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, s: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation || d.characteristic.uuid != SerialBleConnectionEngine.TX ||
                            d.characteristic.service.uuid != SerialBleConnectionEngine.SERVICE) return
                        if (engine.notificationCompleted(token, d.uuid, s, s == 0)) event("BLE UART connected")
                        else { event("BLE subscription failed", true); close() }
                    }
                }
                override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation || c.uuid != SerialBleConnectionEngine.TX ||
                            c.service.uuid != SerialBleConnectionEngine.SERVICE) return
                        if (engine.currentState() !in setOf(SerialBleConnectionEngine.State.TransportReady, SerialBleConnectionEngine.State.UserAuthorized)) return
                        if (!hasBlePermission()) { event("BLE permission revoked",true); close(); return }
                        val data = c.value.copyOf()
                        record(PersistentLoggingEngine.Direction.RX, data)
                        acceptRx(data)
                        receive(data)
                    }
                }
                override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, s: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation || c !== tx) return
                        val id = active ?: return
                        if (engine.activeWrite(token) != id || !hasBlePermission() || !bleAuthorization.allowed(bleAddress ?: "")) {
                            close()
                            return
                        }
                        val data = chunk
                        active = null
                        chunk = null
                        if (s == 0 && data != null) {
                            exchange?.let { it.txBytes += data.size }
                            record(PersistentLoggingEngine.Direction.TX, data)
                        }
                        engine.writeCompleted(token, id.chunkId, s)
                        if (engine.currentState() == SerialBleConnectionEngine.State.Disconnected) close()
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE) ?: error("BLE connection rejected")
        } catch (e: SecurityException) { close(); throw e }
        catch (e: Exception) { close(); throw e }
    }
    @Synchronized fun send(bytes: ByteArray, token: String) {
        check(exchange == null) { "Command exchange busy" }
        sendInternal(bytes,token)
    }
    private fun sendInternal(bytes: ByteArray, token: String) {
        val p = port
        if (p != null) {
            val d = serialDevice ?: error("USB serial target required")
            try {
                exchange?.uncertain = true
                val deadline = exchange?.deadline ?: (System.nanoTime() + 1_000_000_000L)
                val framing = GuardedSerialTransportCore.AppliedFraming(
                    checkNotNull(activeSerialFraming()), framingCandidate)
                val immediateRx = guardedCore.exchangeUsb(generation, WriteGate.identity(d),
                    framing, bytes, token, deadline, { port === p && p.isOpen && transportPermitted() },
                    checkNotNull(byteExchangeAdapter))
                check(immediateRx.isEmpty()) { "USB RX must use the guarded listener" }
                endWrite(true)
                exchange?.let { it.txBytes = bytes.size; it.txSucceeded = true; it.uncertain = false }
                record(PersistentLoggingEngine.Direction.TX, bytes)
            } catch (e: Exception) {
                endWrite(false)
                event("USB write failed; delivery uncertain", true)
                throw e
            }
            return
        }
        requireBlePermission()
        val g = gatt ?: error("Not connected")
        val address = checkNotNull(bleAddress)
        val c = tx ?: error("BLE UART not ready")
        require(bytes.size in 1..65536)
        check(active == null && engine.currentState() == SerialBleConnectionEngine.State.UserAuthorized)
        val deadline = exchange?.deadline ?: (System.nanoTime() + 5_000_000_000L)
        guardedCore.enqueueBle(generation, address, bytes, token, deadline,
            { gatt === g && tx === c && transportPermitted() }, { gen, id, data ->
                if (g !== gatt || c !== tx || gen != generation || active != null) false
                else {
                    active = SerialBleConnectionEngine.ActiveWrite(gen, id)
                    chunk = data.copyOf()
                    c.value = data
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    try { requireBlePermission(); writing(); g.writeCharacteristic(c) } catch (_: SecurityException) { false }
                }
            }, { success -> endWrite(success); exchange?.let { it.txSucceeded = success; it.uncertain = !success; if (!success && it.end == null) it.end = ResponseEnd.FAILED }; event(if (success) "BLE write completed" else "BLE write stopped; delivery uncertain", !success) })
        if (engine.currentState() == SerialBleConnectionEngine.State.Disconnected) close()
    }
    @Synchronized override fun close() { closeTransport(true) }
    private fun closeTransport(invalidateOwner: Boolean) {
        exchange?.let { if (it.end == null) it.end = ResponseEnd.DISCONNECTED; if (active != null) it.uncertain = true }
        val oldGatt = gatt
        bleAddress = null
        gatt = null
        tx = null
        active = null
        chunk?.fill(0)
        chunk = null
        endWrite(false)
        guardedCore.disconnect(generation)
        bleAuthorization.reset()
        generation++
        serialDevice = null
        appliedSerialFraming = null
        byteExchangeAdapter = null
        framingCandidate = null
        passiveProfile = null
        WriteGate.disarm()
        val oldIo = io
        io = null
        val oldPort = port
        port = null
        runCatching { oldIo?.stop() }
        runCatching { oldPort?.close() }
        try { oldGatt?.disconnect() } catch (_: SecurityException) { }
        try { oldGatt?.close() } catch (_: SecurityException) { }
        logger?.operation("Transport disconnected")
        logger = null
        if(invalidateOwner) {
            val callback = ownerInvalidated
            writeObserver = null
            ownerScope = null
            ownerInvalidated = null
            if(callback != null) android.os.Handler(android.os.Looper.getMainLooper()).post { callback() }
        }
    }
}
