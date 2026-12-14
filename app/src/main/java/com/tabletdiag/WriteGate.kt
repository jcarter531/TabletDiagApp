package com.tabletdiag
object WriteGate {
  @Volatile private var target:String?=null
  fun arm(id:String){Confirmation.clear();synchronized(this){require(id.isNotBlank());target=id}}
  fun disarm(){synchronized(this){target=null};Confirmation.clear()}
  @Synchronized fun allowed(id:String,connected:Boolean):Boolean {if(!connected || target!=id){target=null;return false};return true}
  fun identity(d:android.hardware.usb.UsbDevice)= "${d.deviceName}:${d.deviceId}:${d.vendorId}:${d.productId}"
  fun checkDevice(context:android.content.Context,d:android.hardware.usb.UsbDevice){
    val usb=context.getSystemService(android.hardware.usb.UsbManager::class.java)
    check(allowed(identity(d),usb.hasPermission(d) && usb.deviceList.values.any{identity(it)==identity(d)})){"Write mode not armed for connected target"}
  }
}
