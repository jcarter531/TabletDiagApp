package com.tabletdiag
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.*
import android.os.Build
class UsbHardwareManager(private val context: Context, private val changed: () -> Unit): AutoCloseable {
 val usb = context.getSystemService(UsbManager::class.java)
 private val action = context.packageName + ".USB_PERMISSION"
 internal class LifecycleSessions(private val root:java.io.File) {
  private val sessions = mutableMapOf<String,PersistentLoggingEngine>()
  @Synchronized fun journal(identity:String, device:DeviceIdentity? = null) = sessions.getOrPut(identity) { PersistentLoggingEngine(root,identity,identity=device) }
  @Synchronized fun end(identity:String) { sessions.remove(identity)?.operation("USB session ended") }
  @Synchronized fun attached(identity:String, device:DeviceIdentity? = null) { end(identity); journal(identity,device).operation("USB attached") }
  @Synchronized fun detached(identity:String) { journal(identity).operation("USB detached"); end(identity) }
  @Synchronized fun close() { sessions.values.forEach { it.operation("USB manager closed") }; sessions.clear() }
 }
 private val sessions = LifecycleSessions(context.noBackupFilesDir)
 private val intelligence = AutomaticHardwareDiscoveryEngine()
 /** Fresh descriptor snapshot; no connection is opened and no downstream identity is inferred. */
 fun passiveIntelligence(d:UsbDevice):HardwareIntelligenceProfile {
  check(devices().any { it.deviceName==d.deviceName && it.deviceId==d.deviceId })
  return intelligence.inspectUsb(d,identify(d))
 }
 /** Explicitly confirmed downstream identity and previously verified profiles only.
  * Caller must establish downstream identity independently; this does not authorize I/O. */
 fun passiveIntelligence(d:UsbDevice, downstream:DeviceIdentity,
     profiles:List<AutomaticHardwareDiscoveryEngine.VerifiedSerialProfile>):HardwareIntelligenceProfile {
  check(devices().any { it.deviceName==d.deviceName && it.deviceId==d.deviceId })
  val adapter=identify(d)
  require(downstream.kind==DeviceIdentity.Kind.CONFIRMED_DOWNSTREAM)
  return intelligence.inspectUsb(d,downstream,adapter,profiles)
 }
 private fun recordPassive(d:UsbDevice) {
  try {
   val p=passiveIntelligence(d)
   journal(d).operation("Passive USB discovery: "+p.transportCandidates.joinToString()+
    "; adapter="+(p.adapter!=null)+"; downstream="+(p.downstream!=null)+
    "; framing="+p.framing.confidence.name)
  } catch(e:Exception) { journal(d).error("Passive USB discovery unavailable: "+e.javaClass.simpleName) }
 }
 private val attachmentNonces = mutableMapOf<String,java.util.UUID>()
 @Synchronized private fun nonce(d:UsbDevice) = attachmentNonces.getOrPut(WriteGate.identity(d)) { java.util.UUID.randomUUID() }
 private fun serial(d:UsbDevice):String? = if(usb.hasPermission(d)) runCatching { d.serialNumber }.getOrNull() else null
 internal fun identify(d:UsbDevice):DeviceIdentity {
  val s=serial(d)
  val peers=devices().filter { it.vendorId==d.vendorId && it.productId==d.productId }
  val unique=s!=null && peers.all { usb.hasPermission(it) && serial(it)!=null } &&
   peers.count { serial(it)?.trim()==s.trim() }==1
  val manufacturer=runCatching { d.manufacturerName }.getOrNull()
  val product=runCatching { d.productName }.getOrNull()
  val label=listOfNotNull(manufacturer,product).joinToString(" ").ifBlank { "USB" }
  val bridge=intelligence.isKnownBridge(d.vendorId,d.productId) || supportsSerial(d)
  return DeviceIdentity.usb(d.vendorId,d.productId,label,s,unique,nonce(d),bridge=bridge)
 }
 private fun journal(d:UsbDevice) = sessions.journal(WriteGate.identity(d),identify(d))
 private val receiver = object: BroadcastReceiver() {
  @Suppress("DEPRECATION")
  override fun onReceive(c:Context,i:Intent) {
   if(i.action==UsbManager.ACTION_USB_DEVICE_DETACHED) WriteGate.disarm()
   val d=i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
   if(d!=null) when(i.action) {
    UsbManager.ACTION_USB_DEVICE_ATTACHED -> { synchronized(this@UsbHardwareManager) { attachmentNonces.remove(WriteGate.identity(d)) }; sessions.attached(WriteGate.identity(d),identify(d)); recordPassive(d) }
    UsbManager.ACTION_USB_DEVICE_DETACHED -> { sessions.detached(WriteGate.identity(d)); synchronized(this@UsbHardwareManager) { attachmentNonces.remove(WriteGate.identity(d)) } }
    action -> { journal(d).operation("USB permission granted="+usb.hasPermission(d)); recordPassive(d) }
   }
   changed()
  }
 }
 init { val f = IntentFilter(action).apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }; if(Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(receiver,f) }
 fun devices() = usb.deviceList.values.sortedBy { it.deviceName }

