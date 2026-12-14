package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class BluetoothAuthorizationTest {
 @Test fun targetBinding() {
 val gate=BluetoothAuthorization(); val a="AA:BB:CC:DD:EE:01"; val b="AA:BB:CC:DD:EE:02"
 gate.connected(a); assertFalse(gate.allowed(a)); gate.arm(a); assertTrue(gate.allowed(a)); assertFalse(gate.allowed(b)); assertFalse(gate.allowed("usb:1")); assertEquals("ble:"+a,BluetoothAuthorization.identity(a))
 }
 @Test fun disconnectRevokesAndReconnectRequiresRearm() {
 val gate=BluetoothAuthorization(); val a="AA:BB:CC:DD:EE:01"
 gate.connected(a); gate.arm(a); gate.disconnect(a); assertFalse(gate.allowed(a)); gate.connected(a); assertFalse(gate.allowed(a)); gate.arm(a); assertTrue(gate.allowed(a)); gate.reset(); assertFalse(gate.allowed(a))
 }
}
