package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.util.UUID

class UniversalCommandDiscoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = CommandDiscoveryEngine()
    private val session = UUID.randomUUID()
    private val now = Instant.parse("2026-12-14T12:00:00Z")
    private fun cmd(s:String="getprop", effect:CommandEffect=CommandEffect.READ, transport:DiscoveryTransport=DiscoveryTransport.ADB) =
        DiscoveredCommand(s,effect=effect,transport=transport)
    private fun rejects(block:()->Unit) {
        var rejected=false
        try { block() } catch(e:IllegalArgumentException) { rejected=true }
        assertTrue("Expected validation rejection",rejected)
    }
    private class Fake(override val transport:DiscoveryTransport=DiscoveryTransport.ADB):CommandDiscoveryEngine.ReadOnlyTransport {
        var online=true
        var permission=true
        var calls=0
        var last=""
        var reply=byteArrayOf(65)
        var complete=true
        var action:()->Unit={}
        override fun connected()=online
        override fun authorized()=permission
        override fun query(command:String,deadlineNanos:Long,maxBytes:Int,cancelled:()->Boolean):CommandDiscoveryEngine.ProbeResult {
            calls++; last=command; action()
            return CommandDiscoveryEngine.ProbeResult(reply,complete)
        }
    }
    @Test fun malformedUsageRejected() {
        assertTrue(engine.parseUsage("Usage: reset; erase",session,DiscoveryTransport.USB_SERIAL).isEmpty())
    }
    @Test fun oversizedProtocolPackRejected() {
        rejects { engine.parseKnowledge(" ".repeat(262145)) }
    }
    @Test fun unknownCommandsStayUnknown() {
        val c=engine.parseUsage("Usage: custom mystery",session,DiscoveryTransport.USB_SERIAL).single()
        assertEquals(CommandEffect.UNKNOWN,c.effect)
        assertEquals(EvidenceTier.DETECTED,c.evidence.single().tier)
    }
    @Test fun nestedCommandGroups() {
        val c=engine.parseUsage("Usage: plugin ota info",session,DiscoveryTransport.USB_SERIAL).single()
        assertEquals(listOf("plugin","ota"),c.groupPath)
        val child=CommandGroup("ota",listOf("plugin","ota"),listOf(c))
        assertEquals(child,CommandGroup("plugin",listOf("plugin"),subgroups=listOf(child)).subgroups.single())
    }
    @Test fun invalidGroupHierarchy() {
        rejects { CommandGroup("outer",listOf("outer"),subgroups=listOf(CommandGroup("inner",listOf("inner")))) }
    }
    @Test fun unsignedParameterParsing() {
        val p=engine.parseUsage("Usage: custom test <uint8_t>",session,DiscoveryTransport.USB_SERIAL).single().parameters.single()
        assertEquals(ParameterType.UINT8,p.type); assertEquals(255L,p.maximum!!)
    }
    @Test fun signedParameterParsing() {
        val p=engine.parseUsage("Usage: custom test <int16_t>",session,DiscoveryTransport.USB_SERIAL).single().parameters.single()
        assertEquals(ParameterType.INT16,p.type); assertEquals(-32768L,p.minimum!!)
    }
    @Test fun multipleParameters() {
        val p=engine.parseUsage("Usage: custom test <string> <bool> <hex>",session,DiscoveryTransport.USB_SERIAL).single().parameters
        assertEquals(listOf(ParameterType.STRING,ParameterType.BOOLEAN,ParameterType.HEX),p.map{it.type})
    }
    @Test fun unknownParameterType() {
        assertEquals(ParameterType.UNKNOWN,engine.parseUsage("Usage: custom test <opaque>",session,DiscoveryTransport.USB_SERIAL).single().parameters.single().type)
    }
    @Test fun invalidNumericBounds() {
        rejects { CommandParameter("x",ParameterType.UINT8,maximum=256) }
    }
    @Test fun asciiHexRoundTrip() {
        val text="help\n"
        assertEquals("68 65 6C 70 0A",engine.asciiToHex(text))
        assertEquals(text,engine.hexToAscii(engine.asciiToHex(text)))
    }
    @Test fun invalidHexRejected() {
        rejects { engine.hexToAscii("GG") }; rejects { engine.hexToAscii("A") }
    }
    @Test fun nonAsciiRejected() {
        rejects { engine.asciiToHex("\u00e9") }; rejects { engine.hexToAscii("FF") }
    }
    @Test fun readOnlyAdbProbe() {
        val f=Fake()
        assertEquals(1,engine.probe(f,listOf(cmd())).size); assertEquals("getprop",f.last)
    }
    @Test fun fastbootPolicyMapping() {
        val f=Fake(DiscoveryTransport.FASTBOOT)
        assertEquals(1,engine.probe(f,listOf(cmd("getvar product",transport=DiscoveryTransport.FASTBOOT))).size)
        assertEquals("getvar:product",f.last)
    }
    @Test fun undocumentedPolicyDenied() {
        val f=Fake()
        assertTrue(engine.probe(f,listOf(cmd("ls /system/bin"))).isEmpty()); assertEquals(0,f.calls)
    }
    @Test fun writeAndUnknownBlocked() {
        val f=Fake()
        engine.probe(f,listOf(cmd(effect=CommandEffect.WRITE),cmd(effect=CommandEffect.UNKNOWN)))
        assertEquals(0,f.calls)
    }
    @Test fun serialAutoProbeBlocked() {
        val f=Fake(DiscoveryTransport.USB_SERIAL)
        engine.probe(f,listOf(cmd("help",transport=DiscoveryTransport.USB_SERIAL)))
        assertEquals(0,f.calls)
    }
    @Test fun authorizationFailureStops() {
        val f=Fake(); f.permission=false
        assertTrue(engine.probe(f,listOf(cmd())).isEmpty()); assertEquals(0,f.calls)
    }
    @Test fun authorizationRevocationStops() {
        val f=Fake(); f.action={f.permission=false}
        assertTrue(engine.probe(f,listOf(cmd(),cmd())).isEmpty()); assertEquals(1,f.calls)
    }
    @Test fun disconnectStops() {
        val f=Fake(); f.action={f.online=false}
        assertTrue(engine.probe(f,listOf(cmd(),cmd())).isEmpty()); assertEquals(1,f.calls)
    }
    @Test fun cancellationBeforeProbe() {
        val f=Fake()
        assertTrue(engine.probe(f,listOf(cmd()),cancelled={true}).isEmpty()); assertEquals(0,f.calls)
    }
    @Test fun cancellationDuringProbe() {
        val f=Fake(); var cancel=false; f.action={cancel=true}
        assertTrue(engine.probe(f,listOf(cmd(),cmd()),cancelled={cancel}).isEmpty()); assertEquals(1,f.calls)
    }
    @Test fun timeoutDiscardsLateResponse() {
        val f=Fake(); f.action={Thread.sleep(30)}
        assertTrue(engine.probe(f,listOf(cmd()),DiscoveryLimits(probeTimeoutMillis=5)).isEmpty())
    }
    @Test fun oversizedResponseStops() {
        val f=Fake(); f.reply=ByteArray(9)
        assertTrue(engine.probe(f,listOf(cmd(),cmd()),DiscoveryLimits(maxResponseBytes=8)).isEmpty()); assertEquals(1,f.calls)
    }
    @Test fun probeCountBound() {
        val f=Fake()
        assertEquals(2,engine.probe(f,List(5){cmd()},DiscoveryLimits(maxProbes=2)).size); assertEquals(2,f.calls)
    }
    @Test fun invalidLimitsRejected() {
        rejects { DiscoveryLimits(maxProbes=33) }; rejects { DiscoveryLimits(maxConcurrentProbes=2) }
    }
    @Test fun deviceProfileSeparation() {
        val a=DeviceIdentity.usb(1,2,"A","serial-a",true,UUID.randomUUID())
        val b=DeviceIdentity.usb(1,2,"B","serial-b",true,UUID.randomUUID())
        assertNotEquals(a.folderName,b.folderName)
        val profile=DiscoveredCommandProfile(a.folderName,session,DiscoveryTransport.OFFLINE,now)
        rejects { engine.save(temp.root,b,profile) }
    }
    @Test fun offlineExplanation() {
        val c=cmd(effect=CommandEffect.UNKNOWN)
        assertTrue(engine.explain(c).contains("automatic execution blocked"))
        assertEquals("41",engine.asciiToHex("A"))
    }
    @Test fun evidenceRequiresActualSession() {
        rejects { CommandEvidence(EvidenceTier.DETECTED,"listing") }
        rejects { CommandEvidence(EvidenceTier.EXECUTION_VERIFIED,"response",now,session) }
    }
}
