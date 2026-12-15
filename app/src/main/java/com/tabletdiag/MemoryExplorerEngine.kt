package com.tabletdiag

import java.io.File
import java.io.RandomAccessFile
import java.io.InputStream
import java.util.UUID

/** Read-only coordinator. No hardware transport is enabled by this class. */
class MemoryExplorerEngine(private val storage:DumpStorageManager) {
    private val analyzer=FirmwareAnalyzerEngine()
    companion object { const val MAX_IMPORT_BYTES=512L*1024*1024 }
    data class ImportMetadata(val displayName:String,val declaredSize:Long?)
    data class ImportedFirmware(val file:File,val metadata:ImportMetadata,val actualSize:Long)
    class ImportAccessException(cause:SecurityException):java.io.IOException("Document access denied or revoked; select the document again",cause)
    private fun requireContentUri(uri:android.net.Uri) {
        require(uri.scheme=="content" && !uri.authority.isNullOrBlank()) { "SAF content URI required" }
    }
    fun resolveImportMetadata(resolver:android.content.ContentResolver,uri:android.net.Uri):ImportMetadata {
        requireContentUri(uri)
        try {
            var name="Imported firmware"
            var size:Long?=null
            resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME,android.provider.OpenableColumns.SIZE),null,null,null)?.use { cursor ->
                if(cursor.moveToFirst()) {
                    val n=cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val z=cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if(n>=0 && !cursor.isNull(n)) name=SecurityPolicy.displayName(cursor.getString(n)).take(255).ifBlank { "Imported firmware" }
                    if(z>=0 && !cursor.isNull(z)) size=cursor.getLong(z).takeIf { it>=0 }
                }
            }
            return ImportMetadata(name,size)
        } catch(e:SecurityException) { throw ImportAccessException(e) }
    }
    /** Worker-thread only. Copies into private cache; never opens a hardware transport. */
    fun importFromSaf(context:android.content.Context,uri:android.net.Uri,
                      cancelled:()->Boolean={false},progress:(Long,Long?)->Unit={_,_->}):ImportedFirmware {
        requireContentUri(uri)
        fun checkCancelled() { if(cancelled() || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException("Firmware import cancelled") }
        checkCancelled()
        val resolver=context.contentResolver
        val metadata=resolveImportMetadata(resolver,uri)
        require(metadata.declaredSize==null || metadata.declaredSize<=MAX_IMPORT_BYTES) { "Firmware exceeds 512 MiB limit" }
        checkCancelled()
        val directory=File(context.cacheDir,"firmware-imports")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create import directory" }
        val file=File.createTempFile("firmware-",".img",directory)
        var complete=false
        try {
            var total=0L
            progress(0,metadata.declaredSize)
            checkCancelled()
            val input=resolver.openInputStream(uri) ?: throw java.io.IOException("Document input unavailable")
            input.use { source ->
                file.outputStream().buffered().use { destination ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        checkCancelled()
                        val count=source.read(buffer)
                        if(count<0) break
                        if(count==0) throw java.io.IOException("Document provider returned an empty read")
                        require(count.toLong()<=MAX_IMPORT_BYTES-total) { "Firmware exceeds 512 MiB limit" }
                        checkCancelled()
                        destination.write(buffer,0,count)
                        total+=count
                        progress(total,metadata.declaredSize)
                    }
                }
            }
            checkCancelled()
            require(total>0) { "Firmware image is empty" }
            require(metadata.declaredSize==null || metadata.declaredSize==total) { "Document size changed or import incomplete" }
            check(file.length()==total) { "Imported file length mismatch" }
            complete=true
            return ImportedFirmware(file,metadata,total)
        } catch(e:SecurityException) { throw ImportAccessException(e) }
        finally { if(!complete) file.delete() }
    }
    data class Analysis(val checksum:Sha256ChecksumRecord,val signatures:List<FirmwareSignature>,
                        val partitions:MemoryPartitionTable?,val partitionError:String?)
    fun hardwareState(target:CommandTargetBinding?,connected:Boolean,permission:Boolean):MemoryExplorerState =
        MemoryExplorerState(access=when {
            target==null -> MemoryAccessState.NO_TARGET
            !connected -> MemoryAccessState.DISCONNECTED
            !permission -> MemoryAccessState.PERMISSION_REQUIRED
            else -> MemoryAccessState.UNSUPPORTED
        },target=target)
    fun importedState(file:File):MemoryExplorerState =
        MemoryExplorerState(access=if(file.isFile && file.canRead()) MemoryAccessState.READ_AVAILABLE
            else MemoryAccessState.UNSUPPORTED,source=MemorySource.IMPORTED_IMAGE)
    private fun readable(file:File) { require(file.isFile && file.canRead()) { "Readable local file required" } }
    fun inspect(file:File,blockSize:Int=512):Analysis {
        readable(file)
        val before=analyzer.checksum(file)
        val partitions=try { analyzer.partitions(file,blockSize) to null }
            catch(e:IllegalArgumentException) { null to "Partition structure rejected" }
        val signatures=analyzer.signatures(file)
        check(before.matches(analyzer.checksum(file))) { "Image changed during inspection" }
        return Analysis(before,signatures,partitions.first,partitions.second)
    }
    fun partitions(file:File,blockSize:Int=512):MemoryPartitionTable? {
        readable(file);return analyzer.partitions(file,blockSize)
    }
    fun strings(file:File,minLength:Int=4,maxScanBytes:Long=16L*1024*1024):List<FirmwareAnalyzerEngine.AsciiString> {
        readable(file);return analyzer.strings(file,minLength,maxScanBytes)
    }
    fun page(file:File,offset:Long,pageBytes:Int=4096,bytesPerRow:Int=16):HexViewerSlice {
        readable(file);return analyzer.page(file,offset,pageBytes,bytesPerRow)
    }
    fun checksum(file:File):Sha256ChecksumRecord { readable(file);return analyzer.checksum(file) }
    fun verify(file:File,expected:Sha256ChecksumRecord):DumpVerification =
        if(expected.matches(checksum(file))) DumpVerification.VERIFIED else DumpVerification.MISMATCH
    fun verifyDump(file:File,record:MemoryDumpRecord):DumpVerification {
        if(record.status!=DumpStatus.COMPLETE || record.verification!=DumpVerification.VERIFIED)
            return DumpVerification.NOT_VERIFIED
        return verify(file,requireNotNull(record.captureChecksum))
    }
    /** Explicit local import only. Hardware source adapters are not yet available.
     * The supplied identity labels the destination; it is not proof of image origin. */
    fun captureImported(file:File,identity:DeviceIdentity,session:UUID,kind:DumpKind,
                        region:MemoryRegionDescriptor,cancelled:()->Boolean={false}):DumpStorageManager.Result {
        readable(file)
        require(region.source==MemorySource.IMPORTED_IMAGE)
        RandomAccessFile(file,"r").use { source ->
            require(region.endExclusive<=source.length())
            source.seek(region.offset)
            val input=object:InputStream() {
                override fun read():Int=source.read()
                override fun read(b:ByteArray,off:Int,len:Int):Int=source.read(b,off,len)
            }
            return storage.capture(identity,"imported-image:"+identity.folderName,session,kind,region,input,
                cancelled=cancelled)
        }
    }
}
