package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class WriteGateTest {
  @Test fun armedTarget(){WriteGate.arm("A");try{assertTrue(WriteGate.allowed("A",true));assertFalse(WriteGate.allowed("B",true))}finally{WriteGate.disarm()}}
  @Test fun disconnect(){WriteGate.arm("A");assertFalse(WriteGate.allowed("A",false));assertFalse(WriteGate.allowed("A",true))}
}
