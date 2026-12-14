package com.tabletdiag
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.Build
class UsbHardwareManager(private val context: Context, private val changed: () -> Unit): AutoCloseable {
 val usb = context.getSystemService(UsbManager::class.java)
 private val action = context.packageName + ".USB_PERMISSION"
 private val receiver = object: BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if(i.action==UsbManager.ACTION_USB_DEVICE_DETACHED) WriteGate.disarm(); changed() } }
 init { val f = IntentFilter(action).apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }; if(Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(receiver,f) }
 fun devices() = usb.deviceList.values.sortedBy { it.deviceName }
 fun request(d: UsbDevice) { usb.requestPermission(d,PendingIntent.getBroadcast(context,d.deviceId,Intent(action).setPackage(context.packageName),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) }
 fun open(d: UsbDevice): UsbDeviceConnection { check(usb.hasPermission(d)); check(devices().any{it.deviceName==d.deviceName && it.deviceId==d.deviceId}); return usb.openDevice(d) ?: error("USB permission or connection unavailable") }
 fun inspect(d: UsbDevice) = buildString {
 appendLine("VID %04X  PID %04X".format(d.vendorId,d.productId)); appendLine("Class ${d.deviceClass} / ${d.deviceSubclass} / ${d.deviceProtocol}")
 appendLine(runCatching { "${d.manufacturerName} ${d.productName}" }.getOrDefault("Strings unavailable")); appendLine("Permission: ${usb.hasPermission(d)}")
 for(i in 0 until d.interfaceCount) { val a=d.getInterface(i); appendLine("Interface ${a.id}: class ${a.interfaceClass}, subclass ${a.interfaceSubclass}, protocol ${a.interfaceProtocol}"); for(j in 0 until a.endpointCount) { val e=a.getEndpoint(j); appendLine("  EP %02X type %d packet %d".format(e.address,e.type,e.maxPacketSize)) } }
 }
 fun inspectWithStatus(d:UsbDevice):String = UsbInspection.describe(inspect(d)) {
   if(!usb.hasPermission(d)) -1 else {
     val c = open(d)
     try { c.controlTransfer(0x80,0,0,0,ByteArray(2),2,750) } finally { c.close() }
   }
 }
 override fun close() { context.unregisterReceiver(receiver) }
}
