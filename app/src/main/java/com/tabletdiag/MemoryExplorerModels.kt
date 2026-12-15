package com.tabletdiag

import java.time.Instant
import java.util.UUID
import java.util.Locale

/** Explorer models describe observations only; they grant no hardware access. */
enum class MemoryExplorerMode { READ_ONLY }
enum class MemorySource { USB_MASS_STORAGE, ADB, FASTBOOT, UART, LOCAL_BLOCK_DEVICE, IMPORTED_IMAGE }
enum class MemoryAccessState { NO_TARGET, PERMISSION_REQUIRED, UNSUPPORTED, READ_AVAILABLE, DISCONNECTED }
enum class PartitionScheme { GPT, MBR }
enum class FirmwareFormat { RAW_BINARY, ANDROID_BOOT, ANDROID_SPARSE, ELF, EXT, ZIP, PNG, JPEG, BMP }
enum class SignatureConfidence { CANDIDATE, STRUCTURE_VALIDATED }
enum class DumpKind { FIRMWARE, MEMORY }
enum class DumpStatus { PENDING, CAPTURING, COMPLETE, INTERRUPTED, FAILED, CANCELLED }
enum class DumpVerification { NOT_VERIFIED, VERIFIED, MISMATCH }

data class MemoryExplorerState(
    val mode:MemoryExplorerMode=MemoryExplorerMode.READ_ONLY,
    val access:MemoryAccessState=MemoryAccessState.NO_TARGET,
    val source:MemorySource?=null,
    val target:CommandTargetBinding?=null
) {
    init {
        if(access==MemoryAccessState.READ_AVAILABLE) {
            require(source!=null)
            require(source==MemorySource.IMPORTED_IMAGE || target!=null)
        }
        if(source==MemorySource.IMPORTED_IMAGE) require(target==null)
    }
}

data class MemoryRegionDescriptor(
    val name:String,
    val offset:Long,
    val length:Long,
    val source:MemorySource,
    val logicalBlockSize:Int?=null
) {
    init {
        require(name.isNotBlank() && name.length<=256 && name.none { it.isISOControl() })
        require(offset>=0 && length>0 && offset<=Long.MAX_VALUE-length)
        require(logicalBlockSize==null || (logicalBlockSize in 512..65536 &&
            logicalBlockSize and (logicalBlockSize-1)==0 &&
            offset%logicalBlockSize==0L && length%logicalBlockSize==0L))
    }
    val endExclusive:Long get()=offset+length
}

data class MemoryPartitionEntry(
    val scheme:PartitionScheme,
    val index:Int,
    val firstLba:Long,
    val lastLba:Long,
    val logicalBlockSize:Int,
    val name:String="",
    val gptType:UUID?=null,
    val gptUniqueId:UUID?=null,
    val mbrType:Int?=null
) {
    init {
        require(index>=1 && firstLba>=0 && lastLba>=firstLba)
        require(logicalBlockSize in 512..65536 && logicalBlockSize and (logicalBlockSize-1)==0)
        require(lastLba<Long.MAX_VALUE/logicalBlockSize)
        require(name.length<=256 && name.none { it.isISOControl() })
        when(scheme) {
            PartitionScheme.GPT -> require(gptType!=null && gptUniqueId!=null && mbrType==null &&
                gptType!=UUID(0,0) && gptUniqueId!=UUID(0,0))
            PartitionScheme.MBR -> require(mbrType!=null && mbrType in 1..255 && gptType==null && gptUniqueId==null)
        }
    }
    val byteOffset:Long get()=firstLba*logicalBlockSize
    val byteLength:Long get()=(lastLba-firstLba+1)*logicalBlockSize
}

data class MemoryPartitionTable(
    val scheme:PartitionScheme,
    val capacityBytes:Long,
    val entries:List<MemoryPartitionEntry>,
    val structureValidated:Boolean=false
) {
    init {
        require(capacityBytes>0 && entries.size<=4096)
        require(entries.all { it.scheme==scheme && it.byteOffset<=capacityBytes &&
            it.byteLength<=capacityBytes-it.byteOffset })
        require(entries.map { it.index }.distinct().size==entries.size)
        // MBR extended containers may legitimately overlap logical partitions.
        if(structureValidated && scheme==PartitionScheme.GPT) {
            val sorted=entries.sortedBy { it.byteOffset }
            require(sorted.zipWithNext().all { (a,b)->a.byteOffset+a.byteLength<=b.byteOffset })
            require(entries.map { it.gptUniqueId }.distinct().size==entries.size)
        }
    }
}

