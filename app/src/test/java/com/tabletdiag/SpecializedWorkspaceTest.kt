package com.tabletdiag

import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking

class SpecializedWorkspaceTest {
    private val e = SpecializedWorkspaceEngine()
    private val target = "device-a"
    private val read = OperationRiskTier.READ_ONLY
    private val write = OperationRiskTier.NON_VOLATILE_WRITE
    private val raw = OperationRiskTier.DESTRUCTIVE_RECOVERY
    @Before fun resetGate() { WriteGate.disarm() }
    @After fun clearGate() { WriteGate.disarm() }
    private fun invalid(block: () -> Unit) {
        try { block(); fail("Expected invalid argument") } catch (_: IllegalArgumentException) {}
    }
    private fun elf() = ByteArray(64).apply { byteArrayOf(127,69,76,70).copyInto(this) }
    private suspend fun image(bytes: ByteArray = elf(), expected: String = e.sha256(bytes),
        compatible: Boolean = true) = e.inspectFirmware("image", bytes, expected, target, "layout evidence") { _, _ -> compatible }
    private fun bulk(endpoint: Int = 129, risk: OperationRiskTier = raw, confirm: Boolean = true) =
        UsbTransferSpec(target, UsbTransferKind.BULK, UsbTransferDirection.IN, endpoint, 16, 100,
            riskTier = risk, requiresExplicitConfirmation = confirm)

