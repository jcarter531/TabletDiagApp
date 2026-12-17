package com.tabletdiag

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException

class NativeAndRootLoggingIntegrationTest {
 @get:Rule val temp = TemporaryFolder()
 private fun journal(id:String="tablet-host-native") = PersistentLoggingEngine(temp.root,id)
 private fun log(j:PersistentLoggingEngine,name:String="Complete_Session.txt") = File(j.directory,name).readText()
 private fun raw(j:PersistentLoggingEngine) = File(j.directory,"Raw_TX_RX.bin").let { if(it.exists()) it.readBytes() else byteArrayOf() }

 @Test fun nativeExactBytesAndConsole() {
  val j=journal(); val bytes="one\r\ntwo é\nlast".toByteArray(Charsets.UTF_8)
  val lines=mutableListOf<String>()
  NativeBinaryRunner.capture(ByteArrayInputStream(bytes),j,NativeBinaryRunner.streamSensitivity(listOf("version"))){lines.add(it)}
  assertArrayEquals(bytes,raw(j))
  assertEquals(listOf("one","two é","last"),lines)
 }
 @Test fun nativeExitSuccess() {
  val j=journal()
  assertEquals(0,NativeBinaryRunner.recordExit(j,0))
  assertTrue(log(j).contains("Native process exit=0"))
  assertFalse(File(j.directory,"Errors.txt").exists())
 }
 @Test fun nativeExitFailure() {
  val j=journal()
  assertEquals(17,NativeBinaryRunner.recordExit(j,17))
  assertTrue(log(j).contains("Native process exit=17"))
  assertTrue(log(j,"Errors.txt").contains("nonzero exit=17"))
 }
 @Test fun nativeStreamClassification() {
  assertEquals(PersistentLoggingEngine.Sensitivity.NORMAL,NativeBinaryRunner.streamSensitivity(listOf("version")))
  for(args in listOf(listOf("-s","serial","shell","getprop"),listOf("-s","serial","getvar","product"),emptyList<String>()))
   assertEquals(PersistentLoggingEngine.Sensitivity.SECRET,NativeBinaryRunner.streamSensitivity(args))
 }
 @Test fun nativeSplitCredentialRedaction() {
  val j=journal(); val bytes="password=secret-value\n".toByteArray()
  val source=object:ByteArrayInputStream(bytes) {
   override fun read(b:ByteArray,off:Int,len:Int):Int = super.read(b,off,minOf(len,3))
  }
  val lines=mutableListOf<String>()
  NativeBinaryRunner.capture(source,j,NativeBinaryRunner.streamSensitivity(listOf("-s","serial","shell","getprop"))){lines.add(it)}
  assertEquals(listOf("password=secret-value"),lines)
  assertArrayEquals(byteArrayOf(),raw(j))
  assertTrue(log(j).contains("[REDACTED]"))
  assertFalse(log(j).contains("secret-value"))
 }
 @Test fun nativeCapturePropagatesReadFailure() {
  val j=journal(); val failure=IOException("read failed")
  val source=object:InputStream(){override fun read():Int=throw failure}
  try {
   NativeBinaryRunner.capture(source,j,PersistentLoggingEngine.Sensitivity.NORMAL){}
   fail("Expected read failure")
  } catch(e:IOException){assertSame(failure,e)}
  assertArrayEquals(byteArrayOf(),raw(j))
 }
 @Test fun rootAvailability() {
  val j=journal("tablet-host-root")
  assertTrue(RootHardwareManager.recordAvailability(j,true))
  assertFalse(RootHardwareManager.recordAvailability(j,false))
  assertTrue(log(j).contains("Root available=true"))
  assertTrue(log(j).contains("Root available=false"))
 }
 @Test fun rootAllDiagnosticsAndStreamSeparation() {
  val j=journal("tablet-host-root")
  for(d in RootHardwareManager.Diagnostic.values()){
   assertEquals("stdout-secret\nstderr-secret\nExit: 0",RootHardwareManager.recordDiagnostic(j,d,listOf("stdout-secret"),listOf("stderr-secret"),0))
   assertTrue(log(j).contains("Root diagnostic ${d.name} exit=0 decoded libsu text"))
  }
  assertTrue(log(j,"Operations.txt").contains("Root stdout decoded text"))
  assertTrue(log(j,"Errors.txt").contains("Root stderr decoded text"))
  assertFalse(log(j).contains("stdout-secret"))
  assertFalse(log(j).contains("stderr-secret"))
  assertArrayEquals(byteArrayOf(),raw(j))
 }
 @Test fun rootFailureAndExitLogging() {
  val j=journal("tablet-host-root")
  RootHardwareManager.recordDiagnostic(j,RootHardwareManager.Diagnostic.STORAGE,emptyList(),emptyList(),5)
  RootHardwareManager.recordFailure(j,"detection",IllegalStateException("private-detail"))
  val errors=log(j,"Errors.txt")
  assertTrue(errors.contains("STORAGE nonzero exit=5"))
  assertTrue(errors.contains("Root detection failed: IllegalStateException"))
  assertFalse(errors.contains("private-detail"))
 }
 @Test fun hostAndDeviceSessionIsolation() {
  val root=journal("tablet-host-root"); val native=journal("tablet-host-native"); val device=journal("usb-device")
  RootHardwareManager.recordAvailability(root,true)
  NativeBinaryRunner.recordExit(native,0)
  NativeBinaryRunner.recordExit(device,9)
  assertEquals(3,setOf(root.directory.parentFile,native.directory.parentFile,device.directory.parentFile).size)
  assertFalse(log(root).contains("Native process"))
  assertFalse(log(native).contains("exit=9"))
  assertFalse(log(device).contains("Root available"))
  assertNotEquals(root.directory,journal("tablet-host-root").directory)
 }

