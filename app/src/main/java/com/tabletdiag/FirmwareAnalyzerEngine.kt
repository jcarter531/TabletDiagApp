package com.tabletdiag

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.CRC32
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** Offline inspection only. No device I/O, execution, extraction or modification. */
class FirmwareAnalyzerEngine {
    data class AsciiString(val offset:Long,val text:String)
    private fun u(b:ByteArray,i:Int)=b[i].toInt() and 255
    private fun le(b:ByteArray,i:Int,n:Int):Long {
        require(n in 1..8 && i>=0 && i<=b.size-n)
        var v=0L
        for(k in 0 until n) v=v or (u(b,i+k).toLong() shl (8*k))
        require(v>=0) { "Unsigned value exceeds supported range" }
        return v
    }
    private fun read(f:RandomAccessFile,offset:Long,count:Int):ByteArray {
        require(offset>=0 && count>=0 && offset<=f.length() && count.toLong()<=f.length()-offset)
        return ByteArray(count).also { f.seek(offset);f.readFully(it) }
    }
    private fun magic(b:ByteArray,i:Int,vararg m:Int)=i>=0 && i<=b.size-m.size && m.indices.all { u(b,i+it)==m[it] }
    private fun ascii(b:ByteArray,i:Int,s:String)=magic(b,i,*s.map { it.code }.toIntArray())
    private fun crc(b:ByteArray)=CRC32().apply { update(b) }.value
    private fun guid(b:ByteArray,i:Int):UUID {
        val a=ByteBuffer.wrap(b,i,16).order(ByteOrder.LITTLE_ENDIAN)
        val high=((a.int.toLong() and 0xffffffffL) shl 32) or ((a.short.toLong() and 65535) shl 16) or (a.short.toLong() and 65535)
        a.order(ByteOrder.BIG_ENDIAN)
        return UUID(high,a.long)
    }
    fun partitions(file:File,blockSize:Int=512):MemoryPartitionTable? = RandomAccessFile(file,"r").use { f ->
        require(blockSize in 512..65536 && (blockSize and (blockSize-1))==0)
        val capacity=f.length()
        if(capacity<blockSize) return@use null
        val mbr=read(f,0,512)
        if(!magic(mbr,510,0x55,0xaa)) return@use null
        val protective=(0..3).any { u(mbr,446+it*16+4)==0xee }
        if(protective) {
            require(capacity%blockSize==0L && capacity/blockSize>=3)
            val blocks=capacity/blockSize
            val h=read(f,blockSize.toLong(),blockSize)
            require(ascii(h,0,"EFI PART"))
            require(le(h,8,4)==0x10000L && le(h,20,4)==0L)
            val size=le(h,12,4);require(size in 92L..blockSize.toLong())
            val header=h.copyOf(size.toInt());val expected=le(header,16,4)
            header.fill(0,16,20);require(crc(header)==expected)
            require(le(h,24,8)==1L && le(h,32,8)==blocks-1)
            val first=le(h,40,8);val last=le(h,48,8)
            require(first>=2 && last>=first && last<blocks-1)
            val start=le(h,72,8);val count=le(h,80,4);val stride=le(h,84,4)
            require(count in 1L..4096L && stride in 128L..4096L && stride%128==0L)
            val bytes=count*stride
            require(start in 2 until first && bytes<= (first-start)*blockSize)
            val table=read(f,start*blockSize,bytes.toInt())
            require(crc(table)==le(h,88,4))
            val entries=(0 until count.toInt()).mapNotNull { index ->
                val p=index*stride.toInt();val type=guid(table,p)
                if(type==UUID(0,0)) null else {
                    val a=le(table,p+32,8);val z=le(table,p+40,8)
                    require(a in first..last && z in a..last)
                    val name=String(table,p+56,72,Charsets.UTF_16LE).substringBefore('\u0000').filterNot { it.isISOControl() }
                    MemoryPartitionEntry(PartitionScheme.GPT,index+1,a,z,blockSize,name,type,guid(table,p+16))
                }
            }
            // Primary header and entry CRCs checked; backup GPT not independently validated.
            val sorted=entries.sortedBy { it.byteOffset }
            require(sorted.zipWithNext().all { (a,b)->a.byteOffset+a.byteLength<=b.byteOffset })
            require(entries.map { it.gptUniqueId }.distinct().size==entries.size)
            MemoryPartitionTable(PartitionScheme.GPT,capacity,entries,false)
        } else {
            val entries=(0..3).mapNotNull { i ->
                val p=446+i*16;val type=u(mbr,p+4);val start=le(mbr,p+8,4);val count=le(mbr,p+12,4)
                require(u(mbr,p) in listOf(0,128))
                if(type==0) { require(start==0L && count==0L);null }
                else { require(start>0 && count>0 && start<capacity/blockSize && count<=capacity/blockSize-start)
                    MemoryPartitionEntry(PartitionScheme.MBR,i+1,start,start+count-1,blockSize,mbrType=type) }
            }
            val sorted=entries.sortedBy { it.byteOffset }
            require(sorted.zipWithNext().all { (a,b)->a.byteOffset+a.byteLength<=b.byteOffset })
            // Primary entries only; no EBR traversal.
            MemoryPartitionTable(PartitionScheme.MBR,capacity,entries,false)
        }
    }
    fun signatures(file:File,maxScanBytes:Long=64L*1024*1024,maxHits:Int=4096):List<FirmwareSignature> = RandomAccessFile(file,"r").use { f ->
        require(maxScanBytes in 1L..(256L*1024*1024) && maxHits in 1..4096)
        val size=f.length();val out=mutableListOf<FirmwareSignature>()
        if(size==0L) return@use out
        val h=read(f,0,minOf(size,2048L).toInt())
        fun add(format:FirmwareFormat,offset:Long) { if(out.size<maxHits) out.add(FirmwareSignature(format,offset)) }
        if(ascii(h,0,"ANDROID!")) add(FirmwareFormat.ANDROID_BOOT,0)
        if(magic(h,0,0x3a,0xff,0x26,0xed)) add(FirmwareFormat.ANDROID_SPARSE,0)
        if(magic(h,0,0x7f,0x45,0x4c,0x46)) add(FirmwareFormat.ELF,0)
        if(magic(h,1080,0x53,0xef)) add(FirmwareFormat.EXT,0)
        if(magic(h,0,0x50,0x4b,3,4)||magic(h,0,0x50,0x4b,5,6)) add(FirmwareFormat.ZIP,0)
        val limit=minOf(size,maxScanBytes);var pos=0L
        while(pos<limit && out.size<maxHits) {
            val step=minOf(65536L,limit-pos).toInt()
            val b=read(f,pos,minOf(step.toLong()+7,limit-pos).toInt())
            for(i in 0 until step) {
                if(out.size>=maxHits) break
                when {
                    magic(b,i,137,80,78,71,13,10,26,10) -> add(FirmwareFormat.PNG,pos+i)
                    magic(b,i,255,216,255) -> add(FirmwareFormat.JPEG,pos+i)
                    magic(b,i,66,77) -> add(FirmwareFormat.BMP,pos+i)
                }
            }
            pos+=step
        }
        if(out.isEmpty()) add(FirmwareFormat.RAW_BINARY,0)
        out.toList()
    }
    fun strings(file:File,minLength:Int=4,maxScanBytes:Long=16L*1024*1024,maxResults:Int=4096):List<AsciiString> = RandomAccessFile(file,"r").use { f ->
        require(minLength in 4..256 && maxScanBytes in 1L..(256L*1024*1024) && maxResults in 1..4096)
        val result=mutableListOf<AsciiString>();val s=StringBuilder();var start=0L;var pos=0L
        val limit=minOf(f.length(),maxScanBytes)
        fun flush() { if(s.length>=minLength && result.size<maxResults) result.add(AsciiString(start,s.toString()));s.setLength(0) }
        while(pos<limit && result.size<maxResults) {
            val b=read(f,pos,minOf(65536L,limit-pos).toInt())
            for(i in b.indices) {
                if(result.size>=maxResults) break
                val n=u(b,i)
                if(n in 32..126) {
                    if(s.isEmpty()) start=pos+i
                    s.append(n.toChar());if(s.length==4096) flush()
                } else flush()
            }
            pos+=b.size
        }
        flush();result.toList()
    }
    fun page(file:File,offset:Long,pageBytes:Int=4096,bytesPerRow:Int=16):HexViewerSlice = RandomAccessFile(file,"r").use { f ->
        require(pageBytes in 1..65536 && offset in 0..f.length())
        HexViewerSlice(offset,f.length(),read(f,offset,minOf(pageBytes.toLong(),f.length()-offset).toInt()),bytesPerRow)
    }
    fun checksum(file:File):Sha256ChecksumRecord {
        val md=MessageDigest.getInstance("SHA-256");var total=0L
        val expected=file.length()
        file.inputStream().use { input ->
            val b=ByteArray(65536)
            while(true) { val n=input.read(b);if(n<0) break;check(n>0 && n.toLong()<=expected-total){"File changed during checksum"};md.update(b,0,n);total+=n }
        }
        check(total==expected && file.length()==expected){"File size changed during checksum"}
        return Sha256ChecksumRecord(md.digest().joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) },total,Instant.now())
    }
}
