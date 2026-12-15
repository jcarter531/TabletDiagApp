package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.IOException
import java.time.Instant
import java.util.UUID
import org.json.JSONObject

class DumpStorageAndVerificationTest {
    @get:Rule val temp=TemporaryFolder()
    private val session=UUID.randomUUID()
    private val identity=DeviceIdentity.usb(0x10c4,0xea60,"CP210x",null,false,session)
    private val bytes=byteArrayOf(0,65,255.toByte(),10)
    private fun manager()=DumpStorageManager(temp.root)
    private fun region(length:Long=4,source:MemorySource=MemorySource.IMPORTED_IMAGE)=MemoryRegionDescriptor("fixture",0,length,source)
    private fun capture(data:ByteArray=bytes,length:Long=4,kind:DumpKind=DumpKind.FIRMWARE,cancelled:()->Boolean={false})=
        manager().capture(identity,"fixture",session,kind,region(length),ByteArrayInputStream(data),cancelled=cancelled)
    private fun metadata(r:DumpStorageManager.Result)=JSONObject(r.metadata.readText())
    private fun rejected(block:()->Unit) { try { block();fail("Expected rejection") } catch(e:IllegalArgumentException) {} }
    @Test fun exactBinaryCapture() { assertArrayEquals(bytes,capture().binary.readBytes()) }
    @Test fun firmwareDirectory() { assertEquals("Firmware_Dumps",capture().binary.parentFile!!.name) }
    @Test fun memoryDirectory() { assertEquals("Memory_Dumps",capture(kind=DumpKind.MEMORY).binary.parentFile!!.name) }
    @Test fun atomicPublication() {
        val r=capture();assertTrue(r.binary.name.endsWith(".bin"))
        assertFalse(r.binary.parentFile!!.listFiles()!!.any { it.name.endsWith(".partial") || it.name.endsWith(".tmp") })
        assertEquals("VERIFIED",metadata(r).getString("verification"))
    }
    @Test fun metadataIdentity() { assertEquals(identity.folderName,metadata(capture()).getString("deviceFolder")) }
    @Test fun metadataSession() { assertEquals(session.toString(),metadata(capture()).getString("sessionId")) }
    @Test fun metadataCounts() { val m=metadata(capture());assertEquals(4L,m.getLong("requestedBytes"));assertEquals(4L,m.getLong("actualBytes")) }
    @Test fun metadataOffset() {
        val f=temp.newFile().apply { writeBytes(byteArrayOf(9,8,7,6)) }
        val r=MemoryExplorerEngine(manager()).captureImported(f,identity,session,DumpKind.MEMORY,MemoryRegionDescriptor("slice",1,2,MemorySource.IMPORTED_IMAGE))
        assertEquals(1L,metadata(r).getLong("offset"));assertArrayEquals(byteArrayOf(8,7),r.binary.readBytes())
    }
    @Test fun knownSha256() {
        val f=temp.newFile().apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",FirmwareAnalyzerEngine().checksum(f).digest)
    }
    @Test fun independentReadback() { val r=capture().record;assertTrue(r.captureChecksum!!.matches(r.readbackChecksum!!));assertEquals(DumpVerification.VERIFIED,r.verification) }
    @Test fun checksumSidecar() { val r=capture();assertEquals(r.record.captureChecksum!!.digest+"  "+r.binary.name+"\n",r.checksum!!.readText()) }
    @Test fun tamperedDump() { val r=capture();r.binary.writeBytes(byteArrayOf(1,2,3,4));assertEquals(DumpVerification.MISMATCH,MemoryExplorerEngine(manager()).verifyDump(r.binary,r.record)) }
    @Test fun truncatedVerifiedFile() { val r=capture();r.binary.writeBytes(byteArrayOf(1));assertEquals(DumpVerification.MISMATCH,MemoryExplorerEngine(manager()).verifyDump(r.binary,r.record)) }
    @Test fun partialCapture() { val r=capture(byteArrayOf(1,2));assertEquals(DumpStatus.INTERRUPTED,r.record.status);assertEquals(2L,r.record.capturedBytes);assertTrue(r.binary.name.endsWith(".partial")) }
    @Test fun partialUnverified() { val r=capture(byteArrayOf(1));assertEquals(DumpVerification.NOT_VERIFIED,r.record.verification);assertNull(r.checksum);assertEquals("NOT_VERIFIED",metadata(r).getString("verification")) }
    @Test fun emptyCapture() { val r=capture(byteArrayOf());assertEquals(0L,r.record.capturedBytes);assertEquals(DumpStatus.INTERRUPTED,r.record.status) }
    @Test fun cancelledCapture() { val r=capture(cancelled={true});assertEquals(DumpStatus.CANCELLED,r.record.status);assertEquals(DumpVerification.NOT_VERIFIED,r.record.verification) }
    @Test fun failingStream() {
        val r=manager().capture(identity,"fixture",session,DumpKind.MEMORY,region(),object:InputStream(){override fun read():Int=throw IOException("fixture")})
        assertEquals(DumpStatus.FAILED,r.record.status);assertNull(r.checksum)
    }
    @Test fun defaultLimit() { rejected { capture(length=512L*1024*1024+1) } }
    @Test fun configuredLimit() { rejected { DumpStorageManager(temp.root,3).capture(identity,"fixture",session,DumpKind.MEMORY,region(),ByteArrayInputStream(bytes)) } }
    @Test fun invalidLimit() { rejected { DumpStorageManager(temp.root,0) } }
    @Test fun adapterIsBridge() { assertEquals(DeviceIdentity.Kind.USB_BRIDGE,identity.kind) }
    private fun binding()=CommandTargetBinding(identity.folderName,"fixture",session,DiscoveryTransport.USB_SERIAL)
    @Test fun serialFlashUnavailable() { assertEquals(MemoryAccessState.UNSUPPORTED,MemoryExplorerEngine(manager()).hardwareState(binding(),true,true).access) }
    @Test fun hardwareCaptureRequiresBinding() { rejected { manager().capture(identity,"fixture",session,DumpKind.MEMORY,region(source=MemorySource.UART),ByteArrayInputStream(bytes)) } }
    @Test fun hardwareCaptureRequiresValidity() { rejected { manager().capture(identity,"fixture",session,DumpKind.MEMORY,region(source=MemorySource.UART),ByteArrayInputStream(bytes),binding()) } }
    @Test fun disconnectedState() { assertEquals(MemoryAccessState.DISCONNECTED,MemoryExplorerEngine(manager()).hardwareState(binding(),false,true).access) }
    @Test fun permissionRequired() { assertEquals(MemoryAccessState.PERMISSION_REQUIRED,MemoryExplorerEngine(manager()).hardwareState(binding(),true,false).access) }
    @Test fun readOnlyMode() { assertEquals(listOf(MemoryExplorerMode.READ_ONLY),MemoryExplorerMode.values().toList());assertEquals(MemoryExplorerMode.READ_ONLY,MemoryExplorerEngine(manager()).hardwareState(binding(),true,true).mode) }
    @Test fun sourceUnmodified() {
        val f=temp.newFile().apply { writeBytes(bytes) };val e=MemoryExplorerEngine(manager())
        e.inspect(f);e.page(f,0);e.captureImported(f,identity,session,DumpKind.FIRMWARE,region())
        assertArrayEquals(bytes,f.readBytes())
    }
    @Test fun nativePolicyNotExpanded() { assertFalse(SecurityPolicy.nativeAllowed("adb",listOf("shell","dd","if=/dev/block/mmcblk0")));assertFalse(SecurityPolicy.nativeAllowed("fastboot",listOf("fetch","boot","boot.img"))) }
}
