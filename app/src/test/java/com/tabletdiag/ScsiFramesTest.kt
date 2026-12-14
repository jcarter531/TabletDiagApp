package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class ScsiFramesTest {
  @Test fun readWrite(){assertEquals(0x28,ScsiFrames.rw(1,1,false)[0].toInt());assertEquals(0x2a,ScsiFrames.rw(1,1,true)[0].toInt());assertEquals(31,ScsiFrames.cbw(1,512,true,ScsiFrames.rw(1,1,false)).size)}
  @Test(expected=IllegalArgumentException::class) fun overflow(){ScsiFrames.rw(0xffffffffL,2,true)}
  @Test(expected=IllegalStateException::class) fun badStatus(){ScsiFrames.csw(ByteArray(13),1)}
}
