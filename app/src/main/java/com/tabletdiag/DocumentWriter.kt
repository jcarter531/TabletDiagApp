package com.tabletdiag
class DocumentWriter(private val context:android.content.Context){
  fun action(uri:android.net.Uri,bytes:ByteArray)="document:"+uri+":"+PayloadAction.serial(bytes)
  fun replace(d:android.hardware.usb.UsbDevice,uri:android.net.Uri,bytes:ByteArray,token:String){
    require(uri.scheme=="content" && bytes.size<=1048576)
    WriteGate.checkDevice(context,d)
    check(Confirmation.consume(token,WriteGate.identity(d),action(uri,bytes)))
    WriteGate.checkDevice(context,d)
    context.contentResolver.openOutputStream(uri,"wt")?.use{out->WriteGate.checkDevice(context,d);out.write(bytes)} ?: error("Provider refused write")
  }
}
