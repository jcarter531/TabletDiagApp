package com.tabletdiag

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.hardware.usb.UsbDevice
import com.hoho.android.usbserial.driver.*
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.util.Locale

@SuppressLint("MissingPermission")
class SerialConsoleManager(private val context: Context, private val hardware: UsbHardwareManager, private val receive: (ByteArray)->Unit, private val status: (String)->Unit): AutoCloseable {
    private var port: UsbSerialPort? = null
    private var serialDevice: UsbDevice? = null
    private var io: SerialInputOutputManager? = null
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private val bleAuthorization = BluetoothAuthorization()
    private val engine = SerialBleConnectionEngine(bleAuthorization)
    private var generation = 0L
    private var logger: PersistentLoggingEngine? = null
    private var active: SerialBleConnectionEngine.ActiveWrite? = null
    private var chunk: ByteArray? = null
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
        check(gatt?.device?.address.equals(address, true))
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
    @Synchronized fun connect(d: UsbDevice, framing: SerialBleConnectionEngine.Framing) {
        framing.validate()
        close()
        val driver = UsbSerialProber.getDefaultProber().probeDevice(d) ?: error("Unsupported serial device")
        logger = PersistentLoggingEngine(context.filesDir, WriteGate.identity(d))
        val token = engine.detectUsbSerial(WriteGate.identity(d))
        generation = token
        event("USB device detected")
        val p = driver.ports.first()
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
                check(engine.markUsbSerialTransportReady(token))
                io = SerialInputOutputManager(p, object: SerialInputOutputManager.Listener {
                    override fun onNewData(data: ByteArray) {
                        synchronized(this@SerialConsoleManager) {
                            if (generation == token && port === p) {
                                record(PersistentLoggingEngine.Direction.RX, data)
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
        if (android.os.Build.VERSION.SDK_INT >= 31)
            check(context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        close()
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: error("Bluetooth unavailable")
        logger = PersistentLoggingEngine(context.filesDir, BluetoothAuthorization.identity(normalized))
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
                        if (s != 0 || n != BluetoothProfile.STATE_CONNECTED || !g.discoverServices()) {
                            event("BLE connection lost or discovery failed", true)
                            close()
                        }
                    }
                }
                override fun onServicesDiscovered(g: BluetoothGatt, s: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation) return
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
                        val data = c.value.copyOf()
                        record(PersistentLoggingEngine.Direction.RX, data)
                        receive(data)
                    }
                }
                override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, s: Int) {
                    synchronized(this@SerialConsoleManager) {
                        if (g !== gatt || token != generation || c !== tx) return
                        val id = active ?: return
                        if (engine.activeWrite(token) != id || !bleAuthorization.allowed(g.device.address)) {
                            close()
                            return
                        }
                        val data = chunk
                        active = null
                        chunk = null
                        if (s == 0 && data != null) record(PersistentLoggingEngine.Direction.TX, data)
                        engine.writeCompleted(token, id.chunkId, s)
                        if (engine.currentState() == SerialBleConnectionEngine.State.Disconnected) close()
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE) ?: error("BLE connection rejected")
        } catch (e: Exception) { close(); throw e }
    }
    @Synchronized fun send(bytes: ByteArray, token: String) {
        val p = port
        if (p != null) {
            val d = serialDevice ?: error("USB serial target required")
            WriteGate.checkDevice(context, d)
            check(Confirmation.consume(token, WriteGate.identity(d), PayloadAction.serial(bytes))) { "Confirmation missing or consumed" }
            check(engine.authorizeUsbSerial(generation, true))
            try {
                p.write(bytes, 1000)
                record(PersistentLoggingEngine.Direction.TX, bytes)
            } catch (e: Exception) {
                event("USB write failed; delivery uncertain", true)
                throw e
            } finally { engine.revokeUsbSerial(generation) }
            return
        }
        val g = gatt ?: error("Not connected")
        val c = tx ?: error("BLE UART not ready")
        require(bytes.size in 1..65536)
        check(active == null && engine.currentState() == SerialBleConnectionEngine.State.UserAuthorized)
        bleAuthorization.withAuthorized(g.device.address) {
            check(Confirmation.consume(token, BluetoothAuthorization.identity(g.device.address), PayloadAction.serial(bytes))) { "Confirmation missing or consumed" }
            check(engine.enqueue(generation, bytes, { gen, id, data ->
                if (g !== gatt || c !== tx || gen != generation || active != null) false
                else {
                    active = SerialBleConnectionEngine.ActiveWrite(gen, id)
                    chunk = data.copyOf()
                    c.value = data
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    g.writeCharacteristic(c)
                }
            }, { success -> event(if (success) "BLE write completed" else "BLE write stopped; delivery uncertain", !success) }))
        }
        if (engine.currentState() == SerialBleConnectionEngine.State.Disconnected) close()
    }
    @Synchronized override fun close() {
        val oldGatt = gatt
        gatt = null
        tx = null
        active = null
        chunk = null
        engine.invalidateOutstandingWrites(generation)
        bleAuthorization.reset()
        generation++
        serialDevice = null
        WriteGate.disarm()
        val oldIo = io
        io = null
        val oldPort = port
        port = null
        runCatching { oldIo?.stop() }
        runCatching { oldPort?.close() }
        runCatching { oldGatt?.disconnect() }
        runCatching { oldGatt?.close() }
        logger?.operation("Transport disconnected")
        logger = null
    }
}