 enum class InterfaceCapability { USB_SERIAL_BRIDGE, ADB, FASTBOOT, MASS_STORAGE, UNKNOWN }
 data class InterfaceCapabilities(val interfaceId:Int, val alternateSetting:Int, val capabilities:Set<InterfaceCapability>)
 /** Descriptor-based candidates only; permission, transport handshake and authorization remain separate. */
 fun interfaceCapabilities(d:UsbDevice):List<InterfaceCapabilities> {
  val dedicatedBridge=(d.vendorId==0x10c4 && d.productId in listOf(0xea60,0xea70,0xea71)) ||
   (d.vendorId==0x1a86 && d.productId in listOf(0x7523,0x5523)) ||
   (d.vendorId==0x0403 && d.productId in listOf(0x6001,0x6010,0x6011,0x6014,0x6015))
  val serialDriver=runCatching { com.hoho.android.usbserial.driver.UsbSerialProber.getDefaultProber().probeDevice(d) != null }.getOrDefault(false)
  return (0 until d.interfaceCount).map { index ->
   val a=d.getInterface(index)
   val endpoints=(0 until a.endpointCount).map { a.getEndpoint(it) }
   val bulkIn=endpoints.any { it.maxPacketSize>0 && it.type==UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction==UsbConstants.USB_DIR_IN }
   val bulkOut=endpoints.any { it.maxPacketSize>0 && it.type==UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction==UsbConstants.USB_DIR_OUT }
   val bulkPair=bulkIn && bulkOut
   val capability=when {
    !bulkPair -> InterfaceCapability.UNKNOWN
    dedicatedBridge -> if(a.interfaceClass==UsbConstants.USB_CLASS_VENDOR_SPEC ||
      a.interfaceClass==UsbConstants.USB_CLASS_CDC_DATA) InterfaceCapability.USB_SERIAL_BRIDGE else InterfaceCapability.UNKNOWN
    a.interfaceClass==255 && a.interfaceSubclass==66 && a.interfaceProtocol==1 -> InterfaceCapability.ADB
    a.interfaceClass==255 && a.interfaceSubclass==66 && a.interfaceProtocol==3 -> InterfaceCapability.FASTBOOT
    a.interfaceClass==UsbConstants.USB_CLASS_MASS_STORAGE && a.interfaceSubclass==6 && a.interfaceProtocol==0x50 -> InterfaceCapability.MASS_STORAGE
    serialDriver && (a.interfaceClass==UsbConstants.USB_CLASS_CDC_DATA ||
      (a.interfaceClass==UsbConstants.USB_CLASS_VENDOR_SPEC && a.interfaceSubclass==0 && a.interfaceProtocol==0)) -> InterfaceCapability.USB_SERIAL_BRIDGE
    else -> InterfaceCapability.UNKNOWN
   }
   InterfaceCapabilities(a.id,a.alternateSetting,setOf(capability))
  }
 }
 fun capabilities(d:UsbDevice):Set<InterfaceCapability> = interfaceCapabilities(d).flatMap { it.capabilities }.toSet().ifEmpty { setOf(InterfaceCapability.UNKNOWN) }
 fun supportsAdb(d:UsbDevice):Boolean = InterfaceCapability.ADB in capabilities(d)
 fun supportsFastboot(d:UsbDevice):Boolean = InterfaceCapability.FASTBOOT in capabilities(d)
 fun serialPortCount(d:UsbDevice):Int = runCatching {
   com.hoho.android.usbserial.driver.UsbSerialProber.getDefaultProber().probeDevice(d)?.ports?.size ?: 0
 }.getOrDefault(0)
 fun supportsSerial(d:UsbDevice):Boolean = InterfaceCapability.USB_SERIAL_BRIDGE in capabilities(d)
 fun supportsMassStorage(d:UsbDevice):Boolean = InterfaceCapability.MASS_STORAGE in capabilities(d)

