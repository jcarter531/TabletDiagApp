package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32

class MemoryExplorerTest {
    @get:Rule val temp=TemporaryFolder()
    private val engine=FirmwareAnalyzerEngine()
    private fun image(bytes:ByteArray):File=temp.newFile().apply { writeBytes(bytes) }
    private fun put(b:ByteArray,p:Int,v:Long,n:Int) { repeat(n){ b[p+it]=(v ushr (8*it)).toByte() } }
    private fun magic(vararg n:Int)=n.map { it.toByte() }.toByteArray()
    private fun crc(b:ByteArray)=CRC32().apply { update(b) }.value
    private fun mbr():ByteArray=ByteArray(512*64).apply {
        this[510]=0x55;this[511]=0xaa.toByte()
        this[450]=0x83.toByte();put(this,454,2,4);put(this,458,8,4)
    }
    private fun fixHeader(b:ByteArray) {
        put(b,528,0,4);put(b,528,crc(b.copyOfRange(512,604)),4)
    }
    private fun fixTable(b:ByteArray) {
        put(b,600,crc(b.copyOfRange(1024,1152)),4);fixHeader(b)
    }
    private fun gpt():ByteArray=mbr().apply {
        this[450]=0xee.toByte();put(this,454,1,4);put(this,458,63,4)
        "EFI PART".toByteArray().copyInto(this,512)
        put(this,520,0x10000,4);put(this,524,92,4)
        put(this,536,1,8);put(this,544,63,8);put(this,552,3,8);put(this,560,61,8)
        put(this,584,2,8);put(this,592,1,4);put(this,596,128,4)
        this[1024]=1;this[1040]=2
        put(this,1056,4,8);put(this,1064,9,8)
        "system".toByteArray(Charsets.UTF_16LE).copyInto(this,1080)
        fixTable(this)
    }
    private fun rejected(block:()->Unit) {
        try { block();fail("Expected invalid input rejection") } catch(e:IllegalArgumentException) { }
    }
    private fun detected(bytes:ByteArray,format:FirmwareFormat,offset:Long=0) {
        assertTrue(engine.signatures(image(bytes)).any { it.format==format && it.offset==offset && it.confidence==SignatureConfidence.CANDIDATE })
    }
    @Test fun mbrPrimary() {
        val t=engine.partitions(image(mbr()))!!
        assertEquals(PartitionScheme.MBR,t.scheme);assertEquals(1,t.entries.size)
        assertEquals(1024L,t.entries[0].byteOffset);assertEquals(4096L,t.entries[0].byteLength)
    }
    @Test fun missingMbrSignature() { assertNull(engine.partitions(image(ByteArray(512)))) }
    @Test fun mbrOutOfCapacity() { rejected { engine.partitions(image(mbr().apply { put(this,458,64,4) })) } }
    @Test fun mbrInvalidBootFlag() { rejected { engine.partitions(image(mbr().apply { this[446]=1 })) } }
    @Test fun mbrOverlap() { rejected { engine.partitions(image(mbr().apply { this[466]=0x83.toByte();put(this,470,3,4);put(this,474,4,4) })) } }
    @Test fun gptPrimary() {
        val t=engine.partitions(image(gpt()))!!
        assertEquals(PartitionScheme.GPT,t.scheme);assertEquals("system",t.entries.single().name)
        assertEquals(2048L,t.entries.single().byteOffset);assertEquals(3072L,t.entries.single().byteLength)
        assertFalse(t.structureValidated)
    }
    @Test fun gptHeaderCrc() { rejected { engine.partitions(image(gpt().apply { this[568]=1 })) } }
    @Test fun gptTableCrc() { rejected { engine.partitions(image(gpt().apply { this[1080]=1 })) } }
    @Test fun gptInvalidHeaderSize() { rejected { engine.partitions(image(gpt().apply { put(this,524,513,4) })) } }
    @Test fun gptPartitionOutsideUsableRange() { rejected { engine.partitions(image(gpt().apply { put(this,1064,62,8);fixTable(this) })) } }
    @Test fun gptUnsignedOverflow() { rejected { engine.partitions(image(gpt().apply { put(this,584,Long.MIN_VALUE,8);fixHeader(this) })) } }
    @Test fun gptExcessiveEntryCount() { rejected { engine.partitions(image(gpt().apply { put(this,592,4097,4);fixHeader(this) })) } }
    @Test fun regionOverflow() { rejected { MemoryRegionDescriptor("bad",Long.MAX_VALUE,1,MemorySource.IMPORTED_IMAGE) } }
    @Test fun partitionOverflow() { rejected { MemoryPartitionEntry(PartitionScheme.MBR,1,1,Long.MAX_VALUE,512,mbrType=131) } }
    @Test fun invalidBlockSize() { rejected { engine.partitions(image(mbr()),513) } }
    @Test fun androidBoot() { detected("ANDROID!".toByteArray(),FirmwareFormat.ANDROID_BOOT) }
    @Test fun androidSparse() { detected(magic(0x3a,0xff,0x26,0xed),FirmwareFormat.ANDROID_SPARSE) }
    @Test fun elf() { detected(magic(0x7f,0x45,0x4c,0x46),FirmwareFormat.ELF) }
    @Test fun ext() { detected(ByteArray(1082).apply { this[1080]=0x53;this[1081]=0xef.toByte() },FirmwareFormat.EXT) }
    @Test fun zip() { detected(magic(0x50,0x4b,3,4),FirmwareFormat.ZIP) }
    @Test fun rawFallback() { detected(magic(1,2,3),FirmwareFormat.RAW_BINARY) }
    @Test fun embeddedPng() { detected(ByteArray(7)+magic(137,80,78,71,13,10,26,10),FirmwareFormat.PNG,7) }
    @Test fun embeddedJpeg() { detected(ByteArray(9)+magic(255,216,255),FirmwareFormat.JPEG,9) }
    @Test fun embeddedBmp() { detected(ByteArray(11)+magic(66,77),FirmwareFormat.BMP,11) }
    @Test fun signatureAcrossChunkBoundary() { detected(ByteArray(65533)+magic(137,80,78,71,13,10,26,10),FirmwareFormat.PNG,65533) }
    @Test fun readableStrings() {
        val s=engine.strings(image(magic(0)+"hello".toByteArray()+magic(0)+"world".toByteArray()))
        assertEquals(listOf("hello","world"),s.map { it.text });assertEquals(listOf(1L,7L),s.map { it.offset })
    }
    @Test fun stringScanBound() { assertTrue(engine.strings(image("abcde".toByteArray()),maxScanBytes=3).isEmpty()) }
    @Test fun pageFormatting() {
        val p=engine.page(image(magic(0,65,255,32)),0,4,8)
        assertEquals("00 41 FF 20",p.rows().single().hex);assertEquals(".A. ",p.rows().single().ascii)
    }
    @Test fun pageNavigation() {
        val f=image(ByteArray(10){it.toByte()});val p=engine.page(f,4,4,8)
        assertEquals(8L,p.nextOffset);assertEquals(4L,p.rows().single().offset)
        assertEquals(2,engine.page(f,8,4).byteCount);assertNull(engine.page(f,10).nextOffset)
    }
    @Test fun pageBounds() { rejected { engine.page(image(ByteArray(4)),Long.MAX_VALUE) } }
}
