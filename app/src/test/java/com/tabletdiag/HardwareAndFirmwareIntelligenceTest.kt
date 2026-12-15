package com.tabletdiag

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.time.Instant
import java.security.MessageDigest

class HardwareAndFirmwareIntelligenceTest {
    @get:Rule val temp = TemporaryFolder()
    private val hw = AutomaticHardwareDiscoveryEngine()
    private val engine = FirmwareIntelligenceEngine()
    private val nonce = UUID.randomUUID()
    private fun bridge() = DeviceIdentity.usb(0x10c4,0xea60,"CP210x","adapter-123",true,nonce)
    private fun down() = DeviceIdentity.usb(0x10c4,0xea60,"CP210x","adapter-123",true,nonce,
        confirmedDownstreamModel="W960T",confirmedDownstreamSerial="target-123",downstreamSerialUnique=true)
    private fun device() = DeviceIdentity.usb(1,2,"Device",null,false,nonce)
    private fun iface(c:Int=255,s:Int=0,p:Int=0) = IntelligenceUsbInterface(0,c,s,p,
        listOf(IntelligenceEndpoint(129,2,64),IntelligenceEndpoint(1,2,64)))
    private fun usb(i:List<IntelligenceUsbInterface> = emptyList()) = hw.classifyUsb(bridge(),i)
    private fun direct(i:List<IntelligenceUsbInterface> = emptyList()) = hw.classifyUsb(device(),i)
    private fun profile(baud:Int=115200) = AutomaticHardwareDiscoveryEngine.VerifiedSerialProfile(
        0x10c4,0xea60,down().downstreamFingerprint!!,SerialBleConnectionEngine.Framing(baud),
        IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,"Test fixture",Instant.EPOCH,nonce,responseSha256="b".repeat(64)))
    private fun nordic(props:Int=8) = IntelligenceGattService(SerialBleConnectionEngine.SERVICE,listOf(
        IntelligenceGattCharacteristic(SerialBleConnectionEngine.RX,props),
        IntelligenceGattCharacteristic(SerialBleConnectionEngine.TX,16)))
    private fun ble(s:List<IntelligenceGattService>) = hw.classifyBle(device(),s)
    private fun reject(block:()->Unit) { try { block(); fail("Expected rejection") } catch (_:IllegalArgumentException) {} }
    private fun file(s:String) = temp.newFile().apply { writeBytes(s.toByteArray(Charsets.US_ASCII)) }
    private fun scan(s:String,limit:Long=16777216,cap:Int=4096) = engine.analyze(file(s),limit,cap)
    private fun hash(b:ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun cp210x() { assertTrue(hw.isKnownBridge(0x10c4,0xea60)) }
    @Test fun ftdi() { assertTrue(hw.isKnownBridge(0x0403,0x6001)) }
    @Test fun ch340() { assertTrue(hw.isKnownBridge(0x1a86,0x7523)) }
    @Test fun pl2303() { assertTrue(hw.isKnownBridge(0x067b,0x2303)) }
    @Test fun unknownBridge() { assertFalse(hw.isKnownBridge(1,2)) }
    @Test fun adapterOnly() { assertNotNull(usb().adapter) }
    @Test fun noDownstreamGuess() { assertNull(usb().downstream) }
    @Test fun noDirectDeviceForBridge() { assertNull(usb().directDevice) }
    @Test fun bridgeBulkPair() { assertTrue(IntelligenceTransport.USB_SERIAL in usb(listOf(iface())).transportCandidates) }
    @Test fun bridgeWithoutEndpoints() { assertFalse(IntelligenceTransport.USB_SERIAL in usb().transportCandidates) }
    @Test fun bridgeNotAdb() { assertFalse(IntelligenceTransport.ADB in usb(listOf(iface(255,66,1))).transportCandidates) }
    @Test fun directAdb() { assertTrue(IntelligenceTransport.ADB in direct(listOf(iface(255,66,1))).transportCandidates) }
    @Test fun directFastboot() { assertTrue(IntelligenceTransport.FASTBOOT in direct(listOf(iface(255,66,3))).transportCandidates) }
    @Test fun directUnknown() { assertEquals(setOf(IntelligenceTransport.USB),direct().transportCandidates) }
    @Test fun cdcPair() { assertTrue(IntelligenceTransport.USB_SERIAL in direct(listOf(iface(2,2),iface(10))).transportCandidates) }
    @Test fun cdcMissingData() { assertFalse(IntelligenceTransport.USB_SERIAL in direct(listOf(iface(2,2))).transportCandidates) }
    @Test fun unknownFraming() { assertNull(usb().framing.framing) }
    @Test fun unknownConfidence() { assertEquals(IntelligenceConfidence.Unknown,usb().framing.confidence) }
    @Test fun framingNotice() { assertTrue(usb().framing.limitations.any { it.contains("cannot be inferred") }) }
    @Test fun noSweep() { assertTrue(usb().framing.limitations.any { it.contains("No automatic transmission") }) }
    @Test fun downstreamSeparate() { val p=hw.classifyUsb(down(),emptyList(),bridge()); assertNotEquals(p.adapter!!.storageFolder,p.downstream!!.storageFolder) }
    @Test fun downstreamNeedsAdapter() { reject { hw.classifyUsb(down(),emptyList()) } }
    @Test fun verifiedFraming() { assertEquals(115200,hw.selectFraming(down(),listOf(profile())).framing!!.baud) }
    @Test fun profileNotForAdapter() { assertNull(hw.selectFraming(bridge(),listOf(profile())).framing) }
    @Test fun conflictingFraming() { assertNull(hw.selectFraming(down(),listOf(profile(),profile(9600))).framing) }
    @Test fun wrongFingerprint() { assertNull(hw.selectFraming(down(),listOf(profile().copy(downstreamFingerprint="a".repeat(64)))).framing) }
    @Test fun nordicCandidate() { assertTrue(IntelligenceTransport.BLE in ble(listOf(nordic())).transportCandidates) }
    @Test fun missingNordic() { assertTrue(ble(emptyList()).transportCandidates.isEmpty()) }
    @Test fun wrongProperties() { assertTrue(ble(listOf(nordic(0))).transportCandidates.isEmpty()) }
    @Test fun bleFramingUnknown() { assertNull(ble(listOf(nordic())).framing.framing) }
    @Test fun help() { assertEquals(FirmwareIntelligenceEngine.Kind.COMMAND,scan("help").candidates.single().kind) }
    @Test fun versionCommand() { assertEquals(FirmwareIntelligenceEngine.Kind.COMMAND,scan("version").candidates.single().kind) }
    @Test fun usage() { assertEquals(FirmwareIntelligenceEngine.Kind.USAGE,scan("Usage: getprop").candidates.single().kind) }
    @Test fun versionString() { assertEquals(FirmwareIntelligenceEngine.Kind.VERSION,scan("Firmware version: 1.2.3").candidates.single().kind) }
    @Test fun uartHint() { assertEquals(FirmwareIntelligenceEngine.Kind.PROTOCOL_HINT,scan("UART").candidates.single().kind) }
    @Test fun modbusHint() { assertEquals(FirmwareIntelligenceEngine.Kind.PROTOCOL_HINT,scan("Modbus RTU").candidates.single().kind) }
    @Test fun unknownString() { assertTrue(scan("arbitrary text").candidates.isEmpty()) }
    @Test fun noSubstring() { assertTrue(scan("prefix help suffix").candidates.isEmpty()) }
    @Test fun offset() { assertEquals(3L,scan("abc\u0000help".substring(1)).candidates.single().offset) }
    @Test fun trimOffset() { assertEquals(2L,scan("  help  ").candidates.single().offset) }
    @Test fun multipleOffsets() { assertEquals(listOf(0L,5L),scan("help\u0000version").candidates.map { it.offset }) }
    @Test fun sha() { val s="help"; assertEquals(hash(s.toByteArray()),scan(s).sha256) }
    @Test fun emptySha() { assertEquals(hash(byteArrayOf()),scan("").sha256) }
    @Test fun evidenceSha() { val r=scan("help"); assertEquals(r.sha256,r.candidates.single().evidence.firmwareSha256) }
    @Test fun evidenceOffset() { val c=scan("\u0000help").candidates.single(); assertEquals(c.offset,c.evidence.sourceOffset) }
    @Test fun commandCandidate() { assertEquals(IntelligenceEvidenceTier.UnverifiedCandidate,scan("help").candidates.single().evidence.tier) }
    @Test fun usageCandidate() { assertEquals(IntelligenceEvidenceTier.UnverifiedCandidate,scan("Usage: help").candidates.single().evidence.tier) }
    @Test fun passiveVersion() { assertEquals(IntelligenceEvidenceTier.PassiveStringMatch,scan("Version: 1.0").candidates.single().evidence.tier) }
    @Test fun passiveProtocol() { assertEquals(IntelligenceEvidenceTier.PassiveStringMatch,scan("ADB").candidates.single().evidence.tier) }
    @Test fun neverExecutable() { assertTrue(scan("help\u0000UART\u0000Usage: info").candidates.none { it.executable }) }
    @Test fun scanBoundary() { assertTrue(scan("helpful",4).candidates.isEmpty()) }
    @Test fun partialHash() { assertEquals(hash("help\u0000version".toByteArray()),scan("help\u0000version",5).sha256) }
    @Test fun partialScan() { assertFalse(scan("help\u0000version",5).scanComplete) }
    @Test fun completeScan() { assertTrue(scan("help").scanComplete) }
    @Test fun candidateLimit() { assertTrue(scan("help\u0000version",cap=1).candidateLimitReached) }
    @Test fun candidateCount() { assertEquals(1,scan("help\u0000version",cap=1).candidates.size) }
    @Test fun oversizedString() { assertTrue(scan("x".repeat(513)+"help").candidates.isEmpty()) }
    @Test fun chunkBoundary() { assertEquals(65534L,scan("\u0000".repeat(65534)+"help").candidates.single().offset) }
    @Test fun invalidLimit() { reject { scan("help",0) } }
    @Test fun cancelled() { try { engine.analyze(file("help"),cancelled={true}); fail("Expected cancellation") } catch (_: java.util.concurrent.CancellationException) {} }
}
