package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class ConfirmationTest {
  @Test fun replay(){WriteGate.arm("A");try{val token=Confirmation.issue("A","boot");assertTrue(Confirmation.consume(token,"A","boot"));assertFalse(Confirmation.consume(token,"A","boot"))}finally{WriteGate.disarm()}}
  @Test fun frames(){assertArrayEquals("boot".toByteArray(),FastbootFrame.command("boot"));assertArrayEquals("oem unlock".toByteArray(),FastbootFrame.command("oem unlock"));assertEquals("DATA" to "00000010",FastbootFrame.parse("DATA00000010".toByteArray()));assertEquals("OKAY" to "",FastbootFrame.parse("OKAY".toByteArray()));assertEquals("FAIL" to "locked",FastbootFrame.parse("FAILlocked".toByteArray()))}
  @Test fun control(){assertTrue(FastbootFrame.control(64,1,0,0,16));assertFalse(FastbootFrame.control(128,1,0,0,16));assertFalse(FastbootFrame.control(64,256,0,0,16))}
  @Test(expected=IllegalArgumentException::class) fun injection(){FastbootFrame.command("oem unlock;id")}
}
