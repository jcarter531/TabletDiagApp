package com.tabletdiag
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.hardware.usb.UsbDevice
import com.hoho.android.usbserial.driver.*
import com.hoho.android.usbserial.util.SerialInputOutputManager
import java.util.UUID
@SuppressLint("MissingPermission")
class SerialConsoleManager(private val context: Context, private val hardware: UsbHardwareManager, private val receive: (ByteArray)->Unit, private val status: (String)->Unit): AutoCloseable {
 private var port: UsbSerialPort? = null; private var serialDevice: UsbDevice? = null
 private var io: SerialInputOutputManager? = null
 @Volatile private var gatt: BluetoothGatt? = null
 private val bleAuthorization = BluetoothAuthorization()
 fun armBluetooth(address:String) { bleAuthorization.arm(address) }
 fun disarmBluetooth() { bleAuthorization.disarm() }
 fun bluetoothArmed(address:String) = bleAuthorization.allowed(address)
 @Volatile private var tx: BluetoothGattCharacteristic? = null
 private val service = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
 private val rxId = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
 private val txId = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
 fun connect(d: UsbDevice, baud: Int) { close(); val driver=UsbSerialProber.getDefaultProber().probeDevice(d) ?: error("Unsupported serial device"); val c=hardware.open(d); val p=driver.ports.first(); try { p.open(c); p.setParameters(baud,8,UsbSerialPort.STOPBITS_1,UsbSerialPort.PARITY_NONE); port=p; serialDevice=d; io=SerialInputOutputManager(p,object: SerialInputOutputManager.Listener { override fun onNewData(data: ByteArray) { receive(data) }; override fun onRunError(e: Exception) { status(e.message ?: "Serial error") } }).also { it.start() }; status("USB serial connected") } catch(e:Exception) { runCatching { p.close() }; c.close(); throw e } }
 fun connectBle(address: String) { require(BluetoothAdapter.checkBluetoothAddress(address.uppercase(java.util.Locale.ROOT))); if(android.os.Build.VERSION.SDK_INT>=31) check(context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)==android.content.pm.PackageManager.PERMISSION_GRANTED); close(); val adapter=context.getSystemService(BluetoothManager::class.java).adapter ?: error("Bluetooth unavailable"); gatt=adapter.getRemoteDevice(address).connectGatt(context,false,object: BluetoothGattCallback() {
 override fun onConnectionStateChange(g:BluetoothGatt,s:Int,n:Int) { if(g!==gatt) return; if(s==0 && n==BluetoothProfile.STATE_CONNECTED) g.discoverServices() else { bleAuthorization.disconnect(g.device.address); tx=null; status("BLE state $n status $s") } }
 override fun onServicesDiscovered(g:BluetoothGatt,s:Int) { if(g!==gatt) return; val svc=g.getService(service); val rx=svc?.getCharacteristic(rxId); tx=svc?.getCharacteristic(txId); if(s!=0 || rx==null || tx==null) { status("Nordic UART service unavailable"); return }; val d=rx.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")); if(d==null || !g.setCharacteristicNotification(rx,true)) { status("BLE notification setup failed"); return }; d.value=BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; if(!g.writeDescriptor(d)) status("BLE subscription failed") }
 override fun onDescriptorWrite(g:BluetoothGatt,d:BluetoothGattDescriptor,s:Int) { if(g!==gatt) return; if(s==0) bleAuthorization.connected(g.device.address) else bleAuthorization.disconnect(g.device.address); status(if(s==0) "BLE UART connected" else "BLE subscription error $s") }
 override fun onCharacteristicChanged(g:BluetoothGatt,c:BluetoothGattCharacteristic) { if(g===gatt) receive(c.value.copyOf()) }
 },BluetoothDevice.TRANSPORT_LE) }
 fun send(bytes:ByteArray,token:String) {
 val p=port
 if(p!=null) { val d=serialDevice ?: error("USB serial target required"); WriteGate.checkDevice(context,d); check(Confirmation.consume(token,WriteGate.identity(d),PayloadAction.serial(bytes))){"Confirmation missing or consumed"}; p.write(bytes,1000); return }
 val g=gatt ?: error("Not connected"); val c=tx ?: error("BLE UART not ready"); val address=g.device.address
 require(bytes.size in 1..20) { "BLE write limited to 1–20 bytes" }
 bleAuthorization.withAuthorized(address) {
 check(Confirmation.consume(token,BluetoothAuthorization.identity(address),PayloadAction.serial(bytes))){"Confirmation missing or consumed"}
 check(g===gatt && c===tx){"Bluetooth connection changed"}
 c.value=bytes; c.writeType=BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; check(g.writeCharacteristic(c)) { "BLE write rejected" }
 }
 }
 override fun close() { bleAuthorization.reset(); serialDevice=null; WriteGate.disarm(); io?.stop(); io=null; runCatching { port?.close() }; port=null; runCatching { gatt?.disconnect(); gatt?.close() }; gatt=null; tx=null }
}
