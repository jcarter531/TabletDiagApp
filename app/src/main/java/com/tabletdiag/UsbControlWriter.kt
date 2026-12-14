package com.tabletdiag
class UsbControlWriter(private val context:android.content.Context){
  fun action(type:Int,request:Int,value:Int,index:Int,payload:ByteArray)="control:$type:$request:$value:$index:"+java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString(""){"%02x".format(it)}
  fun write(hw:UsbHardwareManager,d:android.hardware.usb.UsbDevice,type:Int,request:Int,value:Int,index:Int,payload:ByteArray,token:String):Int{
    require(FastbootFrame.control(type,request,value,index,payload.size))
    WriteGate.checkDevice(context,d)
    val action=action(type,request,value,index,payload)
    check(Confirmation.consume(token,WriteGate.identity(d),action))
    val c=hw.open(d);try{WriteGate.checkDevice(context,d);return c.controlTransfer(type,request,value,index,payload,payload.size,5000).also{check(it==payload.size)}}finally{c.close()}
  }
}
