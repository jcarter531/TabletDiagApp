package com.tabletdiag
object PayloadAction {
  fun serial(bytes:ByteArray)="serial:"+java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
}