 private class TestProcess(private val code:Int,blocked:Boolean=false):Process() {
  private val done=java.util.concurrent.CountDownLatch(if(blocked)1 else 0)
  @Volatile var killed=false
  override fun getOutputStream()=java.io.ByteArrayOutputStream()
  override fun getInputStream()=ByteArrayInputStream(byteArrayOf())
  override fun getErrorStream()=ByteArrayInputStream(byteArrayOf())
  override fun waitFor():Int { done.await();return code }
  override fun exitValue():Int { if(isAlive())throw IllegalThreadStateException();return code }
  override fun isAlive()=done.count>0
  override fun destroy(){killed=true;done.countDown()}
  override fun destroyForcibly():Process { destroy();return this }
 }
 @Test fun nativeBoundedProcessPreservesExitCode() {
  val p=TestProcess(17)
  assertEquals(17,NativeBinaryRunner.awaitNativeProcess(p,1000){})
  assertFalse(p.killed)
 }
 @Test fun nativeBoundedProcessKillsStalledOutput() {
  val p=TestProcess(0,true)
  val latch=java.util.concurrent.CountDownLatch(1)
  try { NativeBinaryRunner.awaitNativeProcess(p,100){latch.await()};fail("Expected timeout") }
  catch(e:IOException){assertTrue(e.message.orEmpty().contains("timed out"))}
  assertTrue(p.killed)
 }
 @Test fun nativeBoundedProcessKillsStalledExit() {
  val p=TestProcess(0,true)
  try { NativeBinaryRunner.awaitNativeProcess(p,100){};fail("Expected timeout") }
  catch(e:IOException){assertTrue(e.message.orEmpty().contains("timed out"))}
  assertTrue(p.killed)
 }
 @Test fun nativeBoundedProcessPropagatesCaptureErrorAndKillsProcess() {
  val p=TestProcess(0,true)
  val failure=IOException("fixture capture failure")
  try { NativeBinaryRunner.awaitNativeProcess(p,1000){throw failure};fail("Expected capture error") }
  catch(e:IOException){assertSame(failure,e)}
  assertTrue(p.killed)
 }

 @Test fun serialSinglePortDefaultsToOnlyPort(){ assertEquals(0,resolveSerialPortIndex(1,null)) }
 @Test fun serialMultiPortRequiresExplicitSelection(){ assertTrue(runCatching{resolveSerialPortIndex(2,null)}.isFailure) }
 @Test fun serialExplicitPortUsesChosenIndex(){ assertEquals(1,resolveSerialPortIndex(2,1)) }
 @Test fun serialMissingOrOutOfRangePortRejected(){
  assertTrue(runCatching{resolveSerialPortIndex(0,null)}.isFailure)
  assertTrue(runCatching{resolveSerialPortIndex(2,-1)}.isFailure)
  assertTrue(runCatching{resolveSerialPortIndex(2,2)}.isFailure)
 }

 @Test fun transportConnectionRejectsDuplicateLaunch(){
  for(state in SerialBleConnectionEngine.State.values()) assertFalse(canStartTransportConnection(true,state))
 }
 @Test fun transportConnectionRejectsPendingHandshake(){
  for(state in listOf(SerialBleConnectionEngine.State.DeviceDetected,SerialBleConnectionEngine.State.PermissionGranted,SerialBleConnectionEngine.State.Connecting))
   assertFalse(canStartTransportConnection(false,state))
 }
 @Test fun transportConnectionAllowsExplicitReconnectAfterHandshake(){
  for(state in listOf(SerialBleConnectionEngine.State.Disconnected,SerialBleConnectionEngine.State.TransportReady,SerialBleConnectionEngine.State.UserAuthorized))
   assertTrue(canStartTransportConnection(false,state))
 }
}
