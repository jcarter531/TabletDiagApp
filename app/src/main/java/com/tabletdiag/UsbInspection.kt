package com.tabletdiag
internal object UsbInspection {
 fun describe(metadata:String, status:()->Int):String {
   val count=try { status() } catch(e:Exception) { -1 }
   return metadata + if(count==2) "\nDevice GET_STATUS available" else "\nDescriptor-only inspection: device GET_STATUS unavailable; live connection not verified."
 }
}
