package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.util.UUID

/** JVM identity/classification tests and source integration contracts.
 * Android attachment, GATT and authorization behavior require instrumentation/hardware tests. */
class CrossTransportIntelligenceTest {
 private val engine=AutomaticHardwareDiscoveryEngine()
 private val session=UUID.randomUUID()
 private val bridge=DeviceIdentity.usb(0x10c4,0xea60,"CP210x",null,false,session)
 private fun unstable(nonce:UUID)=DeviceIdentity.usb(1,2,"Device",null,false,nonce)
 private fun stable(serial:String,nonce:UUID)=DeviceIdentity.usb(1,2,"Device",serial,true,nonce)
 private fun source(name:String):String {
  val relative="src/main/java/com/tabletdiag/"+name+".kt"
  val file=listOf(File(relative),File("app",relative)).firstOrNull { it.isFile }
   ?: error("Missing integration source: "+name)
  return file.readText()
 }
 @Test fun attachmentDiscovery() { assertTrue(source("UsbHardwareManager").contains("sessions.attached(WriteGate.identity(d),identify(d)); recordPassive(d)")) }
 @Test fun permissionRefresh() { assertTrue(source("UsbHardwareManager").contains("recordPassive(d)")) }
 @Test fun disconnectDisarms() { assertTrue(source("UsbHardwareManager").contains("if(i.action==UsbManager.ACTION_USB_DEVICE_DETACHED) WriteGate.disarm()")) }
 @Test fun bridgeRecognition() { assertTrue(source("UsbHardwareManager").contains("intelligence.isKnownBridge(d.vendorId,d.productId)")) }
 @Test fun passiveInspection() { assertTrue(source("UsbHardwareManager").contains("intelligence.inspectUsb(d,identify(d))")) }
 @Test fun downstreamExplicit() { assertTrue(source("UsbHardwareManager").contains("require(downstream.kind==DeviceIdentity.Kind.CONFIRMED_DOWNSTREAM)")) }
 @Test fun adapterSeparate() { assertTrue(source("UsbHardwareManager").contains("intelligence.inspectUsb(d,downstream,adapter,profiles)")) }
 @Test fun bulkIn() { assertTrue(source("UsbHardwareManager").contains("UsbConstants.USB_DIR_IN")) }
 @Test fun bulkOut() { assertTrue(source("UsbHardwareManager").contains("UsbConstants.USB_DIR_OUT")) }
 @Test fun attachmentNonce() { assertTrue(source("UsbHardwareManager").contains("attachmentNonces.remove(WriteGate.identity(d))")) }
 @Test fun verifiedFraming() { assertTrue(source("SerialConsoleManager").contains("profile.framing.confidence != IntelligenceConfidence.Verified")) }
 @Test fun noGuess() { assertTrue(source("SerialConsoleManager").contains("if (framing == null")) }
 @Test fun verifiedConnect() {
  val manager=source("SerialConsoleManager")
  assertTrue(manager.contains("connect(d,framing,portIndex)"))
  assertTrue(manager.contains("resolveSerialPortIndex(driver.ports.size,portIndex)"))
  assertTrue(manager.contains("driver.ports[selectedPort]"))
  assertFalse(manager.contains("driver.ports.first()"))
 }
 @Test fun blePassive() { assertTrue(source("SerialConsoleManager").contains("passiveDiscovery.inspectBle(identity,g.services)")) }
 @Test fun bleGeneration() { assertTrue(source("SerialConsoleManager").contains("g !== gatt || token != generation")) }
 @Test fun bleSubscription() { assertTrue(source("SerialConsoleManager").contains("engine.notificationCompleted(token, d.uuid, s, s == 0)")) }
 @Test fun usbGuard() { assertTrue(source("SerialConsoleManager").contains("guardedCore.exchangeUsb")); assertTrue(source("GuardedSerialTransportCore").contains("check(WriteGate.allowed(identity, connected()))")) }
 @Test fun usbConfirmation() { assertTrue(source("SerialConsoleManager").contains("framing, bytes, token, deadline")); assertTrue(source("GuardedSerialTransportCore").contains("Confirmation.consume(confirmation, identity, PayloadAction.serial(bytes))")) }
 @Test fun bleGuard() { assertTrue(source("SerialConsoleManager").contains("guardedCore.enqueueBle")); assertTrue(source("GuardedSerialTransportCore").contains("bluetooth.withAuthorized(address)")) }
 @Test fun bleConfirmation() { assertTrue(source("SerialConsoleManager").contains("guardedCore.enqueueBle(generation, address, bytes, token")); assertTrue(source("GuardedSerialTransportCore").contains("Confirmation.consume(confirmation, identity, PayloadAction.serial(bytes))")) }
 @Test fun clearProfile() { assertTrue(source("SerialConsoleManager").contains("passiveProfile = null")) }
 @Test fun callbackGeneration() { assertTrue(source("SerialConsoleManager").contains("generation == snapshot.first && ownerScope?.sessionId == snapshot.second")) }
 @Test fun reloadOnBinding() { assertTrue(source("StudioBox26Coordinator").contains("attachment?.binding !== binding")) }
 @Test fun reloadIdentity() { assertTrue(source("StudioBox26Coordinator").contains("database.load(binding.identity())")) }
 @Test fun firmwareReconcile() { assertTrue(source("StudioBox26Coordinator").contains("database.reconcile(a.binding.identity(),version,sha256)")) }
 @Test fun persistIdentity() { assertTrue(source("StudioBox26Coordinator").contains("require(snapshot.record.deviceFolder == a.binding.identity().folderName)")) }
 @Test fun cancelRevokes() { assertTrue(source("StudioBox26Coordinator").contains("a.binding.revoke()")) }
 @Test fun disconnectReset() { assertTrue(source("StudioBox26Coordinator").contains("fun onDisconnected()")) }
 @Test fun currentBinding() { assertTrue(source("StudioBox26Coordinator").contains("!a.cancelled.get() && currentBinding(a.binding)")); assertTrue(source("StudioBox26Coordinator").contains("session.isSessionActive() && sessionSource() === session")) }
 @Test fun cancelledRequest() { assertTrue(source("StudioBox26Coordinator").contains("val stop = { cancelled() || !valid(a) }")) }
 @Test fun cp210x() { assertTrue(engine.isKnownBridge(0x10c4,0xea60)) }
 @Test fun ftdi() { assertTrue(engine.isKnownBridge(0x0403,0x6001)) }
 @Test fun unknownChip() { assertFalse(engine.isKnownBridge(0xffff,0xffff)) }
 @Test fun bridgeIdentity() { assertEquals(DeviceIdentity.Kind.USB_BRIDGE,bridge.kind) }
 @Test fun bridgeNotDownstream() { assertNull(bridge.downstreamFingerprint) }
 @Test fun differentAttachments() { assertNotEquals(unstable(UUID.randomUUID()).folderName,unstable(UUID.randomUUID()).folderName) }
 @Test fun stableReconnect() { assertEquals(stable("one",UUID.randomUUID()).folderName,stable("one",UUID.randomUUID()).folderName) }
 @Test fun differentDevices() { assertNotEquals(stable("one",session).folderName,stable("two",session).folderName) }
 @Test fun unknownFraming() { assertEquals(IntelligenceConfidence.Unknown,engine.classifyUsb(bridge,emptyList()).framing.confidence) }
 @Test fun noDownstreamGuess() { assertNull(engine.classifyUsb(bridge,emptyList()).downstream) }
}
