package com.tabletdiag
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.usb.UsbDevice
import android.os.Build
import android.app.ActivityManager
object DiagnosticReport {
 fun format(sections:Map<String,String>):String = buildString {
 appendLine("StudioBox 2.3 Beta — Diagnostic report")
 sections.forEach { (name,value) -> appendLine(); appendLine("=== "+name+" ==="); appendLine(value.ifBlank{"No data recorded"}) }
 }
 @SuppressLint("MissingPermission")
 fun collect(context:Context,hw:UsbHardwareManager,serial:SerialConsoleManager,selected:UsbDevice?,armed:Boolean,address:String,rooted:Boolean?,rootEnabled:Boolean,status:String,log:String,hex:String,tools:String):String {
 val usb=hw.devices().joinToString("\n\n"){d -> buildString {
 appendLine("Device: "+d.deviceName)
 appendLine("VID %04X PID %04X".format(d.vendorId,d.productId))
 appendLine("Manufacturer: "+runCatching{d.manufacturerName}.getOrNull())
 appendLine("Product: "+runCatching{d.productName}.getOrNull())
 appendLine(hw.inspect(d))
 for(i in 0 until d.interfaceCount){val a=d.getInterface(i); for(j in 0 until a.endpointCount){val e=a.getEndpoint(j); appendLine("Interface ${a.id} endpoint ${e.address}: direction ${e.direction}, interval ${e.interval}, attributes ${e.attributes}")}}
 }}
 val bluetooth=runCatching {
 val manager=context.getSystemService(BluetoothManager::class.java)
 val connected=manager.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT)
 connected.joinToString("\n"){d -> "Name: "+(d.name ?: "Unknown")+" | Address: "+d.address+" | StudioBox armed: "+serial.bluetoothArmed(d.address)}
 }.getOrElse{"Bluetooth connection information unavailable: "+it.javaClass.simpleName}
 val memory=ActivityManager.MemoryInfo(); context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
 val telemetry="Manufacturer: ${Build.MANUFACTURER}\nModel: ${Build.MODEL}\nAndroid: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\nABI: ${Build.SUPPORTED_ABIS.joinToString()}\nAvailable memory: ${memory.availMem}\nTotal memory: ${memory.totalMem}\nWorkspace free bytes: ${context.filesDir.usableSpace}\nRoot detected: $rooted\nRoot diagnostics enabled: $rootEnabled\nTimestamp UTC: ${java.time.Instant.now()}"
 return format(linkedMapOf("System telemetry" to telemetry,"Connected USB devices" to usb,"Connected Bluetooth GATT devices" to bluetooth,"Authorization" to ("USB UI armed: $armed\nSelected USB: "+(selected?.let{WriteGate.identity(it)} ?: "None")+"\nSelected Bluetooth address: "+address+"\nBluetooth armed: "+serial.bluetoothArmed(address)),"Current status" to status,"Serial text" to log,"Serial HEX" to hex,"ADB / Fastboot / root output" to tools))
 }
}
