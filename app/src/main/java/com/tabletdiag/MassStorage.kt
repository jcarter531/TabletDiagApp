package com.tabletdiag
import android.hardware.usb.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
object ScsiFrames {
  fun rw(lba:Long,count:Int,write:Boolean):ByteArray {
    require(lba in 0..0xffffffffL && count in 1..128 && lba+count<=0x100000000L)
    return ByteBuffer.allocate(10).put(if(write) 0x2a.toByte() else 0x28.toByte()).put(0).putInt(lba.toInt()).put(0).putShort(count.toShort()).put(0).array()
  }
  fun cbw(tag:Int,length:Int,input:Boolean,cdb:ByteArray):ByteArray {
    require(length in 0..1048576 && cdb.size in 1..16)
    return ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).putInt(0x43425355).putInt(tag).putInt(length).put(if(input) 0x80.toByte() else 0.toByte()).put(0).put(cdb.size.toByte()).put(cdb).array()
  }
  fun csw(bytes:ByteArray,tag:Int){
    require(bytes.size==13);val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    check(b.int==0x53425355 && b.int==tag && b.int==0 && b.get().toInt()==0){"SCSI command failed"}
  }
}
class MassStorage(private val context:android.content.Context,hw:UsbHardwareManager,private val d:UsbDevice):AutoCloseable {
  private val iface=(0 until d.interfaceCount).map{d.getInterface(it)}.single{it.interfaceClass==8 && it.interfaceSubclass==6 && it.interfaceProtocol==80}
  private val endpoints=(0 until iface.endpointCount).map{iface.getEndpoint(it)}.filter{it.type==UsbConstants.USB_ENDPOINT_XFER_BULK}
  private val input=endpoints.single{it.direction==UsbConstants.USB_DIR_IN}
  private val output=endpoints.single{it.direction==UsbConstants.USB_DIR_OUT}
  private val c=hw.open(d)
  private var tag=0
  init{if(!c.claimInterface(iface,false)){c.close();error("Storage interface busy; unmount safely first")}}
  private fun transfer(ep:UsbEndpoint,b:ByteArray,armed:Boolean){
    var offset=0
    while(offset<b.size){if(armed)WriteGate.checkDevice(context,d);val n=c.bulkTransfer(ep,b,offset,minOf(16384,b.size-offset),5000);check(n>0){"USB storage transfer failed"};offset+=n}
  }
  private fun command(cdb:ByteArray,data:ByteArray,read:Boolean,armed:Boolean){
    val id=++tag;transfer(output,ScsiFrames.cbw(id,data.size,read,cdb),armed)
    transfer(if(read)input else output,data,armed)
    val status=ByteArray(13);transfer(input,status,armed);ScsiFrames.csw(status,id)
  }
  fun capacity():Pair<Long,Int>{
    val b=ByteArray(8);command(byteArrayOf(0x25,0,0,0,0,0,0,0,0,0),b,true,false)
    val v=ByteBuffer.wrap(b);val last=v.int.toLong() and 0xffffffffL;val size=v.int
    require(last!=0xffffffffL && size in 512..8192);return (last+1) to size
  }
  fun read(lba:Long,count:Int):ByteArray{
    val (blocks,size)=capacity();require(count in 1..128 && lba>=0 && lba<=blocks-count)
    return ByteArray(count*size).also{command(ScsiFrames.rw(lba,count,false),it,true,false)}
  }
  fun action(lba:Long,data:ByteArray)="scsi:"+lba+":"+PayloadAction.serial(data)
  fun write(lba:Long,data:ByteArray,token:String){
    WriteGate.checkDevice(context,d);val (blocks,size)=capacity()
    require(data.isNotEmpty() && data.size%size==0);val count=data.size/size
    require(count in 1..128 && lba>=0 && lba<=blocks-count)
    check(Confirmation.consume(token,WriteGate.identity(d),action(lba,data)))
    command(ScsiFrames.rw(lba,count,true),data,false,true)
  }
  override fun close(){c.releaseInterface(iface);c.close()}
}