/** A magic match is not proof of a valid container or an extractable asset. */
data class FirmwareSignature(
    val format:FirmwareFormat,
    val offset:Long,
    val confidence:SignatureConfidence=SignatureConfidence.CANDIDATE,
    val length:Long?=null
) {
    init {
        require(offset>=0)
        require(length==null || (length>0 && offset<=Long.MAX_VALUE-length))
        if(format==FirmwareFormat.RAW_BINARY) require(offset==0L && confidence==SignatureConfidence.CANDIDATE)
    }
}

data class Sha256ChecksumRecord(
    val digest:String,
    val byteCount:Long,
    val calculatedAtUtc:Instant
) {
    init { require(digest.matches(Regex("[0-9a-fA-F]{64}")) && byteCount>=0) }
    fun matches(other:Sha256ChecksumRecord):Boolean =
        byteCount==other.byteCount && digest.equals(other.digest,ignoreCase=true)
}

/** Verification is derived from capture state and independent checksum records.
 * It is never a caller-supplied success flag. Storage must still verify the
 * actual file before constructing these records. */
data class MemoryDumpRecord(
    val id:UUID,
    val deviceFolder:String,
    val sessionId:UUID,
    val kind:DumpKind,
    val region:MemoryRegionDescriptor,
    val startedAtUtc:Instant,
    val status:DumpStatus=DumpStatus.PENDING,
    val capturedBytes:Long=0,
    val endedAtUtc:Instant?=null,
    val captureChecksum:Sha256ChecksumRecord?=null,
    val readbackChecksum:Sha256ChecksumRecord?=null
) {
    init {
        require(deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(capturedBytes in 0..region.length)
        val terminal=status in setOf(DumpStatus.COMPLETE,DumpStatus.INTERRUPTED,DumpStatus.FAILED,DumpStatus.CANCELLED)
        require(terminal==(endedAtUtc!=null))
        require(endedAtUtc==null || !endedAtUtc.isBefore(startedAtUtc))
        if(status==DumpStatus.PENDING) require(capturedBytes==0L)
        if(status==DumpStatus.COMPLETE) require(capturedBytes==region.length)
        require(captureChecksum==null || (captureChecksum.byteCount==capturedBytes &&
            !captureChecksum.calculatedAtUtc.isBefore(startedAtUtc)))
        require(readbackChecksum==null || (status==DumpStatus.COMPLETE && captureChecksum!=null &&
            !readbackChecksum.calculatedAtUtc.isBefore(requireNotNull(endedAtUtc)) &&
            !readbackChecksum.calculatedAtUtc.isBefore(captureChecksum.calculatedAtUtc)))
    }
    val verification:DumpVerification get() {
        if(status!=DumpStatus.COMPLETE || capturedBytes!=region.length) return DumpVerification.NOT_VERIFIED
        val original=captureChecksum ?: return DumpVerification.NOT_VERIFIED
        val readback=readbackChecksum ?: return DumpVerification.NOT_VERIFIED
        return if(original.matches(readback)) DumpVerification.VERIFIED else DumpVerification.MISMATCH
    }
}

data class HexViewerRow(val offset:Long,val hex:String,val ascii:String)

class HexViewerSlice(val offset:Long,val totalBytes:Long,bytes:ByteArray,val bytesPerRow:Int=16) {
    private val payload=bytes.copyOf()
    init {
        require(totalBytes>=0 && offset in 0..totalBytes)
        require(payload.size<=65536 && payload.size.toLong()<=totalBytes-offset)
        require(bytesPerRow in setOf(8,16,32))
        require(payload.isNotEmpty() || offset==totalBytes)
    }
    val byteCount:Int get()=payload.size
    val nextOffset:Long? get()=(offset+payload.size).takeIf { it<totalBytes }
    fun bytes():ByteArray=payload.copyOf()
    fun rows():List<HexViewerRow> = payload.asList().chunked(bytesPerRow).mapIndexed { i,row ->
        HexViewerRow(offset+i.toLong()*bytesPerRow,
            row.joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) },
            row.joinToString("") { val n=it.toInt() and 255; if(n in 32..126) n.toChar().toString() else "." })
    }
}
