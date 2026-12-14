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
 private val iface=(0 until device.interfaceCount).map{device.getInterface(it)}.firstOrNull{it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==protocol} ?: error("Protocol interface unavailable")
 private val endpoints=(0 until iface.endpointCount).map{iface.getEndpoint(it)}.filter{it.type==UsbConstants.USB_ENDPOINT_XFER_BULK}
 private val input=endpoints.first{it.direction==UsbConstants.USB_DIR_IN}
 private val output=endpoints.first{it.direction==UsbConstants.USB_DIR_OUT}
 init { check(connection.claimInterface(iface,true)){"Cannot claim USB interface"} }
 private fun write(b:ByteArray){var offset=0; while(offset<b.size){val n=connection.bulkTransfer(output,b,offset,minOf(16384,b.size-offset),5000);check(n>0){"USB write failed"};offset+=n}}
 private fun read(max:Int):ByteArray {val b=ByteArray(max);val n=connection.bulkTransfer(input,b,b.size,15000);check(n>0){"USB read failed or timed out"};return b.copyOf(n)}
 private fun exact(n:Int):ByteArray {val b=ByteArray(n);var pos=0;while(pos<n){val part=read(minOf(16384,n-pos));part.copyInto(b,pos);pos+=part.size};return b}
 fun fastboot(command:String, image:java.io.InputStream?=null, size:Long=0, log:(String)->Unit){
  FastbootFrame.command(command); if(!SecurityPolicy.fastbootAllowed(command)) WriteGate.checkDevice(context,device)
  fun response(allowData:Boolean=false):String {repeat(1024){val (tag,body)=FastbootFrame.parse(read(64));when(tag){"INFO"->log(body);"OKAY"->{log(body);return body};"FAIL"->error(body);"DATA"->{check(allowData);return body};else->error("Invalid fastboot response")}};error("Too many responses")}
  if(command.startsWith("flash:") || command=="boot"){require(image!=null && size in 1..0xffffffffL);write("download:%08x".format(size).toByteArray());check(response(true).toLong(16)==size);var left=size;val buf=ByteArray(16384);while(left>0){val n=image.read(buf,0,minOf(left,buf.size.toLong()).toInt());check(n>0);WriteGate.checkDevice(context,device);write(buf.copyOf(n));left-=n};response()}
  if(!SecurityPolicy.fastbootAllowed(command)) WriteGate.checkDevice(context,device);write(command.toByteArray());response()
 }
 private fun code(s:String)=ByteBuffer.wrap(s.toByteArray(Charsets.US_ASCII)).order(ByteOrder.LITTLE_ENDIAN).int
 private fun send(c:String,a:Int,b:Int,data:ByteArray=byteArrayOf()){val cmd=code(c);val h=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);h.putInt(cmd).putInt(a).putInt(b).putInt(data.size).putInt(data.sumOf{it.toInt() and 255}).putInt(cmd.inv());write(h.array());write(data)}
 private data class Packet(val cmd:Int,val a:Int,val b:Int,val data:ByteArray)
 private fun packet():Packet {val h=ByteBuffer.wrap(exact(24)).order(ByteOrder.LITTLE_ENDIAN);val c=h.int;val a=h.int;val b=h.int;val n=h.int;val sum=h.int;check(h.int==c.inv() && n in 0..4096);val data=exact(n);check(sum==data.sumOf{it.toInt() and 255} || sum==0);return Packet(c,a,b,data)}
 fun adbShell(command:String,log:(String)->Unit){
  require(SecurityPolicy.adbAllowed(command)){"ADB command blocked"}; val key=loadKey(context);var signed=false;var offered=false
  send("CNXN",0x01000000,4096,"host::\u0000".toByteArray())
  while(true){val p=packet();if(p.cmd==code("CNXN"))break;check(p.cmd==code("AUTH") && p.a==1 && p.data.size==20)
   if(!signed){val prefix=byteArrayOf(0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,0x03,0x02,0x1a,0x05,0x00,0x04,0x14);val cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding");cipher.init(Cipher.ENCRYPT_MODE,key.private);send("AUTH",2,0,cipher.doFinal(prefix+p.data));signed=true}
   else {check(!offered){"ADB authorization rejected"};send("AUTH",3,0,(publicLine(key)+"\u0000").toByteArray());offered=true}
  }
  send("OPEN",1,0,("shell:"+command+"\u0000").toByteArray());while(true){val p=packet();check(p.b==1);when(p.cmd){code("OKAY")->Unit;code("WRTE")->{log(p.data.toString(Charsets.UTF_8));send("OKAY",1,p.a)};code("CLSE")->{send("CLSE",1,p.a);return};else->error("Unexpected ADB packet")}}
 }
 companion object {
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
 override fun close(){connection.releaseInterface(iface);connection.close()}
}
