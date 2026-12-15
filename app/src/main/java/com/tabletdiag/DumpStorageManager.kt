package com.tabletdiag

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

/** Storage only: never opens hardware or grants flash access. */
class DumpStorageManager(private val root:File,private val maxBytes:Long=512L*1024*1024) {
    init { require(maxBytes>0) }
    data class Result(val record:MemoryDumpRecord,val binary:File,val metadata:File,val checksum:File?)
    private fun atomic(file:File,text:String) {
        val tmp=File.createTempFile(".manifest-", ".tmp",file.parentFile!!)
        try {
            FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8));it.fd.sync() }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    private fun manifest(r:MemoryDumpRecord,binary:File):String {
        fun checksum(c:Sha256ChecksumRecord?):Any=c?.let {
            JSONObject().put("sha256",it.digest).put("byteCount",it.byteCount).put("calculatedAtUtc",it.calculatedAtUtc.toString())
        } ?: JSONObject.NULL
        return JSONObject().put("schemaVersion",1).put("dumpId",r.id.toString())
            .put("deviceFolder",r.deviceFolder).put("sessionId",r.sessionId.toString())
            .put("kind",r.kind.name).put("source",r.region.source.name).put("region",r.region.name)
            .put("offset",r.region.offset).put("requestedBytes",r.region.length).put("actualBytes",r.capturedBytes)
            .put("startedAtUtc",r.startedAtUtc.toString()).put("endedAtUtc",r.endedAtUtc?.toString() ?: JSONObject.NULL)
            .put("status",r.status.name).put("verification",r.verification.name).put("binary",binary.name)
            .put("captureChecksum",checksum(r.captureChecksum)).put("readbackChecksum",checksum(r.readbackChecksum)).toString()
    }
    /** Caller owns the stream, positions it at region.offset, enforces transport
     * deadlines and supplies actual authorization/connection checks. Raw dumps
     * may contain secrets; root must be private app storage. */
    fun capture(identity:DeviceIdentity,authorizationIdentity:String,session:UUID,kind:DumpKind,
                region:MemoryRegionDescriptor,input:InputStream,
                target:CommandTargetBinding?=null,stillValid:()->Boolean={false},
                cancelled:()->Boolean={false}):Result {
        require(region.length<=maxBytes && authorizationIdentity.isNotBlank())
        if(region.source==MemorySource.IMPORTED_IMAGE) require(target==null)
        else {
            require(target!=null && target.deviceFolder==identity.folderName &&
                target.authorizationIdentity==authorizationIdentity && target.connectionSession==session)
            require(stillValid()) { "Source authorization or connection unavailable" }
        }
        val journal=PersistentLoggingEngine(root,authorizationIdentity,session,identity=identity)
        check(journal.operation("Binary dump capture requested; raw bytes stored separately"))
        val dir=if(kind==DumpKind.FIRMWARE) journal.firmwareDumps else journal.memoryDumps
        val base=File(root,"hardware-logs").canonicalFile
        check(dir.canonicalFile==dir.absoluteFile && dir.canonicalFile.toPath().startsWith(base.toPath()))
        val id=UUID.randomUUID()
        val partial=File(dir,id.toString()+".partial")
        val final=File(dir,id.toString()+".bin")
        val metadata=File(dir,id.toString()+"_metadata.json")
        val sidecar=File(dir,id.toString()+".sha256")
        val started=Instant.now()
        var record=MemoryDumpRecord(id,identity.folderName,session,kind,region,started,DumpStatus.CAPTURING)
        atomic(metadata,manifest(record,partial))
        check(partial.createNewFile())
        val md=MessageDigest.getInstance("SHA-256")
        var count=0L
        var status=DumpStatus.INTERRUPTED
        fun active()=region.source==MemorySource.IMPORTED_IMAGE || stillValid()
        try {
            FileOutputStream(partial).use { out ->
                val buffer=ByteArray(65536)
                while(count<region.length) {
                    if(cancelled()) { status=DumpStatus.CANCELLED;break }
                    if(!active()) break
                    val requested=minOf(buffer.size.toLong(),region.length-count).toInt()
                    val n=input.read(buffer,0,requested)
                    if(n<0) break
                    if(n==0 || n>requested) throw IOException("Invalid source read count")
                    out.write(buffer,0,n);md.update(buffer,0,n);count+=n
                }
                out.fd.sync()
            }
            status=when {
                cancelled() -> DumpStatus.CANCELLED
                !active() -> DumpStatus.INTERRUPTED
                count==region.length -> DumpStatus.COMPLETE
                else -> status
            }
        } catch(e:Exception) {
            status=if(e is java.util.concurrent.CancellationException || e is InterruptedException) DumpStatus.CANCELLED else DumpStatus.FAILED
            if(e is InterruptedException) Thread.currentThread().interrupt()
            journal.error("Binary dump capture failed: "+e.javaClass.simpleName)
        }
        val ended=maxOf(started,Instant.now())
        val captured=if(partial.length()==count) Sha256ChecksumRecord(md.digest().joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) },count,ended) else null
        if(captured==null) status=DumpStatus.FAILED
        count=partial.length().coerceIn(0,region.length)
        record=record.copy(status=status,capturedBytes=count,endedAtUtc=ended,captureChecksum=captured)
        var binary=partial
        var checksumFile:File?=null
        if(status==DumpStatus.COMPLETE) {
            try {
                val reread=FirmwareAnalyzerEngine().checksum(partial)
                record=record.copy(readbackChecksum=reread.copy(calculatedAtUtc=maxOf(ended,reread.calculatedAtUtc)))
                if(record.verification==DumpVerification.VERIFIED) {
                    Files.move(partial.toPath(),final.toPath(),StandardCopyOption.ATOMIC_MOVE)
                    binary=final
                    atomic(sidecar,reread.digest+"  "+final.name+"\n")
                    checksumFile=sidecar
                }
            } catch(e:Exception) {
                record=record.copy(status=DumpStatus.FAILED,readbackChecksum=null)
                sidecar.delete()
                journal.error("Binary dump verification or publication failed: "+e.javaClass.simpleName)
            }
        }
        // Metadata is the commit marker: a crash before publication leaves CAPTURING,
        // never VERIFIED, even if the binary or checksum already exists.
        atomic(metadata,manifest(record,binary))
        journal.operation("Binary dump status="+record.status.name+" verification="+record.verification.name+" bytes="+record.capturedBytes)
        return Result(record,binary,metadata,checksumFile)
    }
}
