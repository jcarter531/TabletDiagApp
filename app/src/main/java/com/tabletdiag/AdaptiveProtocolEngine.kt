package com.tabletdiag

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener

enum class ProtocolFrameDirection { TX, RX }

/** Supplied only by a trusted transport validator after independently correlating
 * a genuine downstream response to the current exchange (not an echo or bridge reply).
 * A digest binds the attestation to the bytes; it does not authenticate its producer.
 */
data class ProtocolRxEvidence(
    val sessionId: String,
    val generation: Long,
    val targetDeviceId: String,
    val responseSha256: String,
    val appliedFraming: String?
)

/** Passive bounded reducer; never opens a transport or executes a command. */
class AdaptiveProtocolEngine(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxObservations: Int = 128,
    private val maxFrameBytes: Int = 16384
) {
    init { require(maxObservations in 1..1024 && maxFrameBytes in 1..65536) }
    private val mutex = Mutex()
    private var active: CentralSessionSnapshot? = null
    private var highestGeneration = -1L
    private var sequence = 0L
    private var candidate: String? = null
    private val observations = ArrayDeque<ProtocolSignatureObservation>()
    private var latest: DecodedResponseSummary? = null
    private val mutableSnapshot = MutableStateFlow(ProtocolAnalysisSnapshot(null,null,emptyList(),null,0,0,clock()))
    val snapshot: StateFlow<ProtocolAnalysisSnapshot> = mutableSnapshot.asStateFlow()

    private fun clear() { observations.clear(); latest=null; candidate=null }
    private fun publish() {
        val list=observations.toList()
        val verified=list.filter { it.verificationStatus==ProtocolVerificationStatus.SESSION_VERIFIED }.map { it.protocolName }.toSet()
        val candidates=list.filter { it.verificationStatus in setOf(ProtocolVerificationStatus.CANDIDATE_BRIDGE_DERIVED,
            ProtocolVerificationStatus.CANDIDATE_PATTERN_MATCHED) }.map { it.protocolName }.toSet()-verified
        mutableSnapshot.value=ProtocolAnalysisSnapshot(active?.sessionId,active?.generation,list,
            latest?.takeIf { summary -> list.any { it.observationId==summary.observationId } },
            verified.size,candidates.size,clock())
    }
    /** Call from the authoritative central session lifecycle, not a frame callback. */
    suspend fun resetForSession(session: CentralSessionSnapshot): Boolean = mutex.withLock {
        if (session.generation < highestGeneration) return@withLock false
        val previous=active
        if (session.generation==highestGeneration &&
            (previous==null || previous.sessionId!=session.sessionId ||
                previous.targetDeviceId!=session.targetDeviceId)) return@withLock false
        highestGeneration=session.generation
        if (session.connectionState!=CentralConnectionState.CONNECTED || session.sessionId.isBlank()) {
            active=null; clear(); publish(); return@withLock true
        }
        if (previous?.sessionId!=session.sessionId || previous.generation!=session.generation ||
            previous.transportType!=session.transportType ||
            session.uncertainInFlightOperationId!=null) clear()
        active=session
        publish()
        true
    }
    suspend fun disconnect(sessionId: String, generation: Long): Boolean = mutex.withLock {
        if (!matches(sessionId,generation)) return@withLock false
        active=null; clear(); publish(); true
    }
    private fun matches(id: String,generation: Long): Boolean =
        active?.let { it.sessionId==id && it.generation==generation } == true

    private fun safe(value: String): String = value.take(256).filter { !it.isISOControl() && Character.getType(it)!=Character.FORMAT.toInt() }
    private fun framing(value: String?): String? = value?.takeIf { it.matches(Regex("[0-9]{1,8} [5-8][NEOMS][12]")) }
    private fun append(o: ProtocolSignatureObservation, summary: DecodedResponseSummary? = null) {
        observations.addLast(o)
        while(observations.size>maxObservations) observations.removeFirst()
        if(summary!=null) latest=summary
        if(latest?.let { s -> observations.none { it.observationId==s.observationId } }==true) latest=null
        publish()
    }
    suspend fun recordBridgeCandidate(sessionId: String,generation: Long,vidPid: String,
        candidateFraming: String): Boolean = mutex.withLock {
        if(!matches(sessionId,generation)) return@withLock false
        val f=framing(candidateFraming) ?: return@withLock false
        if(!vidPid.matches(Regex("[0-9a-fA-F]{4}:[0-9a-fA-F]{4}"))) return@withLock false
        candidate=f
        append(ProtocolSignatureObservation("protocol-${++sequence}",sessionId,generation,"Bridge framing",
            FrameEncodingFormat.UNKNOWN_RAW,ProtocolVerificationStatus.CANDIDATE_BRIDGE_DERIVED,
            ProtocolConfidenceTier.LOW_HEURISTIC,null,f,null,"Unknown",
            "Bridge ${vidPid.uppercase(Locale.ROOT)}; not downstream evidence",emptyMap(),emptyList(),0,clock()))
        true
    }
    private data class Parsed(val format: FrameEncodingFormat,val fields: Map<String,String> = emptyMap(),
        val errors: List<String> = emptyList(),val malformed: Boolean = false,val structural: Boolean = false,
        val delimiter: String = "None observed")
    private val errorPattern=Regex("\\b(ERR|ERROR|NAK|FAIL|INVALID|TIMEOUT)\\b",RegexOption.IGNORE_CASE)
    private fun crc16(bytes: ByteArray): Int {
        var crc=0xffff
        for(i in 0 until bytes.size-2) {
            crc=crc xor (bytes[i].toInt() and 255)
            repeat(8) { crc=if(crc and 1 != 0) (crc ushr 1) xor 0xa001 else crc ushr 1 }
        }
        return crc
    }
    private fun parse(bytes: ByteArray): Parsed {
        val text=try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
            catch(_:java.nio.charset.CharacterCodingException) { null }
        val printable=text!=null && text.all { !it.isISOControl() || it in "\r\n\t" }
        if(!printable) {
            val address=bytes[0].toInt() and 255
            val function=if(bytes.size>1) bytes[1].toInt() and 255 else 0
            if(bytes.size in 5..256 && address in 1..247 && (function and 127) in setOf(1,2,3,4,5,6,15,16)) {
                val expected=(bytes[bytes.size-2].toInt() and 255) or ((bytes.last().toInt() and 255) shl 8)
                if(crc16(bytes)==expected) return Parsed(FrameEncodingFormat.MODBUS_LIKE_BINARY,
                    mapOf("address" to address.toString(),"function" to function.toString()),
                    if(function and 128 != 0) listOf("Protocol exception") else emptyList(),structural=true)
                // Header resemblance alone does not establish a Modbus frame.
                return Parsed(FrameEncodingFormat.BINARY_HEX,errors=listOf("Possible checksum anomaly"))
            }
            return Parsed(FrameEncodingFormat.BINARY_HEX,mapOf("byteCount" to bytes.size.toString()))
        }
        val t=checkNotNull(text).trim()
        val delimiter=when { text.endsWith("\r\n")->"CRLF"; text.endsWith("\n")->"LF"; text.endsWith("\r")->"CR"; else->"None observed" }
        val errors=errorPattern.findAll(t).map { it.value.uppercase(Locale.ROOT) }.distinct().take(16).toList()
        if(t.isEmpty()) return Parsed(FrameEncodingFormat.UNKNOWN_RAW,errors=errors,delimiter=delimiter)
        if(t.startsWith("{") || t.startsWith("[")) {
            // Bound nesting before invoking the JSON parser.
            var depth=0; var quoted=false; var escaped=false
            for(c in t) {
                if(quoted) { if(escaped) escaped=false else if(c=='\\') escaped=true else if(c=='"') quoted=false }
                else if(c=='"') quoted=true else if(c=='{' || c=='[') { depth++; if(depth>32) return Parsed(FrameEncodingFormat.JSON_STRUCTURED,errors=listOf("JSON nesting limit"),malformed=true) }
                else if(c=='}' || c==']') depth--
            }
            return try {
                val tok=JSONTokener(t); val obj=tok.nextValue()
                require(tok.nextClean()=='\u0000')
                val fields=linkedMapOf<String,String>()
                when(obj) {
                    is JSONObject -> obj.keys().asSequence().take(32).forEach { key ->
                        val v=obj.opt(key)
                        fields[safe(key)]=if(v is Number || v is Boolean) safe(v.toString()) else "[text or nested value withheld]"
                    }
                    is JSONArray -> fields["itemCount"]=obj.length().toString()
                    else -> error("Not structured")
                }
                Parsed(FrameEncodingFormat.JSON_STRUCTURED,fields,errors,structural=true,delimiter=delimiter)
            } catch(_:Exception) { Parsed(FrameEncodingFormat.JSON_STRUCTURED,errors=listOf("Malformed JSON"),malformed=true,delimiter=delimiter) }
        }
        val pairs=t.split(Regex("[;\\r\\n,]+"))
        if(pairs.size<=32 && pairs.all { it.trim().matches(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}\\s*=\\s*[^=]+")) }) {
            val fields=pairs.associate { val k=it.substringBefore('=').trim(); val v=it.substringAfter('=').trim()
                safe(k) to if(v.matches(Regex("-?[0-9]+(\\.[0-9]+)?")) || v in setOf("true","false")) safe(v) else "[text withheld]" }
            return Parsed(FrameEncodingFormat.KEY_VALUE_TELEMETRY,fields,errors,structural=true,delimiter=delimiter)
        }
        if(t.matches(Regex("(?is)(AT(?:[+&][A-Z0-9_?=, .-]*)?|OK|ERROR|\\+[A-Z0-9_]+:.*)")))
            return Parsed(FrameEncodingFormat.AT_COMMAND_SET,errors=errors,structural=true,delimiter=delimiter)
        if(t.matches(Regex("(?i)(\\*[A-Z]{2,8}\\??|:?[A-Z]{2,}(?::[A-Z]{2,})+\\??)(\\s+[^\\r\\n]+)?")))
            return Parsed(FrameEncodingFormat.SCPI_INSTRUMENT,errors=errors,structural=true,delimiter=delimiter)
        return Parsed(if(t.all { it.code<128 }) FrameEncodingFormat.ASCII_LINE else FrameEncodingFormat.UTF8_TEXT,
            mapOf("characterCount" to t.length.toString()),errors,structural=delimiter!="None observed",delimiter=delimiter)
    }

    /** Caller supplies actual captured bytes; TX and uncorrelated RX never verify.
     * Oversized frames are rejected without retaining raw payloads.
     */
    suspend fun ingestFrame(sessionId: String,generation: Long,direction: ProtocolFrameDirection,
        bytes: ByteArray,appliedFraming: String? = null,evidence: ProtocolRxEvidence? = null): Boolean = mutex.withLock {
        if(!matches(sessionId,generation) || bytes.isEmpty() || bytes.size>maxFrameBytes) return@withLock false
        val data=bytes.copyOf()
        val parsed=parse(data)
        val s=checkNotNull(active)
        val applied=framing(appliedFraming)
        val digest=if(evidence!=null) MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) } else null
        val verified=direction==ProtocolFrameDirection.RX && parsed.structural && !parsed.malformed &&
            parsed.errors.isEmpty() && s.uncertainInFlightOperationId==null && evidence!=null &&
            evidence.sessionId==sessionId && evidence.generation==generation &&
            evidence.targetDeviceId==s.targetDeviceId && evidence.targetDeviceId.isNotBlank() &&
            evidence.responseSha256.equals(digest,ignoreCase=true) &&
            evidence.appliedFraming==appliedFraming && (appliedFraming==null || applied!=null)
        val status=when { parsed.malformed->ProtocolVerificationStatus.REJECTED_MALFORMED
            verified->ProtocolVerificationStatus.SESSION_VERIFIED
            parsed.structural->ProtocolVerificationStatus.CANDIDATE_PATTERN_MATCHED
            else->ProtocolVerificationStatus.UNKNOWN }
        val confidence=when { verified->ProtocolConfidenceTier.HIGH_SESSION_VALIDATED
            parsed.malformed->ProtocolConfidenceTier.NONE
            parsed.structural->ProtocolConfidenceTier.MEDIUM_STRUCTURAL
            else->ProtocolConfidenceTier.LOW_HEURISTIC }
        val id="protocol-${++sequence}"
        val now=clock()
        val o=ProtocolSignatureObservation(id,sessionId,generation,parsed.format.name,parsed.format,status,confidence,
            applied,candidate,if(verified) applied else null,parsed.delimiter,
            "${direction.name} ${parsed.format.name}; classification is not command authorization",
            parsed.fields,parsed.errors,data.size,now)
        val summary=if(direction==ProtocolFrameDirection.RX) DecodedResponseSummary(id,sessionId,generation,
            parsed.format,status,"Received ${data.size} bytes; ${parsed.format.name}; ${status.name}",
            parsed.fields,parsed.errors,data.size,now) else null
        append(o,summary)
        true
    }
}
