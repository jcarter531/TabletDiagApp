package com.tabletdiag
object PayloadAction {
  fun serial(bytes:ByteArray)="serial:"+java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
  fun bulk(interfaceIndex:Int, endpointAddress:Int, isInbound:Boolean, byteCount:Int, payload:ByteArray):String {
    val hash=java.security.MessageDigest.getInstance("SHA-256").digest(payload).joinToString(""){"%02x".format(it)}
    return "bulk:$interfaceIndex:$endpointAddress:$isInbound:$byteCount:$hash"
  }
}
