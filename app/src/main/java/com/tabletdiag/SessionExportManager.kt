package com.tabletdiag

import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** Builds only sanitized, bounded snapshots. Never exports original binary files. */
class SessionExportManager(private val history:SessionHistoryEngine) {
    class Prepared internal constructor(val preview:HistoryExportPreview, private val payload:ByteArray) {
        internal fun bytes()=payload.copyOf()
        val byteCount:Int get()=payload.size
    }
    private fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT,it.toInt() and 255) }
    fun prepare(options:HistoryExportOptions):Prepared {
        val entries=mutableListOf<HistoryExportPreviewEntry>()
        val staged=linkedMapOf<String,ByteArray>()
        var total=0L
        fun add(ref:HistorySessionRef,kind:HistoryExportKind,name:String,text:String) {
            val path="Device_"+sha(ref.deviceFolder.toByteArray(Charsets.UTF_8))+"/"+ref.sessionId+"/"+name
            val bytes=text.toByteArray(Charsets.UTF_8)
            require(bytes.size.toLong()<=options.maxBundleBytes-total)
            require(entries.size<2000 && path !in staged)
            total+=bytes.size
            entries.add(HistoryExportPreviewEntry(ref,kind,path,bytes.size.toLong(),sha(bytes)))
            staged[path]=bytes
        }
        val profiles=history.profiles().associateBy { it.deviceFolder }
        val sessions=history.sessions().associateBy { it.ref }
        for(ref in options.sessions.sortedWith(compareBy({it.deviceFolder},{it.sessionId.toString()}))) {
            val s=requireNotNull(sessions[ref]) { "Selected session unavailable" }
            val budget=minOf(16L*1024*1024,options.maxBundleBytes-total).toInt()
            if(options.logKinds.isNotEmpty()) {
                require(budget>0)
                history.sanitizedLogs(ref,options.logKinds,budget).forEach { (name,text) ->
                    require(name in setOf("Complete_Session.txt","Operations.txt","Errors.txt"))
                    add(ref,HistoryExportKind.SANITIZED_LOG,name,text)
                }
            }
            if(options.includeProfiles) profiles[ref.deviceFolder]?.let { p ->
                // Free-form labels, serial fingerprints and firmware strings are omitted.
                add(ref,HistoryExportKind.PROFILE_SUMMARY,"profile.json",JSONObject()
                    .put("kind",p.kind.name).put("vendorId",p.vendorId ?: JSONObject.NULL)
                    .put("productId",p.productId ?: JSONObject.NULL)
                    .put("stableIdentity",p.stableIdentity ?: JSONObject.NULL).toString())
            }
            if(options.includeSessionMetadata) add(ref,HistoryExportKind.SESSION_SUMMARY,"session.json",JSONObject()
                .put("layout",s.layout.name).put("startedUtc",s.startedUtc?.toString() ?: JSONObject.NULL)
                .put("endedUtc",s.endedUtc?.toString() ?: JSONObject.NULL)
                .put("metadataAvailable",s.metadataAvailable).toString())
            if(options.includeDumpManifests) history.dumps(ref).forEach { d ->
                add(ref,HistoryExportKind.DUMP_MANIFEST,"dump-"+d.dumpId+".json",JSONObject()
                    .put("kind",d.kind.name).put("source",d.source.name).put("status",d.status.name)
                    .put("recordedVerification",d.recordedVerification.name)
                    .put("requestedBytes",d.requestedBytes).put("actualBytes",d.actualBytes)
                    .put("offset",d.offset).put("captureSha256",d.captureSha256 ?: JSONObject.NULL)
                    .put("readbackSha256",d.readbackSha256 ?: JSONObject.NULL).toString())
            }
        }
        val preview=HistoryExportPreview(UUID.randomUUID(),Instant.now(),options,entries.toList(),
            listOf("Raw TX/RX bytes","Firmware and memory binaries","Free-form payloads and profile labels","Unstructured diagnostic files"),
            listOf("Hashed device folder aliases and session identifiers remain visible","Dump verification is recorded status, not a fresh binary check"),
            if(entries.isEmpty()) HistoryPreviewState.BLOCKED else HistoryPreviewState.READY)
        val buffer=ByteArrayOutputStream()
        val bounded=object:OutputStream() {
            override fun write(b:Int) { require(buffer.size().toLong()<options.maxBundleBytes);buffer.write(b) }
            override fun write(b:ByteArray,off:Int,len:Int) {
                require(len.toLong()<=options.maxBundleBytes-buffer.size());buffer.write(b,off,len)
            }
        }
        if(options.format==HistoryExportFormat.ZIP) ZipOutputStream(bounded).use { zip ->
            staged.forEach { (name,bytes)->zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry() }
        } else staged.forEach { (name,bytes)->
            bounded.write(("\n--- "+name+" ---\n").toByteArray(Charsets.UTF_8));bounded.write(bytes);bounded.write(10)
        }
        return Prepared(preview,buffer.toByteArray())
    }
    private fun approved(p:Prepared,previewId:UUID) {
        require(p.preview.state==HistoryPreviewState.READY && p.preview.previewId==previewId)
    }
    fun copyText(context:Context,p:Prepared,approvedPreviewId:UUID) {
        approved(p,approvedPreviewId)
        require(p.preview.options.format==HistoryExportFormat.TEXT)
        val bytes=p.bytes();require(bytes.size<=256*1024)
        val clip=ClipData.newPlainText("StudioBox sanitized diagnostics",bytes.toString(Charsets.UTF_8))
        if(android.os.Build.VERSION.SDK_INT>=33) clip.description.extras=android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE",true)
        }
        context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
    }
    fun mimeType(p:Prepared)=if(p.preview.options.format==HistoryExportFormat.ZIP) "application/zip" else "text/plain"
    fun suggestedName(p:Prepared)="StudioBox-diagnostics-"+p.preview.previewId+
        if(p.preview.options.format==HistoryExportFormat.ZIP) ".zip" else ".txt"
    fun createDocumentIntent(p:Prepared,approvedPreviewId:UUID):Intent {
        approved(p,approvedPreviewId)
        return Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mimeType(p)).putExtra(Intent.EXTRA_TITLE,suggestedName(p))
    }
    /** Call only with the URI returned by the user-approved document picker. */
    fun saveToSaf(context:Context,p:Prepared,approvedPreviewId:UUID,uri:Uri) {
        approved(p,approvedPreviewId)
        require(uri.scheme=="content" && android.provider.DocumentsContract.isDocumentUri(context,uri))
        writeVerified(context,p,uri)
    }
    /** Folder picker is an alternative to CreateDocument; no filesystem paths are resolved. */
    fun openDocumentTreeIntent(p:Prepared,approvedPreviewId:UUID):Intent {
        approved(p,approvedPreviewId)
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }
    fun saveToSafTree(context:Context,p:Prepared,approvedPreviewId:UUID,tree:Uri):Uri {
        approved(p,approvedPreviewId)
        require(tree.scheme=="content" && android.provider.DocumentsContract.isTreeUri(tree))
        val resolver=context.contentResolver
        var created:Uri?=null
        try {
            val parent=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,
                android.provider.DocumentsContract.getTreeDocumentId(tree))
            val document=android.provider.DocumentsContract.createDocument(resolver,parent,mimeType(p),suggestedName(p))
                ?: error("Cannot create diagnostic document")
            created=document
            require(document.scheme=="content" && android.provider.DocumentsContract.isDocumentUri(context,document))
            writeVerified(context,p,document)
            return document
        } catch(e:Exception) {
            created?.let { runCatching { android.provider.DocumentsContract.deleteDocument(resolver,it) } }
            if(e is SecurityException) throw java.io.IOException("Export permission denied or revoked")
            throw java.io.IOException("Diagnostic folder export failed")
        }
    }
    private fun writeVerified(context:Context,p:Prepared,uri:Uri) {
        try {
            val expected=p.bytes()
            context.contentResolver.openOutputStream(uri,"wt")?.use { output ->
                var offset=0
                while(offset<expected.size) {
                    val count=minOf(65536,expected.size-offset)
                    output.write(expected,offset,count)
                    offset+=count
                }
                output.flush()
            } ?: error("Document output unavailable")
            verifySaved(context,p,uri)
        } catch(e:SecurityException) {
            throw java.io.IOException("Export permission denied or revoked")
        } catch(e:Exception) {
            throw java.io.IOException("Diagnostic export could not be written and verified")
        }
    }
    private fun verifySaved(context:Context,p:Prepared,uri:Uri) {
        val expected=p.bytes()
        val digest=MessageDigest.getInstance("SHA-256")
        var total=0
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer=ByteArray(65536)
            while(true) {
                val count=input.read(buffer)
                if(count<0) break
                require(count>0 && count<=expected.size-total) { "Saved document length mismatch" }
                digest.update(buffer,0,count)
                total+=count
            }
        } ?: error("Document unavailable")
        require(total==expected.size && MessageDigest.isEqual(digest.digest(),
            MessageDigest.getInstance("SHA-256").digest(expected))) { "Saved document differs from approved preview" }
    }
    /** Share through a user-selected SAF document containing this exact snapshot.
     * No FileProvider manifest change, file:// URI or persistent grant is needed.
     * Provider must support temporary read grants. */
    fun shareSavedDocument(context:Context,p:Prepared,approvedPreviewId:UUID,uri:Uri):Intent {
        approved(p,approvedPreviewId)
        require(uri.scheme=="content" && android.provider.DocumentsContract.isDocumentUri(context,uri))
        val expected=p.bytes()
        val actual=context.contentResolver.openInputStream(uri)?.use { input ->
            val out=ByteArrayOutputStream()
            val b=ByteArray(8192)
            while(true) {
                val n=input.read(b);if(n<0) break
                require(n>0 && n<=expected.size-out.size());out.write(b,0,n)
            }
            out.toByteArray()
        } ?: error("Document unavailable")
        require(MessageDigest.isEqual(expected,actual)) { "Saved document differs from approved preview" }
        val send=Intent(Intent.ACTION_SEND).setType(mimeType(p)).putExtra(Intent.EXTRA_STREAM,uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData=ClipData.newUri(context.contentResolver,"StudioBox diagnostics",uri)
        return Intent.createChooser(send,"Share sanitized diagnostics")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
