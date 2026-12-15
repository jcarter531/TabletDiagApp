package com.tabletdiag

import java.io.File
import java.io.RandomAccessFile
import java.io.InputStream
import java.util.UUID

/** Read-only coordinator. No hardware transport is enabled by this class. */
class MemoryExplorerEngine(private val storage:DumpStorageManager) {
    private val analyzer=FirmwareAnalyzerEngine()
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
