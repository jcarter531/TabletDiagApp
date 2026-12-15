package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.UUID

class CommandCenterTest {
    @get:Rule val temp=TemporaryFolder()
    private val engine=CommandCenterEngine()
    private fun command(s:String="getprop", transport:DiscoveryTransport=DiscoveryTransport.ADB)=DiscoveredCommand(s,effect=CommandEffect.READ,transport=transport)
    private fun target(transport:DiscoveryTransport=DiscoveryTransport.ADB)=CommandTargetBinding("Device_A","usb:1",UUID.randomUUID(),transport)
    private fun reject(block:()->Unit) {
        try { block(); fail("Expected rejection") } catch(e:IllegalArgumentException) {}
    }
    private fun state(type:ParameterType,value:String)=engine.validate(CommandParameter("x",type),value).state
    @Test fun searchCaseInsensitive() { assertEquals(listOf(command()),engine.search(listOf(command()),CommandCatalogFilter("GETPROP"))) }
    @Test fun searchMissing() { assertTrue(engine.search(listOf(command()),CommandCatalogFilter("missing")).isEmpty()) }
    @Test fun transportFilter() { assertTrue(engine.search(listOf(command()),CommandCatalogFilter(transport=DiscoveryTransport.FASTBOOT)).isEmpty()) }
    @Test fun effectFilter() { assertTrue(engine.search(listOf(command()),CommandCatalogFilter(effect=CommandEffect.WRITE)).isEmpty()) }
    @Test fun evidenceFilter() { assertTrue(engine.search(listOf(command()),CommandCatalogFilter(evidence=EvidenceTier.DETECTED)).isEmpty()) }
    @Test fun groupPrefix() {
        val c=command().copy(groupPath=listOf("plugin","ota"))
        assertTrue(CommandCatalogFilter(groupPath=listOf("plugin")).matches(c))
        assertEquals(listOf(c),engine.groups(listOf(c))[c.groupPath])
    }
    @Test fun uint8Valid() { assertEquals(CommandInputState.VALID,state(ParameterType.UINT8,"255")) }
    @Test fun uint8Overflow() { assertEquals(CommandInputState.INVALID,state(ParameterType.UINT8,"256")) }
    @Test fun unsignedNegative() { assertEquals(CommandInputState.INVALID,state(ParameterType.UINT16,"-1")) }
    @Test fun signedMinimum() { assertEquals(CommandInputState.VALID,state(ParameterType.INT16,"-32768")) }
    @Test fun signedUnderflow() { assertEquals(CommandInputState.INVALID,state(ParameterType.INT16,"-32769")) }
    @Test fun uint32Maximum() { assertEquals(CommandInputState.VALID,state(ParameterType.UINT32,"4294967295")) }
    @Test fun customBounds() { assertEquals(CommandInputState.INVALID,engine.validate(CommandParameter("x",ParameterType.UINT8,maximum=10),"11").state) }
    @Test fun requiredEmpty() { assertEquals(CommandInputState.EMPTY,state(ParameterType.STRING,"")) }
    @Test fun unknownType() { assertEquals(CommandInputState.UNVERIFIED,state(ParameterType.UNKNOWN,"abc")) }
    @Test fun booleanValidation() { assertEquals(CommandInputState.VALID,state(ParameterType.BOOLEAN,"true"));assertEquals(CommandInputState.INVALID,state(ParameterType.BOOLEAN,"yes")) }
    @Test fun enumValidation() { assertEquals(CommandInputState.INVALID,engine.validate(CommandParameter("x",ParameterType.ENUM,choices=listOf("on")),"off").state) }
    @Test fun injectionRejected() { assertEquals(CommandInputState.INVALID,state(ParameterType.STRING,"x;reset")) }
    @Test fun hexParameter() { assertEquals(CommandInputState.VALID,state(ParameterType.HEX,"AB01"));assertEquals(CommandInputState.INVALID,state(ParameterType.HEX,"ABC")) }
    @Test fun parameterPreview() {
        val p=CommandParameter("x",ParameterType.UINT8)
        val c=command("test <uint8_t>").copy(parameters=listOf(p))
        assertEquals("test 7\n",engine.preview(CommandCenterSelection(c,listOf(CommandParameterInput(p,"7")),lineEnding=CommandLineEnding.LF)).ascii)
    }
    @Test fun invalidPreviewRejected() {
        val p=CommandParameter("x",ParameterType.UINT8)
        reject { engine.preview(CommandCenterSelection(command("test <uint8_t>").copy(parameters=listOf(p)),listOf(CommandParameterInput(p,"999")))) }
    }
    @Test fun asciiHexPreview() { assertEquals("41 0D 0A",CommandPayloadPreview.fromAscii("A",CommandLineEnding.CRLF).hex) }
    @Test fun payloadImmutable() { val p=CommandPayloadPreview.fromAscii("A");p.bytes()[0]=0;assertArrayEquals(byteArrayOf(65),p.bytes()) }
    @Test fun binaryHexRoundTrip() { val b=byteArrayOf(0,127,-1);assertArrayEquals(b,engine.decodeHex(engine.hex(b))) }
    @Test fun malformedHex() { reject { engine.decodeHex("ABC") };reject { engine.decodeHex("ZZ") } }
    @Test fun offlineTargetRejected() { reject { target(DiscoveryTransport.OFFLINE) } }
    @Test fun transportMismatchRejected() { reject { CommandExecutionRequest(target(DiscoveryTransport.FASTBOOT),command(),CommandPayloadPreview.fromAscii("getprop")) } }
    @Test fun sessionBindingChanges() { val t=target();assertNotEquals(t,t.copy(connectionSession=UUID.randomUUID())) }
    @Test fun gateDisarmsOnDisconnect() {
        try { WriteGate.arm("test");assertFalse(WriteGate.allowed("test",false));assertFalse(WriteGate.allowed("test",true)) } finally { WriteGate.disarm() }
    }
    @Test fun confirmationSingleUse() {
        try { WriteGate.arm("test");val token=Confirmation.issue("test","action");assertTrue(Confirmation.consume(token,"test","action"));assertFalse(Confirmation.consume(token,"test","action")) } finally { WriteGate.disarm() }
    }
    @Test fun confirmationWrongTarget() {
        try { WriteGate.arm("test");val token=Confirmation.issue("test","action");assertFalse(Confirmation.consume(token,"other","action")) } finally { WriteGate.disarm() }
    }
    @Test fun confirmationRevokedOnDisarm() {
        try { WriteGate.arm("test");val token=Confirmation.issue("test","action");WriteGate.disarm();assertFalse(Confirmation.consume(token,"test","action")) } finally { WriteGate.disarm() }
    }
    @Test fun policyAllowlist() {
        assertTrue(SecurityPolicy.adbAllowed("getprop"));assertFalse(SecurityPolicy.adbAllowed("reboot"))
        assertTrue(SecurityPolicy.fastbootAllowed("getvar:product"));assertFalse(SecurityPolicy.fastbootAllowed("flash:boot"))
    }
    @Test fun unsupportedTransportNotPolicyApproved() {
        assertFalse(SecurityPolicy.nativeAllowed("serial",listOf("version")))
        assertFalse(SecurityPolicy.nativeAllowed("ble",listOf("version")))
    }
    @Test fun persistentTransferJournal() {
        val j=PersistentLoggingEngine(temp.root,"test-device")
        assertTrue(j.transfer(PersistentLoggingEngine.Direction.TX,byteArrayOf(65),1))
        assertTrue(j.transfer(PersistentLoggingEngine.Direction.RX,byteArrayOf(66),1))
        assertTrue(java.io.File(j.directory,"Raw_TX_RX.bin").length()>0)
    }
}