    @Test fun domains() {
        assertEquals(setOf("FILE_EXPLORER","FIRMWARE_MANAGER","MEMORY_AND_PARTITIONS","USB_BULK_AND_CONTROL",
            "OTG_STORAGE","SERIAL_HEX_TERMINAL","ADB_FASTBOOT_DIAGNOSTICS","ROOT_AND_ETHERNET_DIAGNOSTICS"),
            WorkspaceDomain.values().map { it.name }.toSet())
    }
    @Test fun traversalRejected() = runBlocking {
        invalid { FileEntryRecord("/a/../b",0,false) }
        invalid { FileEntryRecord("/a/./b",0,false) }
        try { e.filePreview(target, SpecializedWorkspaceEngine.FileAction.DOWNLOAD,"/a/../b",connected=true); fail() }
        catch (_: IllegalArgumentException) {}
    }
    @Test fun nullPathRejected() {
        invalid { FileEntryRecord("/a\u0000b",0,false) }
        invalid { FileEntryRecord("/a\\b",0,false) }
    }
    @Test fun metadataAndDownloadReadOnly() = runBlocking {
        for (a in listOf(SpecializedWorkspaceEngine.FileAction.METADATA, SpecializedWorkspaceEngine.FileAction.DOWNLOAD)) {
            val p=e.filePreview(target,a,"/file",connected=true)
            assertEquals(WorkspaceDomain.FILE_EXPLORER,p.domain)
            assertEquals(read,p.risk); assertTrue(p.eligible); assertFalse(p.requiresConfirmation)
            assertFalse(e.filePreview(target,a,"/file",connected=false).eligible)
        }
    }
    @Test fun mutationsRequireGateAndConfirmation() = runBlocking {
        for (a in listOf(SpecializedWorkspaceEngine.FileAction.UPLOAD, SpecializedWorkspaceEngine.FileAction.RENAME, SpecializedWorkspaceEngine.FileAction.DELETE)) {
            WriteGate.disarm()
            val p=e.filePreview(target,a,"/file","/dest",true)
            assertFalse(p.eligible); assertTrue(p.requiresConfirmation); assertEquals(write,p.risk)
            WriteGate.arm(target)
            assertTrue(e.filePreview(target,a,"/file","/dest",true).eligible)
        }
    }
    @Test fun transferPlanCannotDowngrade() = runBlocking {
        val f=FileEntryRecord("/file",1,false)
        invalid { FileTransferPlan(target,f,"/dest",FileTransferDirection.HOST_TO_DEVICE,riskTier=read,requiresExplicitConfirmation=false) }
        invalid { FileTransferPlan(target,f,"/dest",FileTransferDirection.HOST_TO_DEVICE,riskTier=write,requiresExplicitConfirmation=false) }
        val p=FileTransferPlan(target,f,"/dest",FileTransferDirection.DEVICE_TO_HOST,riskTier=read,requiresExplicitConfirmation=false)
        assertTrue(e.transferPreview(p,true).eligible)
    }
    @Test fun checksumMismatchBlocksFlash() = runBlocking {
        val i=image(expected="0".repeat(64))
        assertFalse(i.checksumVerified); assertFalse(i.flashEligible)
        WriteGate.arm(target)
        assertFalse(e.flashPreview(i,target,true,true).eligible)
    }
    @Test fun incompatibleHardwareBlocksFlash() = runBlocking {
        val i=image(compatible=false)
        assertTrue(i.checksumVerified); assertFalse(i.compatibilityVerified)
        WriteGate.arm(target)
        assertFalse(e.flashPreview(i,target,true,true).eligible)
    }
    @Test fun firmwareDiffCountsChangedBytes() = runBlocking {
        val a=elf(); val b=a.copyOf().apply { this[10]=1; this[20]=2 }
        val d=e.compareFirmwareImages(image(a),a,image(b),b)
        assertEquals(2L,d.changedBytes); assertEquals(64L,d.comparedBytes); assertTrue(d.flashEligible)
    }
    @Test fun firmwareDiffRejectsAlteredBytes() = runBlocking {
        val a=elf(); val i=image(a); val b=a.copyOf().apply { this[10]=1 }
        try { e.compareFirmwareImages(i,b,i,a); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun flashRequiresBackupAndGate() = runBlocking {
        val i=image()
        val p=e.flashPreview(i,target,true,true)
        assertFalse(p.eligible); assertTrue(p.requiresConfirmation); assertTrue(p.notice.contains("backup"))
        WriteGate.arm(target)
        assertFalse(e.flashPreview(i,target,true,false).eligible)
        assertTrue(e.flashPreview(i,target,true,true).eligible)
        assertFalse(e.flashPreview(i,"other",true,true).eligible)
    }
    @Test fun uncertainFlashRemainsBlocked() = runBlocking {
        val i=image(); WriteGate.arm(target)
        assertTrue(e.flashPreview(i,target,true,true).eligible)
        e.markUncertainFlashPending(target)
        repeat(3) { assertFalse(e.flashPreview(i,target,true,true).eligible) }
        assertTrue(e.isUncertainFlashPending(target)); assertFalse(e.isUncertainFlashPending("other"))
    }
    @Test fun invalidMemoryBounds() {
        invalid { MemoryRangeRequest(target,-1,1,100) }
        invalid { MemoryRangeRequest(target,0,0,100) }
        invalid { MemoryRangeRequest(target,99,2,100) }
        invalid { MemoryRangeRequest(target,Long.MAX_VALUE,1,Long.MAX_VALUE) }
    }
    @Test fun partitionOverlapRejected() {
        val a=PartitionEntryRecord("a",0,10,100)
        invalid { e.validatePartitions(listOf(a,PartitionEntryRecord("b",9,10,100))) }
        val b=PartitionEntryRecord("b",10,10,100)
        assertEquals(listOf(a,b),e.validatePartitions(listOf(b,a)))
    }
    @Test fun memoryDumpVersusWrite() = runBlocking {
        val r=MemoryRangeRequest(target,0,10,100)
        assertEquals(10L,r.endExclusive)
        assertTrue(e.memoryPreview(r,true).eligible)
        invalid { r.copy(riskTier=write) }
        val w=r.copy(riskTier=write,requiresExplicitConfirmation=true)
        assertFalse(e.memoryPreview(w,true).eligible)
        WriteGate.arm(target)
        assertTrue(e.memoryPreview(w,true).eligible)
        assertTrue(e.memoryPreview(w,true).requiresConfirmation)
    }
    @Test fun bulkEndpointValidation() = runBlocking {
        invalid { bulk(0) }; invalid { bulk(1) }; invalid { bulk(144) }
        WriteGate.arm(target)
        assertFalse(e.usbPreview(bulk(),true,0,setOf(130),false).eligible)
        assertTrue(e.usbPreview(bulk(),true,0,setOf(129),false).eligible)
    }
    @Test fun controlEndpointValidation() = runBlocking {
        val s=UsbTransferSpec(target,UsbTransferKind.CONTROL,UsbTransferDirection.IN,0,8,100,128,1,0,0,raw,true)
        invalid { s.copy(endpointAddress=1) }; invalid { s.copy(requestType=0) }
        WriteGate.arm(target)
        assertFalse(e.usbPreview(s,true,0,emptySet(),false).eligible)
        assertTrue(e.usbPreview(s,true,0,emptySet(),true).eligible)
    }
    @Test fun rawUsbCannotDowngrade() = runBlocking {
        invalid { bulk(risk=read) }; invalid { bulk(confirm=false) }
        val p=e.usbPreview(bulk(),true,0,setOf(129),false)
        assertEquals(raw,p.risk); assertTrue(p.requiresConfirmation); assertFalse(p.eligible)
    }
    @Test fun otgBoundary() = runBlocking {
        try { e.otgPreview(target,"/vol","/volume/file",false,true,true); fail() } catch (_: IllegalArgumentException) {}
        assertFalse(e.otgPreview(target,"/vol","/vol/file",false,true,false).eligible)
        assertTrue(e.otgPreview(target,"/vol","/vol/file",false,true,true).eligible)
        assertFalse(e.otgPreview(target,"/vol","/vol/file",true,true,true).eligible)
        WriteGate.arm(target)
        assertTrue(e.otgPreview(target,"/vol","/vol/file",true,true,true).eligible)
    }
    @Test fun serialRawRequiresGate() = runBlocking {
        val p=e.serialPreview(target,byteArrayOf(1),true)
        assertEquals(raw,p.risk); assertTrue(p.requiresConfirmation); assertFalse(p.eligible)
        WriteGate.arm(target)
        assertTrue(e.serialPreview(target,byteArrayOf(1),true).eligible)
        invalid { SerialHexFrameSummary(target,"01",true,read,false) }
    }
    @Test fun frameFormatsRoundTrip() {
        for ((f,s) in listOf(SpecializedWorkspaceEngine.FrameFormat.ASCII to "ABC",
            SpecializedWorkspaceEngine.FrameFormat.UTF8 to "caf\u00e9",
            SpecializedWorkspaceEngine.FrameFormat.HEX to "00FF80")) {
            assertEquals(s,e.formatFrame(e.parseFrame(s,f),f))
        }
        invalid { e.parseFrame("0",SpecializedWorkspaceEngine.FrameFormat.HEX) }
        invalid { e.parseFrame("GG",SpecializedWorkspaceEngine.FrameFormat.HEX) }
        invalid { e.parseFrame("\u00e9",SpecializedWorkspaceEngine.FrameFormat.ASCII) }
    }
    @Test fun countersTrackCompletedTransportOnly() = runBlocking {
        e.serialPreview(target,byteArrayOf(1),true)
        assertEquals(SpecializedWorkspaceEngine.Counters(),e.transportCounts(target))
        e.recordTransportCounts(target,2,3)
        assertEquals(SpecializedWorkspaceEngine.Counters(6,8),e.recordTransportCounts(target,4,5))
        assertEquals(SpecializedWorkspaceEngine.Counters(),e.transportCounts("other"))
    }
    @Test fun adbFastbootConnectionAndEvidence() = runBlocking {
        val d=WorkspaceDomain.ADB_FASTBOOT_DIAGNOSTICS
        val a=SpecializedWorkspaceEngine.DiagnosticAction.READ
        val adb=e.diagnosticCapability(d,"adb",target,a,true,true,"observed")
        val fastboot=e.diagnosticCapability(d,"fastboot",target,a,false,true,"not observed")
        assertTrue(e.diagnosticPreview(adb,true).eligible)
        assertFalse(e.diagnosticPreview(adb,false).eligible)
        assertFalse(e.diagnosticPreview(fastboot,true).eligible)
        assertFalse(e.diagnosticCapability(d,"adb",target,a,true,false,"unverified").available)
    }
    @Test fun rebootAndFlashGated() = runBlocking {
        val d=WorkspaceDomain.ADB_FASTBOOT_DIAGNOSTICS
        for ((a,r) in listOf(SpecializedWorkspaceEngine.DiagnosticAction.REBOOT to OperationRiskTier.STATE_MUTATING,
            SpecializedWorkspaceEngine.DiagnosticAction.FLASH to write)) {
            WriteGate.disarm()
            val c=e.diagnosticCapability(d,a.name,target,a,true,true,"observed")
            assertEquals(r,c.riskTier); assertTrue(c.requiresExplicitConfirmation)
            assertFalse(e.diagnosticPreview(c,true).eligible)
            WriteGate.arm(target)
            assertTrue(e.diagnosticPreview(c,true).eligible)
        }
    }
    @Test fun rootAndEthernetCapabilitiesSeparate() = runBlocking {
        val d=WorkspaceDomain.ROOT_AND_ETHERNET_DIAGNOSTICS
        val eth=e.diagnosticCapability(d,"ethernet",target,SpecializedWorkspaceEngine.DiagnosticAction.READ,true,true,"observed")
        val root=e.diagnosticCapability(d,"root",target,SpecializedWorkspaceEngine.DiagnosticAction.PRIVILEGED,true,true,"observed")
        assertTrue(e.diagnosticPreview(eth,true).eligible)
        assertEquals(raw,root.riskTier); assertTrue(root.requiresExplicitConfirmation)
        assertFalse(e.diagnosticPreview(root,true).eligible)
        WriteGate.arm(target)
        assertTrue(e.diagnosticPreview(root,true).eligible)
        e.markUncertainFlashPending(target)
        assertFalse(e.diagnosticPreview(root,true).eligible)
        assertTrue(e.diagnosticPreview(eth,true).eligible)
    }
}
