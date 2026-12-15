package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

class SessionHistoryAndExportTest {
    @get:Rule val temp=TemporaryFolder()
    private val id=UUID.fromString("11111111-2222-4333-8444-555555555555")
    private val other=UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
    private val stamp="2026-12-14T12:00:00Z mono_ns=1"
    private fun base()=File(temp.root,"hardware-logs")
    private fun engine()=SessionHistoryEngine(temp.root)
    private fun session(folder:String="Device_A",uuid:UUID=id,legacy:Boolean=false):File =
        File(base(),folder+"/"+if(legacy) uuid.toString() else "2026-12-14/12-00-00_UTC+0000_"+uuid).apply { mkdirs() }
    private fun log(dir:File,text:String,name:String="Complete_Session.txt")=File(dir,name).apply { writeText(text) }
    private fun profile(folder:String,body:String)=File(base(),folder+"/Device_Profile.json").apply { parentFile!!.mkdirs();writeText(body) }
    private fun rejected(block:()->Unit) { try { block();fail("Expected rejection") } catch(e:IllegalArgumentException) {} }
    @Test fun absentRoot() { assertTrue(engine().sessions().isEmpty());assertFalse(base().exists()) }
    @Test fun datedDiscovery() { session();val s=engine().sessions().single();assertEquals(id,s.ref.sessionId);assertEquals(HistorySessionLayout.DATED,s.layout) }
    @Test fun datedTimestamp() { session();assertEquals(Instant.parse("2026-12-14T12:00:00Z"),engine().sessions().single().startedUtc) }
    @Test fun legacyDiscovery() { session(legacy=true);assertEquals(HistorySessionLayout.LEGACY,engine().sessions().single().layout) }
    @Test fun legacyUnknownTime() { session(legacy=true);assertNull(engine().sessions().single().startedUtc) }
    @Test fun legacyHashKind() { session("a".repeat(64),legacy=true);assertEquals(HistoryDeviceKind.LEGACY,engine().sessions().single().deviceKind) }
    @Test fun tabletRoot() { session("Tablet_Host_Root");assertEquals(HistoryDeviceKind.TABLET_HOST,engine().sessions().single().deviceKind) }
    @Test fun tabletNative() { session("Tablet_Host_Native");assertEquals(HistoryDeviceKind.TABLET_HOST,engine().sessions().single().deviceKind) }
    @Test fun missingProfile() { session();val p=engine().profiles().single();assertNull(p.model);assertNull(p.vendorId);assertNull(p.stableIdentity);assertEquals(HistoryDeviceKind.UNKNOWN,p.kind) }
    @Test fun missingSessionMetadata() { session();val s=engine().sessions().single();assertFalse(s.metadataAvailable);assertNull(s.endedUtc);assertNull(s.connectionType) }
    @Test fun validProfile() { session();profile("Device_A","{\"deviceFolder\":\"Device_A\",\"kind\":\"USB_BRIDGE\",\"vendorId\":4292,\"productId\":60000,\"model\":\"CP210x\"}");val p=engine().profiles().single();assertEquals(HistoryDeviceKind.USB_BRIDGE,p.kind);assertEquals("CP210x",p.model) }
    @Test fun mismatchedProfile() { session();profile("Device_A","{\"deviceFolder\":\"Device_B\",\"model\":\"wrong\"}");assertNull(engine().profiles().single().model) }
    @Test fun malformedProfile() { session();profile("Device_A","{broken");assertNull(engine().profiles().single().model) }
    @Test fun invalidDateIgnored() { File(base(),"Device_A/2026-02-30/12-00-00_UTC+0000_"+id).mkdirs();assertTrue(engine().sessions().isEmpty()) }
    @Test fun duplicateReferenceRejected() { session();session(legacy=true);assertTrue(engine().sessions().isEmpty()) }
    @Test fun sourceUnchanged() { val d=session();val f=log(d,"$stamp TX count=3 text=abc");val before=f.readBytes();val names=d.list()!!.sorted();engine().profiles();engine().sessions();engine().search(HistorySearchQuery("abc"));assertArrayEquals(before,f.readBytes());assertEquals(names,d.list()!!.sorted()) }
    @Test fun deviceIsolation() { session("Device_A");session("Device_B");assertEquals(2,engine().sessions().size);assertEquals("Device_A",engine().sessions("Device_A").single().ref.deviceFolder) }
    @Test fun searchIsolation() { log(session("Device_A"),"$stamp TX count=1 text=needle");log(session("Device_B"),"$stamp RX count=1 text=needle");assertEquals("Device_B",engine().search(HistorySearchQuery("needle",deviceFolder="Device_B")).single().session.deviceFolder) }
    @Test fun sessionIsolation() { log(session(uuid=id),"$stamp TX count=1 text=needle");log(session(uuid=other),"$stamp RX count=1 text=needle");assertEquals(other,engine().search(HistorySearchQuery("needle",session=HistorySessionRef("Device_A",other))).single().session.sessionId) }
    @Test fun searchCaseInsensitive() { log(session(),"$stamp TX count=1 text=Needle");assertEquals(1,engine().search(HistorySearchQuery("needle")).size) }
    @Test fun searchCaseSensitive() { log(session(),"$stamp TX count=1 text=Needle");assertTrue(engine().search(HistorySearchQuery("needle",caseSensitive=true)).isEmpty()) }
    @Test fun searchDirection() { log(session(),"$stamp TX count=1 text=needle\n$stamp RX count=1 text=needle");assertEquals(HistoryDirection.RX,engine().search(HistorySearchQuery("needle",directions=setOf(HistoryDirection.RX))).single().direction) }
    @Test fun searchDateFilter() { log(session(),"$stamp TX count=1 text=needle");assertTrue(engine().search(HistorySearchQuery("needle",fromUtc=Instant.parse("2026-12-15T00:00:00Z"))).isEmpty()) }
    @Test fun searchLogKind() { val d=session();log(d,"$stamp needle");log(d,"$stamp needle","Errors.txt");assertEquals(HistoryLogKind.ERRORS,engine().search(HistorySearchQuery("needle",logKinds=setOf(HistoryLogKind.ERRORS))).single().logKind) }
    @Test fun searchResultLimit() { log(session(),List(4){"$stamp needle"}.joinToString("\n"));assertEquals(2,engine().search(HistorySearchQuery("needle",maxResults=2)).size) }
    @Test fun searchByteLimit() { log(session(),"$stamp needle");assertTrue(engine().search(HistorySearchQuery("needle",maxScanBytes=5)).isEmpty()) }
    @Test fun traversalRejected() { rejected { engine().sessions("../outside") };rejected { HistorySessionRef("../outside",id) } }
    @Test fun symlinkDeviceRejected() { val outside=temp.newFolder("outside");base().mkdirs();Files.createSymbolicLink(File(base(),"Device_Link").toPath(),outside.toPath());assertTrue(engine().profiles().isEmpty()) }
    @Test fun symlinkLogRejected() { val d=session();val outside=temp.newFile("outside.txt").apply { writeText("$stamp needle") };Files.createSymbolicLink(File(d,"Complete_Session.txt").toPath(),outside.toPath());assertTrue(engine().search(HistorySearchQuery("needle")).isEmpty()) }
    @Test fun symlinkSessionRejected() { val outside=temp.newFolder("external-session");val device=File(base(),"Device_A").apply { mkdirs() };Files.createSymbolicLink(File(device,id.toString()).toPath(),outside.toPath());assertTrue(engine().sessions().isEmpty()) }
}
