package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import org.json.JSONObject

/** JVM tests of transfer callbacks, history fixtures and Android-only source contracts.
 * Actual USB device execution requires instrumentation/hardware testing. */
class BulkAndCrossTransportTest {
    @get:Rule val temp=TemporaryFolder()
    private val original="2026-12-15T00:00:00Z mono_ns=1 RX count=15 text=PRIVATE_FIXTURE"
    private fun journal()=PersistentLoggingEngine(temp.root,"bulk-fixture")
    private fun source(name:String):String {
        val relative="src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(relative),File("app",relative)).first{it.isFile}.readText()
    }
    private fun fixture(root:File,folder:String,type:String?,id:UUID=UUID.randomUUID()):File {
        val dir=File(root,"hardware-logs/$folder/$id").apply{mkdirs()}
        if(type!=null) File(dir,"Session_Metadata.json").writeText(JSONObject()
            .put("deviceFolder",folder).put("sessionId",id.toString()).put("connectionType",type).toString())
        return File(dir,"Complete_Session.txt").apply{writeText(original)}
    }

    @Test fun txShort() { val j=journal(); assertEquals(3,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){3}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(3L,raw.length()) }

    @Test fun txFull() { val j=journal(); assertEquals(8,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){8}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(8L,raw.length()) }

    @Test fun txZero() { val j=journal(); assertEquals(0,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){0}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(0L,raw.length()) }

    @Test fun txFailure() { val j=journal(); assertEquals(-1,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){-1}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(0L,raw.length()) }

    @Test fun rxShort() { val j=journal(); assertEquals(3,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){3}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(3L,raw.length()) }

    @Test fun rxFull() { val j=journal(); assertEquals(8,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){8}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(8L,raw.length()) }

    @Test fun rxZero() { val j=journal(); assertEquals(0,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){0}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(0L,raw.length()) }

