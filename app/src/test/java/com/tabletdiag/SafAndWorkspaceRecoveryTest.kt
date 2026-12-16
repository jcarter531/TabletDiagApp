package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

class SafAndWorkspaceRecoveryTest {
    @get:Rule val temp=TemporaryFolder()
    private fun source(name:String):String {
        val relative="src/main/java/com/tabletdiag/"+name+".kt"
        return listOf(File(relative),File("app",relative)).first { it.isFile }.readText()
    }
    private fun has(name:String,vararg fragments:String) {
        val s=source(name)
        fragments.forEach { assertTrue(name+" missing "+it,s.contains(it)) }
    }
    private val ref=HistorySessionRef("Device_Private",UUID.fromString("11111111-2222-4333-8444-555555555555"))
    private fun prepared(format:HistoryExportFormat):SessionExportManager.Prepared {
        val dir=File(temp.root,"hardware-logs/"+ref.deviceFolder+"/"+ref.sessionId).apply { mkdirs() }
        File(dir,"Complete_Session.txt").writeText("2026-12-14T12:00:00Z mono_ns=1 TX count=3 text=SECRET_FIXTURE\nfile:///data/user/0/private")
        for(name in listOf("Raw_TX_RX.bin","Firmware_Dumps/raw.bin","Memory_Dumps/raw.bin")) {
            File(dir,name).apply { parentFile!!.mkdirs();writeText("BINARY_FIXTURE") }
        }
        return SessionExportManager(SessionHistoryEngine(temp.root)).prepare(
            HistoryExportOptions(setOf(ref),format,logKinds=setOf(HistoryLogKind.COMPLETE_SESSION),
                includeProfiles=false,includeSessionMetadata=false,includeDumpManifests=false))
    }
    private fun zipText(p:SessionExportManager.Prepared):String {
        val out=StringBuilder()
        ZipInputStream(p.bytes().inputStream()).use { z ->
            while(true) { val e=z.nextEntry ?: break;out.append(e.name).append('\n');out.append(z.readBytes().toString(Charsets.UTF_8));z.closeEntry() }
        }
        return out.toString()
    }
    private fun safe(text:String) {
        for(secret in listOf("SECRET_FIXTURE","BINARY_FIXTURE","file://","/data/user/0","Raw_TX_RX.bin","Device_Private"))
            assertFalse(secret,text.contains(secret))
    }
    @Test fun exactImportLimit(){assertEquals(536870912L,MemoryExplorerEngine.MAX_IMPORT_BYTES)}
    @Test fun metadataUnknownSize(){assertNull(MemoryExplorerEngine.ImportMetadata("image.img",null).declaredSize)}
    @Test fun metadataKnownSize(){assertEquals(12L,MemoryExplorerEngine.ImportMetadata("image.img",12L).declaredSize!!)}
    @Test fun revokedAccessException(){val e=MemoryExplorerEngine.ImportAccessException(SecurityException("fixture"));assertTrue(e is java.io.IOException);assertTrue(e.message!!.contains("revoked"))}
    @Test fun zipSanitized(){safe(zipText(prepared(HistoryExportFormat.ZIP)))}
    @Test fun textSanitized(){safe(prepared(HistoryExportFormat.TEXT).bytes().toString(Charsets.UTF_8))}
    @Test fun zipPreviewReady(){assertEquals(HistoryPreviewState.READY,prepared(HistoryExportFormat.ZIP).preview.state)}
    @Test fun textPreviewReady(){assertEquals(HistoryPreviewState.READY,prepared(HistoryExportFormat.TEXT).preview.state)}
    @Test fun exportByteCount(){val p=prepared(HistoryExportFormat.ZIP);assertEquals(p.bytes().size,p.byteCount)}
    @Test fun textSnapshotDefensive(){val p=prepared(HistoryExportFormat.TEXT);val before=p.bytes();p.bytes().fill(0);assertArrayEquals(before,p.bytes())}
    @Test fun noLiveMemoryWithoutTarget(){val e=MemoryExplorerEngine(DumpStorageManager(temp.root));assertEquals(MemoryAccessState.NO_TARGET,e.hardwareState(null,false,false).access)}
    @Test fun liveMemoryUnsupported(){val e=MemoryExplorerEngine(DumpStorageManager(temp.root));val b=CommandTargetBinding("test","usb:test",UUID.randomUUID(),DiscoveryTransport.USB_SERIAL);assertEquals(MemoryAccessState.UNSUPPORTED,e.hardwareState(b,true,true).access)}
    @Test fun compressorWritesBlocked(){assertFalse(W960CompressorProtection.configurationWritable)}
    // Source contracts cover Android-only paths; real providers and recreation require instrumentation.
    @Test fun metadataQueryContract(){has("MemoryExplorerEngine","OpenableColumns.DISPLAY_NAME","OpenableColumns.SIZE","resolver.query","SecurityPolicy.displayName")}
    @Test fun streamingBoundContract(){has("MemoryExplorerEngine","MAX_IMPORT_BYTES-total","metadata.declaredSize<=MAX_IMPORT_BYTES","ByteArray(64*1024)")}
    @Test fun cancellationContract(){has("MemoryExplorerEngine","checkCancelled()","Thread.currentThread().isInterrupted","finally { if(!complete) file.delete() }")}
    @Test fun noAutoFlashContract(){val s=source("MemoryExplorerEngine").substringAfter("fun importFromSaf(").substringBefore("fun hardwareState(");assertFalse(s.contains("fastboot"));assertFalse(s.contains("Confirmation.issue"));assertFalse(s.contains("WriteGate.arm"))}
    @Test fun importUriContract(){has("MemoryExplorerEngine","uri.scheme==\"content\"","catch(e:SecurityException)","ImportAccessException(e)")}
    @Test fun importDashboardContract(){has("DashboardScreen","engine.importFromSaf","importCancel.set(true)","activity?.acceptSafResult")}
    @Test fun treeExportContract(){has("SessionExportManager","ACTION_OPEN_DOCUMENT_TREE","DocumentsContract.createDocument","DocumentsContract.isTreeUri","deleteDocument")}
    @Test fun verifiedExportContract(){has("SessionExportManager","writeVerified(context,p,uri)","verifySaved(context,p,uri)","MessageDigest.isEqual(digest.digest()")}
    @Test fun sharedExportWorkspace(){
        val s=source("DashboardScreen")
        has("DashboardScreen","\"Export\" -> { SessionHistoryWorkspace(coordinator) }",
            "\"Session History\" -> { SessionHistoryWorkspace(coordinator) }",
            "exporter.saveToSafTree","exporter.saveToSaf")
        // Reports now has its own sanitized archive; do not lose its original session-export access.
        val reports=s.substringAfter("\n  \"Reports\" -> {","").substringBefore("\n  \"Health Center\" -> {")
        assertTrue("Reports must open the professional report workspace",reports.contains("ProfessionalReports("))
        assertTrue("Reports must still link to the shared session history/export workspace",
            reports.contains("TextButton(onClick={navigate(\"Session History\")})"))
        assertTrue("Report export must use the explicit document destination",
            reports.contains("professionalReportDestination.launch("))
        has("DashboardScreen","ActivityResultContracts.CreateDocument(\"application/json\")",
            "uri.scheme!=\"content\"","professionalReportJson(report).toString(2)")
        has("ProfessionalReports","requireProfessionalSanitizedReport(report)","report.verifyChecksum()")
    }
    @Test fun pickerCancellationContract(){has("MainActivity","if(uri==null)","Document selection cancelled","safOperation=null")}
    @Test fun recreationContract(){has("MainActivity","override fun onSaveInstanceState","recoverSafState(savedInstanceState)","saf.kind","saf.phase","select again and review export preview")}
    @Test fun staleResultContract(){has("MainActivity","operation.id!=id","operation.phase!=SafPhase.PICKING","checkUriPermission")}
    @Test fun liveWorkspaceContract(){has("DashboardScreen","LiveSerialWorkspace(\"Discovery\"","LiveSerialWorkspace(\"Command Center\"","LiveSerialWorkspace(\"W960T\"","Live flash reads unavailable")}
}
