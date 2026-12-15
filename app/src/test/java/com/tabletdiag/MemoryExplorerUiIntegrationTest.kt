package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File

/** Pure parser/model tests and Android integration source contracts, not hardware certification. */
class MemoryExplorerUiIntegrationTest {
    @get:Rule val temp=TemporaryFolder()
    private fun engine()=MemoryExplorerEngine(DumpStorageManager(temp.root))
    private val block=MemoryExplorerEngine.HostInventory.BLOCK
    private val mtd=MemoryExplorerEngine.HostInventory.MTD
    private val bh="major minor #blocks name"
    private val mh="dev: size erasesize name"
    private fun reject(kind:MemoryExplorerEngine.HostInventory,vararg rows:String) {
        try { engine().parseHostInventory(kind,rows.toList()); fail("Malformed inventory accepted") }
        catch(_:IllegalArgumentException) {}
    }
    private fun contract(file:String,vararg fragments:String) {
        val relative="src/main/java/com/tabletdiag/$file.kt"
        val s=listOf(File(relative),File("app",relative)).first{it.isFile}.readText()
        fragments.forEach { assertTrue("Missing contract: "+it,s.contains(it)) }
    }
    @Test fun blockCapacity() {
        val p=engine().parseHostInventory(block,listOf(bh,"8 1 2048 sda1")).single()
        assertEquals(2097152L,p.sizeBytes)
        assertEquals("sda1",p.name)
    }
    @Test fun blockDeviceNumbers() {
        val p=engine().parseHostInventory(block,listOf(bh,"259 12 1 nvme0n1p1")).single()
        assertEquals(259,p.major?.toInt());assertEquals(12,p.minor?.toInt())
    }
    @Test fun blockWhitespace() { assertEquals(2,engine().parseHostInventory(block,listOf("  major minor #blocks name","", "8\t0 1 sda","8 1 2 sda1")).size) }
    @Test fun emptyBlockInventory() { assertTrue(engine().parseHostInventory(block,listOf(bh)).isEmpty()) }
    @Test fun mtdCapacity() {
        val p=engine().parseHostInventory(mtd,listOf(mh,"mtd0: 00100000 00010000 \"boot\"")).single()
        assertEquals(1048576L,p.sizeBytes);assertEquals(65536L,p.eraseSizeBytes?.toLong())
    }
    @Test fun mtdIndexAndName() {
        val p=engine().parseHostInventory(mtd,listOf(mh,"mtd12: 10000 1000 \"system data\"")).single()
        assertEquals(12,p.mtdIndex?.toInt());assertEquals("system data",p.name)
    }
    @Test fun emptyMtdInventory() { assertTrue(engine().parseHostInventory(mtd,listOf(mh)).isEmpty()) }
    @Test fun missingHeader() = reject(block,"8 0 1 sda")
    @Test fun wrongHeader() = reject(mtd,bh)
    @Test fun negativeBlocks() = reject(block,bh,"8 0 -1 sda")
    @Test fun overflowBlocks() = reject(block,bh,"8 0 9223372036854775807 sda")
    @Test fun overflowMajor() = reject(block,bh,"999999999999 0 1 sda")
    @Test fun duplicateBlock() = reject(block,bh,"8 0 1 sda","8 0 2 sdb")
    @Test fun duplicateMtd() = reject(mtd,mh,"mtd0: 1000 100 \"a\"","mtd0: 2000 100 \"b\"")
    @Test fun invalidHex() = reject(mtd,mh,"mtd0: xyz 100 \"a\"")
    @Test fun invalidErase() = reject(mtd,mh,"mtd0: 100 200 \"a\"")
    @Test fun zeroErase() = reject(mtd,mh,"mtd0: 100 0 \"a\"")
    @Test fun controlCharacter() = reject(block,bh,"8 0 1 sd\u0000a")
    @Test fun oversizedInventory() = reject(block,bh,"a".repeat(65536))
    @Test fun rootCapability() {
        val r=engine().liveCapability(StudioBox25Coordinator.Transport.ROOT,true,true,true)
        assertTrue(r.hostMetadataAvailable);assertFalse(r.liveDumpAvailable);assertFalse(r.fastbootProductAvailable)
    }
    @Test fun fastbootCapability() {
        val r=engine().liveCapability(StudioBox25Coordinator.Transport.FASTBOOT,true,true,true,true)
        assertTrue(r.fastbootProductAvailable);assertFalse(r.liveDumpAvailable)
    }
    @Test fun serialBridgeCapability() {
        val r=engine().liveCapability(StudioBox25Coordinator.Transport.FASTBOOT,true,true,true,true,true)
        assertEquals(MemoryExplorerEngine.LiveCapability.SERIAL_BRIDGE_UNSUPPORTED,r.capability)
        assertFalse(r.fastbootProductAvailable)
    }
    @Test fun permissionGate() {
        assertEquals(MemoryExplorerEngine.LiveCapability.PERMISSION_REQUIRED,engine().liveCapability(StudioBox25Coordinator.Transport.ROOT,true,false,true).capability)
    }
    @Test fun sessionGate() {
        assertEquals(MemoryExplorerEngine.LiveCapability.SESSION_REQUIRED,engine().liveCapability(StudioBox25Coordinator.Transport.FASTBOOT,true,true,false,true).capability)
    }
    @Test fun incompatibleFastboot() {
        assertEquals(MemoryExplorerEngine.LiveCapability.UNSUPPORTED,engine().liveCapability(StudioBox25Coordinator.Transport.FASTBOOT,true,true,true,false).capability)
    }
    @Test fun nativeHostAttributionContract() = contract("NativeBinaryRunner","coordinator?.openNativeHostJournal","PersistentLoggingEngine(context.noBackupFilesDir,\"tablet-host-native\")","if(identity!=null) journal.operation")
    @Test fun nativeCoordinatorUiContract() = contract("DashboardScreen","NativeBinaryRunner(context,coordinator)")
    @Test fun measuredBulkUiContract() = contract("DashboardScreen","UsbBulkTransport.performMeasuredBulkTransfer","snapshot.transmittedByteCount","snapshot.receivedByteCount","snapshot.response","Transfer incomplete","TX unavailable / RX unavailable")
    @Test fun authExclusionUiContract() = contract("DashboardScreen","snapshot.authenticationBytesExcluded","A_AUTH credentials excluded from capture","ADB A_AUTH authentication payloads excluded")
    @Test fun staleAndCapabilityUiContract() = contract("DashboardScreen","remember(device,revision)","!coordinator.currentBinding(b)","inventoryResult=null","liveCancel.set(true)","engine.liveCapability","CP210x serial bridge: flash access blocked.")
}
