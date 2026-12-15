package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
import com.tabletdiag.SerialBleConnectionEngine.State as S
import com.tabletdiag.SerialBleConnectionEngine.Companion as C
class ConnectionRecoveryTest {
 private val auth=BluetoothAuthorization()
 private val e=SerialBleConnectionEngine(auth)
 private fun beginConnecting():Long { val t=e.detect("AA"); assertTrue(e.permission(t)); assertTrue(e.connecting(t)); return t }
 private fun usb():Long { val t=e.detectUsbSerial("usb"); assertTrue(e.permission(t)); assertTrue(e.connecting(t)); return t }
 private fun verify(t:Long)=e.verifyNordic(t,C.SERVICE,C.RX,C.TX,8,16,C.CCCD)
 private fun ready():Long { val t=beginConnecting(); assertTrue(verify(t)); assertTrue(e.notificationCompleted(t,C.CCCD,0,true)); auth.arm("AA"); assertTrue(e.authorizationGranted(t)); return t }
 private fun invalid(block:()->Unit) { try { block(); fail("Expected invalid framing") } catch (_:IllegalArgumentException) {} }
 @Test fun initialDisconnected(){ assertEquals(S.Disconnected,e.currentState()) }
 @Test fun detect(){ e.detect("AA"); assertEquals(S.DeviceDetected,e.currentState()) }
 @Test fun permission(){ val t=e.detect("AA"); assertTrue(e.permission(t)); assertEquals(S.PermissionGranted,e.currentState()) }
 @Test fun connecting(){ beginConnecting(); assertEquals(S.Connecting,e.currentState()) }
 @Test fun outOfOrder(){ val t=e.detect("AA"); assertFalse(e.connecting(t)) }
 @Test fun usbReady(){ val t=usb(); assertTrue(e.markUsbSerialTransportReady(t)); assertEquals(S.TransportReady,e.currentState()) }
 @Test fun usbAuthorize(){ val t=usb(); e.markUsbSerialTransportReady(t); assertTrue(e.authorizeUsbSerial(t,true)); assertEquals(S.UserAuthorized,e.currentState()) }
 @Test fun usbDenied(){ val t=usb(); e.markUsbSerialTransportReady(t); assertFalse(e.authorizeUsbSerial(t,false)) }
 @Test fun usbRevoke(){ val t=usb(); e.markUsbSerialTransportReady(t); e.authorizeUsbSerial(t,true); e.revokeUsbSerial(t); assertEquals(S.TransportReady,e.currentState()) }
 @Test fun usbNotBle(){ val t=usb(); assertFalse(verify(t)) }
 @Test fun bleNotUsb(){ assertFalse(e.markUsbSerialTransportReady(beginConnecting())) }
 @Test fun defaultFraming(){ val f=SerialBleConnectionEngine.Framing().validate(); assertEquals(115200,f.baud); assertEquals(8,f.bits); assertEquals(1,f.stops); assertEquals(SerialBleConnectionEngine.Parity.NONE,f.parity) }
 @Test fun invalidBaud(){ invalid { SerialBleConnectionEngine.Framing(0).validate() } }
 @Test fun invalidBits(){ invalid { SerialBleConnectionEngine.Framing(bits=9).validate() } }
 @Test fun invalidStops(){ invalid { SerialBleConnectionEngine.Framing(stops=3).validate() } }
 @Test fun scanDedup(){ val t=e.startScan(); e.scanResult(t,"aa",-80); e.scanResult(t,"AA",-40); assertEquals(1,e.scanSnapshot().size); assertEquals(-40,e.scanSnapshot().single().rssi) }
 @Test fun scanBound(){ val t=e.startScan(); repeat(128){assertTrue(e.scanResult(t,"device$it",-50))}; assertFalse(e.scanResult(t,"overflow",-50)); assertEquals(128,e.scanSnapshot().size) }
 @Test fun scanStopped(){ val t=e.startScan(); e.stopScan(t); assertFalse(e.scanResult(t,"AA",-50)) }
 @Test fun scanStale(){ val t=e.startScan(); e.startScan(); assertFalse(e.scanResult(t,"AA",-50)) }
 @Test fun nordicValid(){ assertTrue(verify(beginConnecting())) }
 @Test fun nordicWrongService(){ val t=beginConnecting(); assertFalse(e.verifyNordic(t,java.util.UUID.randomUUID(),C.RX,C.TX,8,16,C.CCCD)) }
 @Test fun nordicWrongProperties(){ val t=beginConnecting(); assertFalse(e.verifyNordic(t,C.SERVICE,C.RX,C.TX,4,16,C.CCCD)) }
 @Test fun nordicMissingDescriptor(){ val t=beginConnecting(); assertFalse(e.verifyNordic(t,C.SERVICE,C.RX,C.TX,8,16,null)) }
 @Test fun notificationBeforeVerification(){ assertFalse(e.notificationCompleted(beginConnecting(),C.CCCD,0,true)) }
 @Test fun notificationFailure(){ val t=beginConnecting(); verify(t); assertFalse(e.notificationCompleted(t,C.CCCD,1,true)); assertEquals(S.Disconnected,e.currentState()) }
 @Test fun staleConnection(){ val t=beginConnecting(); e.disconnect(); assertFalse(verify(t)) }
 @Test fun chunkSequence(){ val t=ready(); val sizes=mutableListOf<Int>(); var done=false; assertTrue(e.enqueue(t,ByteArray(45),{_,_,b->sizes.add(b.size);true},{done=it})); assertEquals(listOf(20),sizes); repeat(3){val id=e.activeWrite(t)!!; e.writeCompleted(t,id.chunkId,0)}; assertEquals(listOf(20,20,5),sizes); assertTrue(done) }
 @Test fun staleChunk(){ val t=ready(); var done=false; e.enqueue(t,ByteArray(21),{_,_,_->true},{done=it}); val id=e.activeWrite(t)!!; e.writeCompleted(t,id.chunkId,0); e.writeCompleted(t,id.chunkId,0); assertFalse(done); e.writeCompleted(t,e.activeWrite(t)!!.chunkId,0); assertTrue(done) }
 @Test fun disconnectInvalidates(){ val t=ready(); var result:Boolean?=null; e.enqueue(t,ByteArray(21),{_,_,_->true},{result=it}); e.disconnect(); assertEquals(false,result); assertNull(e.activeWrite(t)) }
 @Test fun externalRevoke(){ val t=ready(); var result:Boolean?=null; e.enqueue(t,ByteArray(21),{_,_,_->true},{result=it}); auth.disarm(); assertNull(e.activeWrite(t)); assertEquals(false,result) }
 @Test fun explicitInvalidation(){ val t=ready(); e.enqueue(t,ByteArray(21),{_,_,_->true},{}); assertTrue(e.invalidateOutstandingWrites(t)); assertNull(e.activeWrite(t)); assertFalse(e.invalidateOutstandingWrites(t)) }
}
