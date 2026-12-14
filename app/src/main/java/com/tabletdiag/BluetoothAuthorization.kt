package com.tabletdiag
import java.util.Locale
class BluetoothAuthorization {
 private var connectedAddress:String?=null
 private var armedAddress:String?=null
 companion object {
  fun identity(address:String):String = "ble:"+address.uppercase(Locale.ROOT)
 }
 @Synchronized fun connected(address:String) { connectedAddress=identity(address); armedAddress=null }
 @Synchronized fun arm(address:String) { val id=identity(address); check(connectedAddress==id){"Bluetooth target not connected"}; armedAddress=id }
 @Synchronized fun allowed(address:String):Boolean = identity(address)==connectedAddress && identity(address)==armedAddress
 @Synchronized fun disarm() { armedAddress=null }
 @Synchronized fun disconnect(address:String) { if(connectedAddress==identity(address)) reset() }
 @Synchronized fun reset() { connectedAddress=null; armedAddress=null }
 @Synchronized fun <T> withAuthorized(address:String,block:()->T):T { check(allowed(address)){"Bluetooth target not armed"}; return block() }
}
