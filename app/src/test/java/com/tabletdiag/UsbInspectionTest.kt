package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
class UsbInspectionTest {
 @Test fun descriptorFallback(){val metadata="VID 1234 PID 5678\nInterface 0\nEP 81";for(query in listOf<()->Int>({-1},{throw IllegalStateException("open failed")},{0})){val result=UsbInspection.describe(metadata,query);assertTrue(result.contains(metadata));assertTrue(result.contains("Descriptor-only"))};assertTrue(UsbInspection.describe(metadata){2}.contains("GET_STATUS available"))}
}
