package com.tabletdiag

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/** Pure response interpretation; no hardware I/O or authorization decisions. */
class AutomaticResponseDecoder {
    enum class Format { ASCII, KEY_VALUE, JSON, DOCUMENTED_BINARY, UNKNOWN }
    enum class NumberType(val width: Int) { U8(1), I8(1), U16(2), I16(2), U32(4), I32(4) }
    data class BinaryField(val label: String, val offset: Int, val type: NumberType,
        val unit: String? = null, val scale: Double = 1.0) {
        init {
            require(label.length in 1..128 && offset in 0..65535)
            require(scale.isFinite() && scale != 0.0)
            require(unit == null || unit.length <= 32)
        }
    }
    /** Schema must be supplied by a trusted documented protocol registry, not inferred from bytes. */
    data class BinarySchema(val source: String, val frameLength: Int, val magic: List<Int>,
        val littleEndian: Boolean, val fields: List<BinaryField>) {
        init {
            require(source.isNotBlank() && source.length <= 512)
            require(frameLength in 1..65536 && magic.size in 1..minOf(32,frameLength))
            require(magic.all { it in 0..255 } && fields.size in 1..256)
            val occupied = mutableSetOf<Int>()
            require(fields.all { f ->
                f.offset >= magic.size && f.offset <= frameLength-f.type.width &&
                    (f.offset until f.offset+f.type.width).all { occupied.add(it) }
            })
        }
    }
    /** Ephemeral diagnostic view only; do not persist or export raw response bytes. */
    class Result internal constructor(val format: Format, val record: IntelligenceDecodedResponse,
        raw: ByteArray, val rawViewSuppressed: Boolean) {
        private val bytes = raw.copyOf()
        fun rawBytes(): ByteArray = bytes.copyOf()
        fun rawHex(): String = bytes.joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
    }
    private val keyValue = Regex("^([A-Za-z][A-Za-z0-9_. -]{0,127})[ ]*[:=][ ]*(.{1,4096})$")
    private val numeric = Regex("^([+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)(?:[ ]+([A-Za-z%°/0-9]{1,32}))?$")
    private val sensitive = Regex("(?i)(password|passwd|secret|token|credential|private.?key|authorization|api.?key|serial.?number|readSN)")
    private fun field(label: String, value: String): IntelligenceDecodedField {
        val m = numeric.matchEntire(value)
        return IntelligenceDecodedField(label,m?.groupValues?.get(1) ?: value,
            m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() },IntelligenceConfidence.Observed)
    }
    fun decode(input: ByteArray, schema: BinarySchema? = null, truncated: Boolean = false,
        sensitivePayload: Boolean = false): Result {
        require(input.size <= 65536)
        val bytes = input.copyOf()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
        fun result(format: Format, fields: List<IntelligenceDecodedField>, unknown: Int,
            notes: List<String>, suppress: Boolean = false): Result {
            val state = when {
                fields.isEmpty() && unknown == bytes.size -> IntelligenceDecodeState.Unknown
                unknown == 0 && !truncated -> IntelligenceDecodeState.Recognized
                else -> IntelligenceDecodeState.Partial
            }
            return Result(format,IntelligenceDecodedResponse(state,fields,bytes.size.toLong(),
                unknown.toLong(),truncated,if(suppress) null else digest,notes),
                if(suppress) byteArrayOf() else bytes,suppress)
        }
        if (sensitivePayload) return result(Format.UNKNOWN,emptyList(),bytes.size,
            listOf("Sensitive response suppressed."),true)
        if (schema != null) {
            if (truncated || bytes.size != schema.frameLength ||
                !schema.magic.indices.all { (bytes[it].toInt() and 255) == schema.magic[it] })
                return result(Format.UNKNOWN,emptyList(),bytes.size,listOf("Documented frame did not match."))
            val b = ByteBuffer.wrap(bytes).order(if(schema.littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            val fields = schema.fields.map { f ->
                val n = when(f.type) {
                    NumberType.U8 -> (b.get(f.offset).toInt() and 255).toLong()
                    NumberType.I8 -> b.get(f.offset).toLong()
                    NumberType.U16 -> (b.getShort(f.offset).toInt() and 65535).toLong()
                    NumberType.I16 -> b.getShort(f.offset).toLong()
                    NumberType.U32 -> b.getInt(f.offset).toLong() and 0xffffffffL
                    NumberType.I32 -> b.getInt(f.offset).toLong()
                }
                val scaled = n.toDouble()*f.scale
                if (!scaled.isFinite()) return result(Format.UNKNOWN,emptyList(),bytes.size,listOf("Numeric overflow."))
                IntelligenceDecodedField(f.label,if(f.scale == 1.0) n.toString() else scaled.toString(),
                    f.unit,IntelligenceConfidence.Documented)
            }
            if (fields.any { sensitive.containsMatchIn(it.label) })
                return result(Format.UNKNOWN,emptyList(),bytes.size,listOf("Sensitive field suppressed."),true)
            return result(Format.DOCUMENTED_BINARY,fields,bytes.size-schema.magic.size-schema.fields.sumOf { it.type.width },
                listOf("Decoded using supplied documented layout; frame integrity and device identity not established."))
        }
        if (bytes.any { val n=it.toInt() and 255; n !in 32..126 && n !in setOf(9,10,13) })
            return result(Format.UNKNOWN,emptyList(),bytes.size,listOf("Unrecognized binary or non-ASCII encoding."))
        val text = bytes.toString(Charsets.US_ASCII)
        if (sensitive.containsMatchIn(text)) return result(Format.UNKNOWN,emptyList(),bytes.size,
            listOf("Potentially sensitive response suppressed."),true)
        if (text.trim().startsWith("{")) {
            // Restrict JSON to flat scalar objects; nested structures are not interpreted.
            if (text.count { it == '{' || it == '[' } == 1 && text.length <= 16384) {
                val parsed = runCatching { JSONObject(text) }.getOrNull()
                if (parsed != null && parsed.length() in 1..256) {
                    val keys = parsed.keys().asSequence().toList()
                    if (keys.all { it.length in 1..128 && !sensitive.containsMatchIn(it) &&
                        parsed.get(it).let { v -> v is String || v is Number || v is Boolean || v == JSONObject.NULL } &&
                        parsed.get(it).toString().length <= 4096 }) {
                        val fields = keys.map { field(it,parsed.get(it).toString()) }
                        return result(Format.JSON,fields,0,listOf("JSON labels and values observed; device semantics not independently verified."))
                    }
                }
            }
            return result(Format.UNKNOWN,emptyList(),bytes.size,listOf("Unsupported or malformed JSON response."))
        }
        val fields = mutableListOf<IntelligenceDecodedField>()
        var unknown = 0
        for (line in text.splitToSequence('\n')) {
            val clean = line.trim()
            val match = keyValue.matchEntire(clean)
            if (match != null && fields.size < 256) {
                fields.add(field(match.groupValues[1].trim(),match.groupValues[2]))
            } else if (clean.isNotEmpty()) unknown += line.length
        }
        if (fields.isNotEmpty()) return result(Format.KEY_VALUE,fields,unknown,
            listOf("Labels and numeric units are observed, not inferred device meanings."))
        return result(if(text.isNotBlank()) Format.ASCII else Format.UNKNOWN,emptyList(),bytes.size,
            listOf("Plain text or empty response; no verified structured fields."))
    }
}
