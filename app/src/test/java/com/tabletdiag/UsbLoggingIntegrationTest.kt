package com.tabletdiag

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class UsbLoggingIntegrationTest {
 @get:Rule val temp = TemporaryFolder()
 private val tx = PersistentLoggingEngine.Direction.TX
 private val rx = PersistentLoggingEngine.Direction.RX
 private val normal = PersistentLoggingEngine.Sensitivity.NORMAL
 private fun engine() = PersistentLoggingEngine(temp.root,"test-device")
 private fun log(j:PersistentLoggingEngine,name:String="Complete_Session.txt") = File(j.directory,name).readText()
 private fun raw(j:PersistentLoggingEngine) = File(j.directory,"Raw_TX_RX.bin").let { if(it.exists()) it.readBytes() else byteArrayOf() }
 private fun transfer(j:PersistentLoggingEngine,d:PersistentLoggingEngine.Direction,b:ByteArray,offset:Int,count:Int,s:PersistentLoggingEngine.Sensitivity=normal,result:Int=count) =
  UsbBulkTransport.tracked(j,d,b,offset,count,s){result}

 @Test fun adbAuthTxRedaction() {
  val j=engine(); val b="private-auth-signature".toByteArray()
  val s=UsbBulkTransport.adbTxSensitivity("AUTH")
  assertEquals(PersistentLoggingEngine.Sensitivity.ADB_AUTH,s)
  assertEquals(b.size,transfer(j,tx,b,0,b.size,s))
  assertTrue(log(j).contains("TX count=${b.size} [REDACTED]"))
  assertFalse(log(j).contains("private-auth-signature"))
  assertArrayEquals(byteArrayOf(),raw(j))
 }
 @Test fun adbAuthRxRedaction() {
  val j=engine(); val b=ByteArray(20){(it+65).toByte()}
  val cmd=ByteBuffer.wrap("AUTH".toByteArray(Charsets.US_ASCII)).order(ByteOrder.LITTLE_ENDIAN).int
  val s=UsbBulkTransport.adbRxSensitivity(cmd)
  assertEquals(PersistentLoggingEngine.Sensitivity.ADB_AUTH,s)
  assertEquals(20,transfer(j,rx,b,0,20,s))
  assertTrue(log(j).contains("RX count=20 [REDACTED]"))
  assertFalse(log(j).contains("41 42 43"))
  assertArrayEquals(byteArrayOf(),raw(j))
 }
 @Test fun exactTransferredByteCounts() {
  val j=engine()
  assertEquals(2,transfer(j,tx,byteArrayOf(0,65,66,0),1,2))
  assertEquals(2,transfer(j,rx,byteArrayOf(67,68,0),0,2))
  assertArrayEquals(byteArrayOf(65,66,67,68),raw(j))
  assertTrue(log(j).contains("TX count=2 raw_offset=0 hex=41 42 text=AB"))
  assertTrue(log(j).contains("RX count=2 raw_offset=2 hex=43 44 text=CD"))
 }
 @Test fun partialTransferLogging() {
  val j=engine()
  assertEquals(2,transfer(j,tx,byteArrayOf(65,66,67,68),0,4,result=2))
  assertArrayEquals(byteArrayOf(65,66),raw(j))
  assertTrue(log(j).contains("TX short transfer; requested=4 actual=2"))
  assertTrue(log(j).contains("TX count=2"))
 }
 @Test fun failedTransferLogging() {
  val j=engine(); val b=byteArrayOf(65,66)
  assertEquals(-1,transfer(j,rx,b,0,2,result=-1))
  assertEquals(0,transfer(j,rx,b,0,2,result=0))
  assertEquals(3,transfer(j,rx,b,0,2,result=3))
  val failure=IllegalStateException("test failure")
  try {
   UsbBulkTransport.tracked(j,rx,b,0,2,normal){throw failure}
   fail("Expected original exception")
  } catch(e:IllegalStateException) { assertSame(failure,e) }
  val errors=log(j,"Errors.txt")
  for(n in listOf(-1,0,3)) assertTrue(errors.contains("returned=$n"))
  assertTrue(errors.contains("RX transfer exception"))
  assertArrayEquals(byteArrayOf(),raw(j))
 }
 @Test fun separateDeviceSessions() {
  val sessions=UsbHardwareManager.LifecycleSessions(temp.root)
  sessions.attached("device-A"); sessions.attached("device-B")
  val a=sessions.journal("device-A"); val b=sessions.journal("device-B")
  assertNotEquals(a.directory.parentFile,b.directory.parentFile)
  assertSame(a,sessions.journal("device-A"))
  a.operation("only-A"); b.operation("only-B")
  assertFalse(log(a).contains("only-B")); assertFalse(log(b).contains("only-A"))
  sessions.close()
  assertTrue(log(a).contains("USB manager closed"))
  assertTrue(log(b).contains("USB manager closed"))
 }
 @Test fun detachmentReattachmentSessionIsolation() {
  val sessions=UsbHardwareManager.LifecycleSessions(temp.root)
  sessions.attached("device-A")
  val first=sessions.journal("device-A")
  first.operation("old-session")
  sessions.detached("device-A")
  assertTrue(log(first).contains("USB detached"))
  assertTrue(log(first).contains("USB session ended"))
  sessions.attached("device-A")
  val second=sessions.journal("device-A")
  assertEquals(first.directory.parentFile,second.directory.parentFile)
  assertNotEquals(first.directory,second.directory)
  assertTrue(log(second).contains("USB attached"))
  assertFalse(log(second).contains("old-session"))
  assertFalse(log(second).contains("USB detached"))
  sessions.close()
 }
}