    @Test fun rxFailure() { val j=journal(); assertEquals(-1,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,ByteArray(8){65},0,8,PersistentLoggingEngine.Sensitivity.NORMAL){-1}); val raw=File(j.directory,"Raw_TX_RX.bin"); assertEquals(0L,raw.length()) }

    @Test fun authTxExcluded() { val j=journal(); val b="PRIVATE_AUTH_FIXTURE".toByteArray(); UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,b,0,b.size,UsbBulkTransport.adbTxSensitivity("AUTH")){b.size}; assertFalse(File(j.directory,"Raw_TX_RX.bin").exists()); assertFalse(File(j.directory,"Complete_Session.txt").readText().contains("PRIVATE_AUTH_FIXTURE")) }

    @Test fun authRxExcluded() { val j=journal(); val b=ByteArray(20){42}; UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,b,0,b.size,UsbBulkTransport.adbRxSensitivity(0x48545541)){b.size}; assertFalse(File(j.directory,"Raw_TX_RX.bin").exists()); assertTrue(File(j.directory,"Complete_Session.txt").readText().contains("count=20")) }

    @Test fun captureBoundContract() { val s=source("UsbBulkTransport"); assertTrue(s.contains("65536-capture.size()")); assertTrue(s.contains("if(count<bytes.size) truncated=true")); assertTrue(s.contains("capture.toByteArray()")) }

    @Test fun authCaptureContract() { val s=source("UsbBulkTransport"); assertTrue(s.contains("if(c==code(\"AUTH\")) authExcluded=true")); assertTrue(s.contains("code(\"WRTE\")->{captureResponse(p.data)")); assertFalse(s.contains("captureResponse(data)")) }

    @Test fun wireCountContract() { val s=source("UsbBulkTransport"); assertTrue(s.contains("txCount+=it.toLong()")); assertTrue(s.contains("rxCount+=it.toLong()")); assertTrue(s.contains("if(it in 1..requested)")); assertTrue(s.contains("if(it in 1..max)")) }

    @Test fun nativeSnapshotContract() { val s=source("CommandCenterEngine"); assertTrue(s.contains("snapshot=transport.transferSnapshot()")); assertTrue(s.contains("measured?.let { hex(bytes) }")); assertTrue(s.contains("measured?.transmittedByteCount,measured?.receivedByteCount")) }

    @Test fun hexActualBytes() { assertEquals("00 41 FF",CommandCenterEngine().hex(byteArrayOf(0,65,-1))) }

    @Test fun hexBound() { assertThrows(IllegalArgumentException::class.java){CommandCenterEngine().hex(ByteArray(65537))} }

    @Test fun asciiDisplayContract() { val s=source("CommandCenterEngine"); assertTrue(s.contains("for(b in bytes)")); assertTrue(s.contains("n in 32..126")); assertTrue(s.contains("val display=measured?.let")) }

    @Test fun usbSerialIndexed() { val f=fixture(temp.root,"USB_serial","USB_SERIAL"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("USB_serial",e.ref.deviceFolder); assertEquals("USB_SERIAL",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun bleIndexed() { val f=fixture(temp.root,"BLE_uart","BLE"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("BLE_uart",e.ref.deviceFolder); assertEquals("BLE",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun adbIndexed() { val f=fixture(temp.root,"Device_adb","ADB"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("Device_adb",e.ref.deviceFolder); assertEquals("ADB",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun fastbootIndexed() { val f=fixture(temp.root,"Device_fastboot","FASTBOOT"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("Device_fastboot",e.ref.deviceFolder); assertEquals("FASTBOOT",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun rootIndexed() { val f=fixture(temp.root,"Tablet_Host_Root","HOST_ROOT"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("Tablet_Host_Root",e.ref.deviceFolder); assertEquals("HOST_ROOT",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun nativeIndexed() { val f=fixture(temp.root,"Tablet_Host_Native","HOST_NATIVE"); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals("Tablet_Host_Native",e.ref.deviceFolder); assertEquals("HOST_NATIVE",e.connectionType); assertTrue(HistoryLogKind.COMPLETE_SESSION in e.logs); assertEquals(original,f.readText()) }

    @Test fun legacyIndexed() { val f=fixture(temp.root,"a".repeat(64),null); val e=SessionHistoryEngine(temp.root).sessions().single(); assertEquals(HistorySessionLayout.LEGACY,e.layout); assertEquals(HistoryDeviceKind.LEGACY,e.deviceKind); assertEquals(original,f.readText()) }

    @Test fun crossRootDiscovery() { val other=temp.newFolder(); val a=fixture(temp.root,"USB_serial","USB_SERIAL"); val b=fixture(other,"BLE_uart","BLE"); val h=SessionHistoryEngine(temp.root,listOf(other)); assertEquals(setOf("USB_serial","BLE_uart"),h.sessions().map{it.ref.deviceFolder}.toSet()); assertEquals(original,a.readText()); assertEquals(original,b.readText()) }

    @Test fun duplicateRootNotCountedTwice() { fixture(temp.root,"USB_serial","USB_SERIAL"); assertEquals(1,SessionHistoryEngine(temp.root,listOf(temp.root)).sessions().size) }

    @Test fun crossRootDuplicateRefRejected() { val other=temp.newFolder(); val id=UUID.randomUUID(); fixture(temp.root,"USB_serial","USB_SERIAL",id); fixture(other,"USB_serial","USB_SERIAL",id); assertTrue(SessionHistoryEngine(temp.root,listOf(other)).sessions().isEmpty()) }

    @Test fun crossRootRedaction() { val other=temp.newFolder(); val f=fixture(other,"BLE_uart","BLE"); val h=SessionHistoryEngine(temp.root,listOf(other)); val ref=h.sessions().single().ref; val output=h.sanitizedLogs(ref,setOf(HistoryLogKind.COMPLETE_SESSION)).values.single(); assertFalse(output.contains("PRIVATE_FIXTURE")); assertEquals(original,f.readText()) }

    @Test fun traversalRejected() { assertThrows(IllegalArgumentException::class.java){SessionHistoryEngine(temp.root).sessions("../outside")} }

    @Test fun symlinkFolderRejected() { val other=temp.newFolder(); val f=fixture(other,"BLE_uart","BLE"); val base=File(temp.root,"hardware-logs").apply{mkdirs()}; java.nio.file.Files.createSymbolicLink(File(base,"BLE_uart").toPath(),f.parentFile.parentFile.toPath()); assertTrue(SessionHistoryEngine(temp.root).sessions().isEmpty()) }
}
