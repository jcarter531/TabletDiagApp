package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class SessionExportSecurityTest {
    @get:Rule val temp=TemporaryFolder()
    private val ref=HistorySessionRef("Device_Private",UUID.fromString("11111111-2222-4333-8444-555555555555"))
    private val stamp="2026-12-14T12:00:00Z mono_ns=1"
    private fun dir()=File(temp.root,"hardware-logs/"+ref.deviceFolder+"/"+ref.sessionId).apply { mkdirs() }
    private fun manager()=SessionExportManager(SessionHistoryEngine(temp.root))
    private fun options(kind:HistoryLogKind=HistoryLogKind.COMPLETE_SESSION)=HistoryExportOptions(setOf(ref),logKinds=setOf(kind),includeProfiles=false,includeSessionMetadata=false,includeDumpManifests=false)
    private fun prepared():SessionExportManager.Prepared {
        File(dir(),"Complete_Session.txt").writeText("$stamp TX count=3 text=secret")
        return manager().prepare(options())
    }
    private fun unzip(p:SessionExportManager.Prepared):Map<String,ByteArray> {
        val result=linkedMapOf<String,ByteArray>()
        ZipInputStream(p.bytes().inputStream()).use { z ->
            while(true) { val e=z.nextEntry ?: break; assertFalse(result.containsKey(e.name)); result[e.name]=z.readBytes(); z.closeEntry() }
        }
        return result
    }
    private fun sha(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun reject(block:()->Unit) { try { block(); fail("Expected rejection") } catch(e:IllegalArgumentException) {} }
    private fun redacted(input:String,vararg secrets:String,name:String="Complete_Session.txt",kind:HistoryLogKind=HistoryLogKind.COMPLETE_SESSION) {
        val f=File(dir(),name).apply { writeText(input) }
        val p=manager().prepare(options(kind))
        val output=unzip(p).values.single().toString(Charsets.UTF_8)
        assertTrue(output.contains("[REDACTED"))
        secrets.forEach { assertFalse("Leaked fixture: "+it,output.contains(it)) }
        assertEquals(input,f.readText())
    }
    private fun excluded(path:String) {
        val f=File(dir(),path).apply { parentFile!!.mkdirs();writeText("PRIVATE_BINARY_FIXTURE") }
        val p=prepared()
        val z=unzip(p)
        assertEquals(1,z.size)
        assertTrue(z.keys.single().endsWith("/Complete_Session.txt"))
        assertFalse(z.values.single().toString(Charsets.UTF_8).contains("PRIVATE_BINARY_FIXTURE"))
        assertEquals("PRIVATE_BINARY_FIXTURE",f.readText())
    }
    // JVM source-contract checks for Android-only SAF calls; provider behavior needs instrumentation.
    private fun source():String {
        val relative="src/main/java/com/tabletdiag/SessionExportManager.kt"
        return listOf(File(relative),File("app",relative)).first { it.isFile }.readText()
    }
    @Test fun splitTx() { redacted("$stamp TX count=4 text=pass\n$stamp TX count=4 text=word", "pass", "word") }
    @Test fun splitRx() { redacted("$stamp RX count=3 text=tok\n$stamp RX count=3 text=abc", "tok", "abc") }
    @Test fun mixedDirections() { redacted("$stamp TX count=3 text=usr\n$stamp RX count=3 text=pwd", "usr", "pwd") }
    @Test fun hexUpper() { redacted("$stamp TX count=4 hex=50415353", "50415353") }
    @Test fun hexLower() { redacted("$stamp RX count=4 hex=70617373", "70617373") }
    @Test fun hexSpaced() { redacted("$stamp TX count=4 hex=70 61 73 73", "70 61 73 73") }
    @Test fun hexSplit() { redacted("$stamp TX count=2 hex=7061\n$stamp RX count=2 hex=7373", "7061", "7373") }
    @Test fun bearer() { redacted("$stamp Authorization: Bearer secret123", "Bearer", "secret123") }
    @Test fun unstructured() { redacted("password=secret123", "secret123") }
    @Test fun multiline() { redacted("$stamp token=secret123\ncontinuation456", "secret123", "continuation456") }
    @Test fun errorsSanitized() { redacted("$stamp password=secret123", "secret123", name="Errors.txt", kind=HistoryLogKind.ERRORS) }
    @Test fun operationsSanitized() { redacted("$stamp token=secret123", "secret123", name="Operations.txt", kind=HistoryLogKind.OPERATIONS) }
    @Test fun rawCaptureExcluded() { excluded("Raw_TX_RX.bin") }
    @Test fun firmwareExcluded() { excluded("Firmware_Dumps/firmware.bin") }
    @Test fun memoryExcluded() { excluded("Memory_Dumps/memory.bin") }
    @Test fun diagnosticExcluded() { excluded("Diagnostics/private.txt") }
    @Test fun rawOptInRejected() { reject { options().copy(includeRawBinary=true) } }
    @Test fun rawPreviewRejected() { reject { HistoryExportPreviewEntry(ref,HistoryExportKind.RAW_BINARY,"raw.bin",1,"a".repeat(64)) } }
    @Test fun previewReady() { assertEquals(HistoryPreviewState.READY, prepared().preview.state) }
    @Test fun previewNamesMatch() { val p=prepared(); assertEquals(p.preview.entries.map { it.archiveName }.toSet(), unzip(p).keys) }
    @Test fun previewSizesMatch() { val p=prepared(); val z=unzip(p); p.preview.entries.forEach { assertEquals(it.byteCount,z.getValue(it.archiveName).size.toLong()) } }
    @Test fun previewHashesMatch() { val p=prepared(); val z=unzip(p); p.preview.entries.forEach { assertEquals(it.sha256,sha(z.getValue(it.archiveName))) } }
    @Test fun snapshotImmutable() { val p=prepared(); val before=p.bytes(); File(dir(),"Complete_Session.txt").writeText("changed"); assertArrayEquals(before,p.bytes()); p.bytes().fill(0); assertArrayEquals(before,p.bytes()) }
    @Test fun wrongPreviewRejected() { val p=prepared(); reject { manager().createDocumentIntent(p,UUID.randomUUID()) } }
    @Test fun blockedPreviewRejected() { dir(); val p=manager().prepare(options()); assertEquals(HistoryPreviewState.BLOCKED,p.preview.state); reject { manager().createDocumentIntent(p,p.preview.previewId) } }
    @Test fun privatePathsAbsent() { val p=prepared(); val z=unzip(p); assertTrue(z.keys.all { !it.startsWith("/") && !it.contains(temp.root.path) && !it.contains("file://") }); assertFalse(z.values.single().toString(Charsets.UTF_8).contains(temp.root.path)) }
    @Test fun fileUriNotExported() { redacted("$stamp file:///data/user/0/com.tabletdiag/private", "file://", "/data/user/0") }
    @Test fun safSaveRequiresContentDocument() { val s=source().substringAfter("fun saveToSaf(").substringBefore("fun shareSavedDocument("); assertTrue(s.contains("uri.scheme==\"content\" && android.provider.DocumentsContract.isDocumentUri(context,uri)")); assertTrue(s.indexOf("approved(p,approvedPreviewId)") in 0 until s.indexOf("openOutputStream")) }
    @Test fun safShareRequiresContentAndExactBytes() { val s=source().substringAfter("fun shareSavedDocument("); assertTrue(s.contains("uri.scheme==\"content\" && android.provider.DocumentsContract.isDocumentUri(context,uri)")); assertTrue(s.contains("MessageDigest.isEqual(expected,actual)")); assertTrue(s.contains("FLAG_GRANT_READ_URI_PERMISSION")); assertFalse(s.contains("FLAG_GRANT_WRITE_URI_PERMISSION")) }
    @Test fun allExportActionsKeepPreviewGuard() { for(n in listOf("copyText","createDocumentIntent","saveToSaf","shareSavedDocument")) { val s=source().substringAfter("fun $n(").substringAfter("{").trimStart(); assertTrue(n,s.startsWith("approved(p,approvedPreviewId)")) } }
}
