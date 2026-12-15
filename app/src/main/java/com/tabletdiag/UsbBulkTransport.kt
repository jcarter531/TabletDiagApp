package com.tabletdiag
import android.hardware.usb.*
import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPrivateCrtKeySpec
import java.security.spec.RSAPublicKeySpec
import java.security.interfaces.RSAPrivateCrtKey
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher
import android.util.Base64
import java.math.BigInteger

class UsbBulkTransport(private val context: Context, private val connection: UsbDeviceConnection, private val device: UsbDevice, protocol: Int): AutoCloseable {
 /** Per-operation counters include framing and authentication wire bytes, but never
  * expose authentication payloads or headers. Response capture is memory-only. */
 data class TransferSnapshot(val transmittedByteCount:Long,val receivedByteCount:Long,
  val response:ByteArray,val responseTruncated:Boolean,val completed:Boolean,
  val authenticationBytesExcluded:Boolean)
 private val capture=java.io.ByteArrayOutputStream()
 private var txCount=0L
 private var rxCount=0L
 private var truncated=false
 private var completed=false
 private var authExcluded=false
 private fun beginCapture(){capture.reset();txCount=0;rxCount=0;truncated=false;completed=false;authExcluded=false}
 private fun captureResponse(bytes:ByteArray){
  val count=minOf(bytes.size,65536-capture.size())
  if(count>0) capture.write(bytes,0,count)
  if(count<bytes.size) truncated=true
 }
 /** Snapshot is available after success or failure; returned bytes are a defensive copy. */
 @Synchronized fun transferSnapshot()=TransferSnapshot(txCount,rxCount,capture.toByteArray(),truncated,completed,authExcluded)
 private val journal = journalFor(context,device)
 private val iface=(0 until device.interfaceCount).map{device.getInterface(it)}.firstOrNull{it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==protocol} ?: error("Protocol interface unavailable")
 private val endpoints=(0 until iface.endpointCount).map{iface.getEndpoint(it)}.filter{it.type==UsbConstants.USB_ENDPOINT_XFER_BULK}
 private val input=endpoints.first{it.direction==UsbConstants.USB_DIR_IN}
 private val output=endpoints.first{it.direction==UsbConstants.USB_DIR_OUT}
 init { check(connection.claimInterface(iface,true)){"Cannot claim USB interface"} }
 private fun write(b:ByteArray, sensitivity:PersistentLoggingEngine.Sensitivity = PersistentLoggingEngine.Sensitivity.NORMAL){
  var offset=0
  while(offset<b.size){
   val requested=minOf(16384,b.size-offset)
   val n=tracked(journal,PersistentLoggingEngine.Direction.TX,b,offset,requested,sensitivity){connection.bulkTransfer(output,b,offset,requested,5000).also{if(it in 1..requested) txCount+=it.toLong()}}
   check(n>0 && n<=requested){"USB write failed"};offset+=n
  }
 }
 private fun read(max:Int,sensitivity:PersistentLoggingEngine.Sensitivity = PersistentLoggingEngine.Sensitivity.NORMAL):ByteArray {
  val b=ByteArray(max)
  val n=tracked(journal,PersistentLoggingEngine.Direction.RX,b,0,b.size,sensitivity){connection.bulkTransfer(input,b,b.size,15000).also{if(it in 1..max) rxCount+=it.toLong()}}
  check(n>0 && n<=max){"USB read failed or timed out"};return b.copyOf(n)
 }
 private fun exact(n:Int,sensitivity:PersistentLoggingEngine.Sensitivity):ByteArray {val b=ByteArray(n);var pos=0;while(pos<n){val part=read(minOf(16384,n-pos),sensitivity);part.copyInto(b,pos);pos+=part.size};return b}
 @Synchronized fun fastboot(command:String, image:java.io.InputStream?=null, size:Long=0, log:(String)->Unit){
  beginCapture()
  FastbootFrame.command(command); if(!SecurityPolicy.fastbootAllowed(command)) WriteGate.checkDevice(context,device)
  fun response(allowData:Boolean=false):String {repeat(1024){val (tag,body)=FastbootFrame.parse(read(64).also{captureResponse(it)});when(tag){"INFO"->log(body);"OKAY"->{log(body);return body};"FAIL"->error(body);"DATA"->{check(allowData);return body};else->error("Invalid fastboot response")}};error("Too many responses")}
  if(command.startsWith("flash:") || command=="boot"){require(image!=null && size in 1..0xffffffffL);write("download:%08x".format(size).toByteArray());check(response(true).toLong(16)==size);var left=size;val buf=ByteArray(16384);while(left>0){val n=image.read(buf,0,minOf(left,buf.size.toLong()).toInt());check(n>0);WriteGate.checkDevice(context,device);write(buf.copyOf(n));left-=n};response()}
  if(!SecurityPolicy.fastbootAllowed(command)) WriteGate.checkDevice(context,device);write(command.toByteArray());response();completed=true
 }
 private fun code(s:String)=ByteBuffer.wrap(s.toByteArray(Charsets.US_ASCII)).order(ByteOrder.LITTLE_ENDIAN).int
 private fun send(c:String,a:Int,b:Int,data:ByteArray=byteArrayOf()){val cmd=code(c);val h=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);h.putInt(cmd).putInt(a).putInt(b).putInt(data.size).putInt(data.sumOf{it.toInt() and 255}).putInt(cmd.inv());val sensitivity=adbTxSensitivity(c);if(c=="AUTH") authExcluded=true;write(h.array(),sensitivity);write(data,sensitivity)}
 private data class Packet(val cmd:Int,val a:Int,val b:Int,val data:ByteArray)
 private fun packet():Packet {val h=ByteBuffer.wrap(exact(24,PersistentLoggingEngine.Sensitivity.ADB_AUTH)).order(ByteOrder.LITTLE_ENDIAN);val c=h.int;val a=h.int;val b=h.int;val n=h.int;val sum=h.int;check(h.int==c.inv() && n in 0..4096);val sensitivity=adbRxSensitivity(c);val data=exact(n,sensitivity);check(sum==data.sumOf{it.toInt() and 255} || sum==0);if(c==code("AUTH")) authExcluded=true;return Packet(c,a,b,data)}
 fun adbShell(command:String,log:(String)->Unit)=adbShell(command,null,log)
 @Synchronized fun adbShell(command:String,confirmationToken:String?,log:(String)->Unit){
  beginCapture()
  require(command.length in 1..1024 && command.matches(Regex("[A-Za-z0-9_./: =,-]+"))){"Invalid ADB command"}
  val active=!SecurityPolicy.adbAllowed(command)
  if(active){
   WriteGate.checkDevice(context,device)
   check(Confirmation.consume(confirmationToken ?: "",WriteGate.identity(device),"adb:shell:"+command)){"ADB confirmation required"}
  }
   val key=loadKey(context);var signed=false;var offered=false
  send("CNXN",0x01000000,4096,"host::\u0000".toByteArray())
  while(true){val p=packet();if(p.cmd==code("CNXN"))break;check(p.cmd==code("AUTH") && p.a==1 && p.data.size==20)
   if(!signed){val prefix=byteArrayOf(0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,0x03,0x02,0x1a,0x05,0x00,0x04,0x14);val cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding");cipher.init(Cipher.ENCRYPT_MODE,key.private);send("AUTH",2,0,cipher.doFinal(prefix+p.data));signed=true}
   else {check(!offered){"ADB authorization rejected"};send("AUTH",3,0,(publicLine(key)+"\u0000").toByteArray());offered=true}
  }
  if(active) WriteGate.checkDevice(context,device)
  send("OPEN",1,0,("shell:"+command+"\u0000").toByteArray());while(true){val p=packet();check(p.b==1);when(p.cmd){code("OKAY")->Unit;code("WRTE")->{captureResponse(p.data);log(p.data.toString(Charsets.UTF_8));send("OKAY",1,p.a)};code("CLSE")->{send("CLSE",1,p.a);completed=true;return};else->error("Unexpected ADB packet")}}
 }
 companion object {
  internal fun adbTxSensitivity(command:String):PersistentLoggingEngine.Sensitivity =
   if(command=="AUTH") PersistentLoggingEngine.Sensitivity.ADB_AUTH else if(command=="OPEN") PersistentLoggingEngine.Sensitivity.SECRET else PersistentLoggingEngine.Sensitivity.NORMAL
  internal fun adbRxSensitivity(command:Int):PersistentLoggingEngine.Sensitivity =
   if(command==0x48545541) PersistentLoggingEngine.Sensitivity.ADB_AUTH else if(command==0x45545257) PersistentLoggingEngine.Sensitivity.SECRET else PersistentLoggingEngine.Sensitivity.NORMAL
  private fun journalFor(context:Context,device:UsbDevice)=PersistentLoggingEngine(context.noBackupFilesDir,WriteGate.identity(device))
  internal fun tracked(journal:PersistentLoggingEngine,direction:PersistentLoggingEngine.Direction,buffer:ByteArray,offset:Int,requested:Int,sensitivity:PersistentLoggingEngine.Sensitivity,transfer:()->Int):Int {
   val n=try { transfer() } catch(e:Exception) {
    journal.error("$direction transfer exception; requested=$requested")
    throw e
   }
   if(n in 1..requested) journal.transfer(direction,buffer,n,offset,sensitivity)
   if(n<=0 || n>requested) journal.error("$direction transfer failed; requested=$requested returned=$n")
   else if(n<requested) journal.operation("$direction short transfer; requested=$requested actual=$n")
   return n
  }
  /** Compatibility entry point: existing callers retain their authorization and return contract. */
  fun performAuthorizedBulkTransfer(context:Context,device:UsbDevice,interfaceIndex:Int,endpointAddress:Int,isInbound:Boolean,byteCount:Int,hex:String,confirmationToken:String):ByteArray =
   rawBulkTransfer(context,device,interfaceIndex,endpointAddress,isInbound,byteCount,hex,confirmationToken,
    journalFor(context,device),{true},{})

  data class RawBulkResult(val snapshot:TransferSnapshot?,val failure:String?)
  /** Uses the already-owned USB session, never attaches or arms a target implicitly.
   * Unknown counts remain null if Android did not return a valid transfer length. */
  fun performMeasuredBulkTransfer(context:Context,device:UsbDevice,interfaceIndex:Int,endpointAddress:Int,
   isInbound:Boolean,byteCount:Int,hex:String,confirmationToken:String,
   coordinator:StudioBox25Coordinator,binding:StudioBox25Coordinator.LiveBinding,
   hardware:UsbHardwareManager):RawBulkResult {
   var snapshot:TransferSnapshot?=null
   fun current():Boolean = binding.transport==StudioBox25Coordinator.Transport.USB &&
    coordinator.currentBinding(binding) && hardware.usb.hasPermission(device) &&
    hardware.devices().any{WriteGate.identity(it)==WriteGate.identity(device)} &&
    hardware.identify(device)==binding.scope.identity
   return try {
    check(current()){ "USB session disconnected or mismatched" }
    rawBulkTransfer(context,device,interfaceIndex,endpointAddress,isInbound,byteCount,hex,confirmationToken,
     binding.scope.logger,::current){snapshot=it}
    coordinator.recordTransport(binding,true)
    RawBulkResult(snapshot,null)
   } catch(e:Exception) {
    coordinator.recordTransport(binding,false)
    RawBulkResult(snapshot?.copy(completed=false),e.javaClass.simpleName)
   }
  }

  private fun rawBulkTransfer(context:Context,device:UsbDevice,interfaceIndex:Int,endpointAddress:Int,isInbound:Boolean,byteCount:Int,hex:String,confirmationToken:String, journal:PersistentLoggingEngine, current:()->Boolean, measured:(TransferSnapshot)->Unit):ByteArray {
   require(byteCount in 1..16384)
   require(interfaceIndex in 0 until device.interfaceCount && endpointAddress in 0..255)
   require(hex.length<=65536)
   val clean=hex.filterNot{it.isWhitespace()}
   require(clean.length<=32768 && clean.length%2==0 && clean.all{it in "0123456789abcdefABCDEF"})
   val payload=if(isInbound){require(clean.isEmpty());byteArrayOf()}else{
    require(clean.length==byteCount*2)
    ByteArray(byteCount){clean.substring(it*2,it*2+2).toInt(16).toByte()}
   }
   val iface=device.getInterface(interfaceIndex)
   val endpoint=(0 until iface.endpointCount).map{iface.getEndpoint(it)}.singleOrNull{it.address==endpointAddress && it.type==UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction==(if(isInbound) UsbConstants.USB_DIR_IN else UsbConstants.USB_DIR_OUT)} ?: error("Invalid bulk endpoint")
   val usb=context.getSystemService(UsbManager::class.java)
   check(current()){ "USB session disconnected" }
   WriteGate.checkDevice(context,device)
   check(Confirmation.consume(confirmationToken,WriteGate.identity(device),PayloadAction.bulk(interfaceIndex,endpointAddress,isInbound,byteCount,payload))){"Bulk confirmation required"}
   val conn=usb.openDevice(device) ?: error("Cannot open USB device")
   try {
    check(conn.claimInterface(iface,false)){"Cannot claim USB interface"}
    try {
     WriteGate.checkDevice(context,device)
     val buffer=if(isInbound) ByteArray(byteCount) else payload
     val sensitivity=if(iface.interfaceClass==255 && iface.interfaceSubclass==66 && iface.interfaceProtocol==1) PersistentLoggingEngine.Sensitivity.ADB_AUTH else PersistentLoggingEngine.Sensitivity.NORMAL
     check(current()){ "USB session disconnected" }
     val sensitive=sensitivity!=PersistentLoggingEngine.Sensitivity.NORMAL
     val n=tracked(journal,if(isInbound) PersistentLoggingEngine.Direction.RX else PersistentLoggingEngine.Direction.TX,buffer,0,byteCount,sensitivity){conn.bulkTransfer(endpoint,buffer,byteCount,5000).also { actual ->
      if(actual in 0..byteCount) measured(TransferSnapshot(
       if(isInbound) 0L else actual.toLong(),if(isInbound) actual.toLong() else 0L,
       if(isInbound && !sensitive) buffer.copyOf(actual) else byteArrayOf(),false,false,sensitive))
     }}
     check(current()){ "USB session disconnected" }
     WriteGate.checkDevice(context,device)
     check(n in 0..byteCount){"Bulk transfer failed"}
     if(!isInbound) check(n==byteCount){"Partial bulk write: $n bytes"}
     measured(TransferSnapshot(if(isInbound) 0L else n.toLong(),if(isInbound) n.toLong() else 0L,
      if(isInbound && !sensitive) buffer.copyOf(n) else byteArrayOf(),false,true,sensitive))
     return buffer.copyOf(n)
    } finally {conn.releaseInterface(iface)}
   } finally {conn.close()}
  }

  private fun publicLine(key:KeyPair):String {
   val pub=key.public as RSAPublicKey; val n=pub.modulus; val base=BigInteger.ONE.shiftLeft(32)
   val buf=ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
   buf.putInt(64).putInt(n.mod(base).modInverse(base).negate().toInt())
   fun put(v:BigInteger){for(i in 0 until 64)buf.putInt(v.shiftRight(i*32).toInt())}
   put(n);put(BigInteger.ONE.shiftLeft(4096).mod(n));buf.putInt(pub.publicExponent.toInt())
   return Base64.encodeToString(buf.array(),Base64.NO_WRAP)+" tabletdiag@android"
  }
  private fun save(file:File, bytes:ByteArray){val atomic=AtomicFile(file);val stream=atomic.startWrite();try{stream.write(bytes);atomic.finishWrite(stream)}catch(e:Exception){atomic.failWrite(stream);throw e}}
  @Synchronized private fun loadKey(context:Context):KeyPair {
   val file=File(context.filesDir,"adbkey");val factory=KeyFactory.getInstance("RSA")
   val key=if(file.exists() || File(file.path+".bak").exists()){
    val privateKey=factory.generatePrivate(PKCS8EncodedKeySpec(AtomicFile(file).readFully())) as RSAPrivateCrtKey
    KeyPair(factory.generatePublic(RSAPublicKeySpec(privateKey.modulus,privateKey.publicExponent)),privateKey)
   }else{KeyPairGenerator.getInstance("RSA").apply{initialize(2048)}.generateKeyPair().also{save(file,it.private.encoded)}}
   save(File(context.filesDir,"adbkey.pub"),(publicLine(key)+"\n").toByteArray());return key
  }
 }
 @Synchronized override fun close(){try{connection.releaseInterface(iface)}finally{connection.close()}}
}
