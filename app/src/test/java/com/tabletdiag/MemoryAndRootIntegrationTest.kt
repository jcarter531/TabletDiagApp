package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

/** JVM logging and model tests plus explicit Android-only source contracts.
 * No fixture is evidence of live hardware access. */
class MemoryAndRootIntegrationTest {
    @get:Rule val temp=TemporaryFolder()
    private fun source(name:String):String {
        val relative="src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(relative),File("app",relative)).first{it.isFile}.readText()
    }
    private fun journal(device:String="tablet-host-root")=PersistentLoggingEngine(temp.root,device)
    private fun contract(file:String,vararg fragments:String) {
        val s=source(file)
        fragments.forEach { assertTrue("Missing contract: "+it,s.contains(it)) }
    }
    @Test fun partialOutboundActualBytes() {
        val j=journal(); val b=byteArrayOf(1,2,3,4,5)
        assertEquals(2,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,b,1,4,PersistentLoggingEngine.Sensitivity.NORMAL){2})
        assertArrayEquals(byteArrayOf(2,3),File(j.directory,"Raw_TX_RX.bin").readBytes())
    }
    @Test fun partialInboundActualBytes() {
        val j=journal(); val b=byteArrayOf(7,8,9,10)
        assertEquals(2,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,b,0,4,PersistentLoggingEngine.Sensitivity.NORMAL){2})
        assertArrayEquals(byteArrayOf(7,8),File(j.directory,"Raw_TX_RX.bin").readBytes())
    }
    @Test fun invalidLengthNotRecorded() {
        val j=journal()
        assertEquals(5,UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,ByteArray(4),0,4,PersistentLoggingEngine.Sensitivity.NORMAL){5})
        assertEquals(0L,File(j.directory,"Raw_TX_RX.bin").length())
    }
    @Test fun authOutboundCountWithoutPayload() {
        val j=journal(); val b="PRIVATE_AUTH_STAGE7".toByteArray()
        UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.TX,b,0,b.size,UsbBulkTransport.adbTxSensitivity("AUTH")){b.size}
        assertEquals(0L,File(j.directory,"Raw_TX_RX.bin").length())
        val log=File(j.directory,"Complete_Session.txt").readText()
        assertTrue(log.contains("count="+b.size)); assertFalse(log.contains("PRIVATE_AUTH_STAGE7"))
    }
    @Test fun authInboundCountWithoutPayload() {
        val j=journal(); val b="PRIVATE_AUTH_STAGE7".toByteArray()
        UsbBulkTransport.tracked(j,PersistentLoggingEngine.Direction.RX,b,0,b.size,UsbBulkTransport.adbRxSensitivity(0x48545541)){b.size}
        assertEquals(0L,File(j.directory,"Raw_TX_RX.bin").length())
        assertFalse(File(j.directory,"Complete_Session.txt").readText().contains("PRIVATE_AUTH_STAGE7"))
    }
    @Test fun rawSnapshotUnknownNotZero() {
        assertNull(UsbBulkTransport.Companion.RawBulkResult(null,"IOException").snapshot)
    }
    @Test fun rawPartialSnapshotRetained() {
        val s=UsbBulkTransport.TransferSnapshot(3L,0L,byteArrayOf(),false,false,false)
        val r=UsbBulkTransport.Companion.RawBulkResult(s,"IllegalStateException")
        val snapshot=requireNotNull(r.snapshot)
        assertEquals(3L,snapshot.transmittedByteCount); assertFalse(snapshot.completed)
    }
    @Test fun rawSessionContract() = contract("UsbBulkTransport","binding.scope.logger,::current","coordinator.currentBinding(binding)","Confirmation.consume")
    @Test fun rawCaptureContract() = contract("UsbBulkTransport","if(actual in 0..byteCount) measured","if(isInbound && !sensitive) buffer.copyOf(actual)","snapshot?.copy(completed=false)")
    @Test fun rawAdbSuppressionContract() = contract("UsbBulkTransport","iface.interfaceProtocol==1) PersistentLoggingEngine.Sensitivity.ADB_AUTH")
    @Test fun rootJournalIndexed() {
        val j=journal(); j.operation("Root fixture")
        assertEquals("Tablet_Host_Root",SessionHistoryEngine(temp.root).sessions().single().ref.deviceFolder)
    }
    @Test fun nativeJournalIndexed() {
        val j=journal("tablet-host-native"); j.operation("Native fixture")
        assertEquals("Tablet_Host_Native",SessionHistoryEngine(temp.root).sessions().single().ref.deviceFolder)
    }
    @Test fun hostCrossRootIndex() {
        journal().operation("Root fixture")
        val other=temp.newFolder()
        PersistentLoggingEngine(other,"tablet-host-native").operation("Native fixture")
        assertEquals(setOf("Tablet_Host_Root","Tablet_Host_Native"),SessionHistoryEngine(temp.root,listOf(other)).sessions().map{it.ref.deviceFolder}.toSet())
    }
    @Test fun coordinatorRootsContract() = contract("StudioBox25Coordinator","SessionHistoryEngine(root, listOf(app.filesDir))","PersistentLoggingEngine(root, \"tablet-host-root\", session)","PersistentLoggingEngine(root, \"tablet-host-native\")")
    @Test fun serialOwnershipContract() = contract("StudioBox25Coordinator","manager.bindSession(expected)","onSerialDisconnected(expected)")
    @Test fun rootOwnershipContract() = contract("RootHardwareManager","owner.rootJournal(existing)","owner.attachRoot(hostIdentity,::rootAvailable)","requireCurrent()")
    @Test fun rootReleaseContract() = contract("RootHardwareManager","coordinator?.revokeTransport(old)","if(!rooted) releaseSession()")
    @Test fun rootDiagnosticRedaction() {
        val j=journal()
        val text=RootHardwareManager.recordDiagnostic(j,RootHardwareManager.Diagnostic.STORAGE,listOf("PRIVATE_ROOT_FIXTURE"),emptyList(),0)
        assertTrue(text.contains("PRIVATE_ROOT_FIXTURE"))
        assertFalse(File(j.directory,"Complete_Session.txt").readText().contains("PRIVATE_ROOT_FIXTURE"))
    }
    @Test fun rootFailureLogged() {
        val j=journal()
        RootHardwareManager.recordFailure(j,"inventory",IllegalStateException("PRIVATE_ROOT_FIXTURE"))
        val text=File(j.directory,"Errors.txt").readText()
        assertTrue(text.contains("IllegalStateException")); assertFalse(text.contains("PRIVATE_ROOT_FIXTURE"))
    }
    @Test fun rootAvailabilityFalse() { assertFalse(RootHardwareManager.recordAvailability(journal(),false)) }
    @Test fun rootAvailabilityTrue() { assertTrue(RootHardwareManager.recordAvailability(journal(),true)) }
    @Test fun blockInventoryContract() = contract("MemoryExplorerEngine","test -r /proc/partitions && head -c 65537 /proc/partitions")
    @Test fun mtdInventoryContract() = contract("MemoryExplorerEngine","test -r /proc/mtd && head -c 65537 /proc/mtd")
    @Test fun inventoryRootGateContract() = contract("MemoryExplorerEngine","coordinator.rootJournal(binding)","shell.isRoot && coordinator.currentBinding(binding)","check(result.code==0)")
    @Test fun inventoryBoundsContract() = contract("MemoryExplorerEngine","out.size<=4096","<=65536L","check(out.isNotEmpty())")
    @Test fun inventoryCancellationContract() = contract("MemoryExplorerEngine","cancelled() || Thread.currentThread().isInterrupted","verify()")
    @Test fun fastbootProductAllowed() { assertTrue(SecurityPolicy.fastbootAllowed("getvar:product")) }
    @Test fun fastbootPartitionQueryNotApproved() { assertFalse(SecurityPolicy.fastbootAllowed("getvar:partition-size:boot")) }
    @Test fun fastbootGateContract() = contract("MemoryExplorerEngine","binding.transport==StudioBox25Coordinator.Transport.FASTBOOT","hardware.supportsFastboot(device)","SecurityPolicy.fastbootAllowed(\"getvar:product\")")
    @Test fun cp210xRefusalContract() = contract("MemoryExplorerEngine","device.vendorId==0x10c4 && device.productId==0xea60","CP210x serial bridge is not a flash interface","else -> MemoryAccessState.UNSUPPORTED")
}
