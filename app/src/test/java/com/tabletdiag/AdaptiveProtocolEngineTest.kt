package com.tabletdiag

import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Deterministic byte fixtures, not physical device responses or certification. */
class AdaptiveProtocolEngineTest {
    private val now=100000L
    private val candidate=ProtocolVerificationStatus.CANDIDATE_PATTERN_MATCHED
    private val verified=ProtocolVerificationStatus.SESSION_VERIFIED
    private fun session(id:String="s", generation:Long=7)=CentralSessionSnapshot(
        sessionId=id,generation=generation,connectionState=CentralConnectionState.CONNECTED,
        transportType="USB_SERIAL",targetDeviceId="bridge",lastUpdatedEpochMs=now)
    private suspend fun engine()=AdaptiveProtocolEngine({now}).also { assertTrue(it.resetForSession(session())) }
    private fun invalid(block:()->Unit) {
        try { block(); fail("Invalid evidence accepted") } catch(_:IllegalArgumentException) {}
    }
    private fun observation(id:String="a",sessionId:String="s",generation:Long=7,
        status:ProtocolVerificationStatus=candidate,confidence:ProtocolConfidenceTier=ProtocolConfidenceTier.MEDIUM_STRUCTURAL,
        framing:String?=null,count:Int=1)=ProtocolSignatureObservation(id,sessionId,generation,"ASCII",
        FrameEncodingFormat.ASCII_LINE,status,confidence,null,null,framing,"LF","Fixture",
        emptyMap(),emptyList(),count,now)
    private fun evidence(bytes:ByteArray)=ProtocolRxEvidence("s",7,"bridge",
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            "%02x".format(Locale.ROOT,it.toInt() and 255)
        },"115200 8N1")
    private suspend fun ingest(e:AdaptiveProtocolEngine,bytes:ByteArray,
        direction:ProtocolFrameDirection=ProtocolFrameDirection.RX,proof:ProtocolRxEvidence?=null):ProtocolSignatureObservation {
        assertTrue(e.ingestFrame("s",7,direction,bytes,"115200 8N1",proof))
        return e.snapshot.value.observations.last()
    }
    private suspend fun classify(text:String,format:FrameEncodingFormat):ProtocolSignatureObservation {
        val o=ingest(engine(),text.toByteArray(Charsets.UTF_8))
        assertEquals(format,o.encodingFormat)
        assertNotEquals(verified,o.verificationStatus)
        return o
    }
    @Test fun verifiedFramingRequiresStatusAndBytes() {
        invalid { observation(framing="115200 8N1") }
        invalid { observation(status=verified,framing="115200 8N1",count=0) }
        assertEquals("115200 8N1",observation(status=verified,framing="115200 8N1").verifiedFraming)
    }
    @Test fun highConfidenceRequiresVerification() = invalid {
        observation(confidence=ProtocolConfidenceTier.HIGH_SESSION_VALIDATED)
    }
    @Test fun mixedSessionsRejected() = invalid {
        ProtocolAnalysisSnapshot("s",7,listOf(observation(sessionId="other")),null,0,1,now)
    }
    @Test fun mixedGenerationsRejected() = invalid {
        ProtocolAnalysisSnapshot("s",7,listOf(observation(generation=8)),null,0,1,now)
    }
    @Test fun distinctCounts() {
        val items=listOf(observation(),observation(id="b"),observation(id="c",status=verified))
        val s=ProtocolAnalysisSnapshot("s",7,items,null,1,0,now)
        assertEquals(1,s.verifiedProtocolCount)
        invalid { ProtocolAnalysisSnapshot("s",7,items,null,1,1,now) }
        assertEquals(1,ProtocolAnalysisSnapshot("s",7,items.take(2),null,0,1,now).candidateProtocolCount)
    }
    @Test fun bridgeCandidateOnly() = runBlocking {
        val e=engine()
        assertTrue(e.recordBridgeCandidate("s",7,"10C4:EA60","115200 8N1"))
        val o=e.snapshot.value.observations.single()
        assertEquals(ProtocolVerificationStatus.CANDIDATE_BRIDGE_DERIVED,o.verificationStatus)
        assertEquals("115200 8N1",o.candidateFraming)
        assertNull(o.verifiedFraming)
        assertEquals(0,o.evidenceByteCount)
        assertEquals(0,e.snapshot.value.verifiedProtocolCount)
    }
    @Test fun correlatedResponseVerifies() = runBlocking {
        val e=engine()
        e.recordBridgeCandidate("s",7,"10C4:EA60","115200 8N1")
        val b="temp=23".toByteArray()
        val o=ingest(e,b,proof=evidence(b))
        assertEquals(verified,o.verificationStatus)
        assertEquals("115200 8N1",o.verifiedFraming)
        assertEquals(b.size,o.evidenceByteCount)
        assertEquals(1,e.snapshot.value.verifiedProtocolCount)
        assertEquals(o.observationId,e.snapshot.value.latestDecodedSummary?.observationId)
    }
    @Test fun jsonStructured() = runBlocking {
        val o=classify("{\"temp\":23,\"ready\":true}",FrameEncodingFormat.JSON_STRUCTURED)
        assertEquals("23",o.decodedFields["temp"])
        assertEquals("true",o.decodedFields["ready"])
    }
    @Test fun keyValueTelemetry() = runBlocking {
        val o=classify("temp=23;setpoint=22",FrameEncodingFormat.KEY_VALUE_TELEMETRY)
        assertEquals("22",o.decodedFields["setpoint"])
    }
    @Test fun atCommand() = runBlocking { assertEquals(candidate,classify("AT+INFO?",FrameEncodingFormat.AT_COMMAND_SET).verificationStatus) }
    @Test fun scpiInstrument() = runBlocking { assertEquals(candidate,classify("*IDN?",FrameEncodingFormat.SCPI_INSTRUMENT).verificationStatus) }
    @Test fun modbusLikeBinary() = runBlocking {
        // Standard CRC-16/Modbus fixture: 01 03 00 00 00 0A C5 CD.
        val b=byteArrayOf(1,3,0,0,0,10,0xC5.toByte(),0xCD.toByte())
        val o=ingest(engine(),b)
        assertEquals(FrameEncodingFormat.MODBUS_LIKE_BINARY,o.encodingFormat)
        assertEquals("3",o.decodedFields["function"])
        assertEquals(candidate,o.verificationStatus)
    }
    @Test fun asciiLine() = runBlocking { assertEquals("CRLF",classify("hello\r\n",FrameEncodingFormat.ASCII_LINE).delimiterSummary) }
    @Test fun utf8Text() = runBlocking { assertEquals("LF",classify("caf\u00e9\n",FrameEncodingFormat.UTF8_TEXT).delimiterSummary) }
    @Test fun binaryHex() = runBlocking {
        val o=ingest(engine(),byteArrayOf(0,-1,2))
        assertEquals(FrameEncodingFormat.BINARY_HEX,o.encodingFormat)
        assertEquals("3",o.decodedFields["byteCount"])
    }
    @Test fun unknownRaw() = runBlocking {
        assertEquals(ProtocolVerificationStatus.UNKNOWN,classify(" \r\n",FrameEncodingFormat.UNKNOWN_RAW).verificationStatus)
    }
    @Test fun txCannotVerify() = runBlocking {
        val e=engine(); val b="temp=23".toByteArray()
        val o=ingest(e,b,ProtocolFrameDirection.TX,evidence(b))
        assertEquals(candidate,o.verificationStatus)
        assertNull(o.verifiedFraming)
        assertNull(e.snapshot.value.latestDecodedSummary)
    }
    @Test fun uncorrelatedRxCannotVerify() = runBlocking {
        val e=engine(); val b="temp=23".toByteArray()
        assertEquals(candidate,ingest(e,b).verificationStatus)
        val p=evidence(b)
        for (bad in listOf(p.copy(sessionId="other"),p.copy(generation=6),p.copy(targetDeviceId="other"),
            p.copy(responseSha256="0".repeat(64)),p.copy(appliedFraming="9600 8N1"))) {
            val o=ingest(e,b,proof=bad)
            assertEquals(candidate,o.verificationStatus)
            assertNull(o.verifiedFraming)
        }
    }
    @Test fun staleFramesRejected() = runBlocking {
        val e=engine(); val b="OK".toByteArray()
        assertFalse(e.ingestFrame("s",6,ProtocolFrameDirection.RX,b))
        assertFalse(e.ingestFrame("other",7,ProtocolFrameDirection.RX,b))
        assertFalse(e.resetForSession(session(generation=6)))
        assertTrue(e.snapshot.value.observations.isEmpty())
    }
    @Test fun frameSizeBound() = runBlocking {
        val e=engine()
        assertFalse(e.ingestFrame("s",7,ProtocolFrameDirection.RX,ByteArray(16385)))
        assertFalse(e.ingestFrame("s",7,ProtocolFrameDirection.RX,ByteArray(0)))
        assertTrue(e.snapshot.value.observations.isEmpty())
        assertEquals(16384,ingest(e,ByteArray(16384)).evidenceByteCount)
    }
    @Test fun deepJsonRejected() = runBlocking {
        val b=("[".repeat(33)+"0"+"]".repeat(33)).toByteArray()
        val o=ingest(engine(),b,proof=evidence(b))
        assertEquals(ProtocolVerificationStatus.REJECTED_MALFORMED,o.verificationStatus)
        assertTrue(o.detectedErrorIndicators.contains("JSON nesting limit"))
        assertNull(o.verifiedFraming)
    }
    @Test fun errorIndicators() = runBlocking {
        val b="ERR NAK FAIL\r\n".toByteArray()
        val o=ingest(engine(),b,proof=evidence(b))
        assertEquals(setOf("ERR","NAK","FAIL"),o.detectedErrorIndicators.toSet())
        assertNotEquals(verified,o.verificationStatus)
    }
    @Test fun checksumAnomaly() = runBlocking {
        val o=ingest(engine(),byteArrayOf(1,3,0,0,0,10,0,0))
        assertEquals(FrameEncodingFormat.BINARY_HEX,o.encodingFormat)
        assertTrue(o.detectedErrorIndicators.contains("Possible checksum anomaly"))
    }
    @Test fun boundedRetention() = runBlocking {
        val e=engine()
        val first=ingest(e,"OK".toByteArray()).observationId
        repeat(128) { ingest(e,"OK".toByteArray()) }
        val s=e.snapshot.value
        assertEquals(128,s.observations.size)
        assertFalse(s.observations.any { it.observationId==first })
        assertEquals(s.observations.last().observationId,s.latestDecodedSummary?.observationId)
        assertEquals(1,s.candidateProtocolCount)
    }
    @Test fun resetAndDisconnectCleanup() = runBlocking {
        val e=engine()
        e.recordBridgeCandidate("s",7,"10C4:EA60","115200 8N1")
        val b="temp=23".toByteArray()
        ingest(e,b,proof=evidence(b))
        assertTrue(e.resetForSession(session("new",8)))
        assertTrue(e.snapshot.value.observations.isEmpty())
        assertNull(e.snapshot.value.latestDecodedSummary)
        assertEquals(0,e.snapshot.value.verifiedProtocolCount)
        assertFalse(e.ingestFrame("s",7,ProtocolFrameDirection.RX,b))
        assertTrue(e.ingestFrame("new",8,ProtocolFrameDirection.RX,b))
        assertNull(e.snapshot.value.observations.single().candidateFraming)
        assertTrue(e.disconnect("new",8))
        assertNull(e.snapshot.value.activeSessionId)
        assertTrue(e.snapshot.value.observations.isEmpty())
        assertNull(e.snapshot.value.latestDecodedSummary)
    }
}