 fun request(d: UsbDevice) { journal(d).operation("USB permission requested"); usb.requestPermission(d,PendingIntent.getBroadcast(context,d.deviceId,Intent(action).setPackage(context.packageName),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) }
 fun open(d: UsbDevice): UsbDeviceConnection {
  val j=journal(d); j.operation("USB open requested")
  try {
   check(usb.hasPermission(d)); check(devices().any{it.deviceName==d.deviceName && it.deviceId==d.deviceId})
   val connection=usb.openDevice(d) ?: error("USB permission or connection unavailable")
   j.operation("USB opened"); return connection
  } catch(e:Exception) { j.error("USB open failed: "+e.javaClass.simpleName); throw e }
 }
 fun inspect(d: UsbDevice) = buildString {
 appendLine("VID %04X  PID %04X".format(d.vendorId,d.productId)); appendLine("Class ${d.deviceClass} / ${d.deviceSubclass} / ${d.deviceProtocol}")
 appendLine("Capabilities: "+capabilities(d).joinToString())
 runCatching { passiveIntelligence(d) }.onSuccess { p ->
  appendLine("Passive transport candidates: "+p.transportCandidates.joinToString())
  appendLine("Adapter: "+(p.adapter?.model ?: "Not classified as bridge"))
  appendLine("Downstream: "+(p.downstream?.model ?: "Not established"))
  appendLine("Framing confidence: "+p.framing.confidence.name)
  (p.limitations+p.framing.limitations).forEach { appendLine(it) }
 }.onFailure { appendLine("Passive discovery unavailable: "+it.javaClass.simpleName) }
 for(cap in interfaceCapabilities(d)) appendLine("Interface ${cap.interfaceId} alt ${cap.alternateSetting}: ${cap.capabilities.joinToString()}")
 appendLine(runCatching { "${d.manufacturerName} ${d.productName}" }.getOrDefault("Strings unavailable")); appendLine("Permission: ${usb.hasPermission(d)}")
 for(i in 0 until d.interfaceCount) { val a=d.getInterface(i); appendLine("Interface ${a.id}: class ${a.interfaceClass}, subclass ${a.interfaceSubclass}, protocol ${a.interfaceProtocol}"); for(j in 0 until a.endpointCount) { val e=a.getEndpoint(j); appendLine("  EP %02X type %d packet %d".format(e.address,e.type,e.maxPacketSize)) } }
 }.also { journal(d).operation("USB descriptors: "+it) }
 fun inspectWithStatus(d:UsbDevice):String = inspectWithStatus(d) {}
 internal fun inspectWithStatus(d:UsbDevice, onStatusLength:(Int)->Unit):String = UsbInspection.describe(inspect(d)) {
   if(!usb.hasPermission(d)) { journal(d).error("USB control transfer denied: no permission"); -1 } else {
     val c = open(d)
     val j=journal(d)
     try {
      val buffer=ByteArray(2)
      j.operation("USB control GET_STATUS request=0x80/0 length=2")
      val n=c.controlTransfer(0x80,0,0,0,buffer,2,750)
      if(n in 1..2) j.transfer(PersistentLoggingEngine.Direction.RX,buffer,n)
      if(n<0 || n>2) j.error("USB control transfer failed: returned=$n")
      else if(n<2) j.operation("USB control short transfer: actual=$n requested=2")
      onStatusLength(n)
      n
     } catch(e:Exception) { j.error("USB control exception: "+e.javaClass.simpleName); throw e }
     finally { c.close(); j.operation("USB diagnostic connection closed") }
   }
 }
 @Synchronized override fun close() { WriteGate.disarm(); context.unregisterReceiver(receiver); sessions.close(); attachmentNonces.clear() }
}
