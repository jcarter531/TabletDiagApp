package com.tabletdiag

import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException

/** Offline evidence extraction only. Never executes firmware or discovered syntax. */
class FirmwareIntelligenceEngine {
    enum class Kind { COMMAND, USAGE, VERSION, PROTOCOL_HINT }
    data class Candidate(val kind: Kind, val offset: Long, val text: String,
        val evidence: IntelligenceEvidence) {
        init {
            require(offset >= 0 && text.length in 1..512)
            require(evidence.sourceOffset == offset)
            require(evidence.tier in setOf(IntelligenceEvidenceTier.PassiveStringMatch,
                IntelligenceEvidenceTier.UnverifiedCandidate))
        }
        val executable: Boolean get() = false
    }
    data class Report(val sha256: String, val fileBytes: Long, val scannedBytes: Long,
        val candidates: List<Candidate>, val candidateLimitReached: Boolean) {
        val scanComplete: Boolean get() = scannedBytes == fileBytes && !candidateLimitReached
    }
    private data class Match(val kind: Kind, val offset: Long, val text: String)
    private val usage = Regex("(?i)^usage:[ ]+([A-Za-z0-9_?.<> -]{1,480})$")
    private val command = Regex("(?i)^(?:help|version|info|custom[ ]+CheckVersion|usbConfigGet|readSN|CheckSHTC3|getvar[ :]+product|getprop)$")
    private val version = Regex("(?i)^(?:firmware(?: version)?|fw version|version|build version)[ :=]+[A-Za-z0-9][A-Za-z0-9._+-]{0,95}$")
    private val protocol = Regex("(?i)^(?:UART|USB CDC ACM|Nordic UART|NUS|ADB|FASTBOOT|CP210x|Modbus RTU|Modbus ASCII|115200[ ]+8N1)$")

    fun analyze(file: File, maxScanBytes: Long = 16L * 1024 * 1024,
        maxCandidates: Int = 4096, cancelled: () -> Boolean = { false }): Report {
        require(file.isFile)
        require(maxScanBytes in 1L..(256L * 1024 * 1024))
        require(maxCandidates in 1..4096)
        val size = file.length()
        require(size in 0L..(512L * 1024 * 1024))
        val modified = file.lastModified()
        val scanLimit = minOf(size,maxScanBytes)
        val digest = MessageDigest.getInstance("SHA-256")
        val matches = mutableListOf<Match>()
        val run = StringBuilder()
        var start = 0L
        var oversized = false
        var limited = false
        var pos = 0L
        fun stop() {
            if (cancelled() || Thread.currentThread().isInterrupted) throw CancellationException("Firmware analysis cancelled")
        }
        fun flush() {
            if (!oversized && run.isNotEmpty()) {
                val raw = run.toString()
                val text = raw.trim()
                val kind = when {
                    usage.matches(text) -> Kind.USAGE
                    version.matches(text) -> Kind.VERSION
                    command.matches(text) -> Kind.COMMAND
                    protocol.matches(text) -> Kind.PROTOCOL_HINT
                    else -> null
                }
                if (kind != null) {
                    if (matches.size < maxCandidates)
                        matches.add(Match(kind,start + raw.indexOf(text),text))
                    else limited = true
                }
            }
            run.setLength(0)
            oversized = false
        }
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                stop()
                val n = input.read(buffer)
                if (n < 0) break
                check(n > 0 && n.toLong() <= size-pos) { "Firmware changed during analysis" }
                digest.update(buffer,0,n)
                for (i in 0 until minOf(n.toLong(),(scanLimit-pos).coerceAtLeast(0)).toInt()) {
                    val b = buffer[i].toInt() and 255
                    if (b in 32..126) {
                        if (run.isEmpty() && !oversized) start = pos+i
                        if (run.length < 512 && !oversized) run.append(b.toChar())
                        else oversized = true
                    } else flush()
                }
                pos += n
            }
        }
        // A scan boundary inside a string is not evidence of a complete string.
        if (scanLimit == size) flush()
        stop()
        check(pos == size && file.length() == size && file.lastModified() == modified) {
            "Firmware changed during analysis"
        }
        val sha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
        return Report(sha,size,scanLimit,matches.map { m ->
            Candidate(m.kind,m.offset,m.text,IntelligenceEvidence(
                if (m.kind == Kind.COMMAND || m.kind == Kind.USAGE)
                    IntelligenceEvidenceTier.UnverifiedCandidate else IntelligenceEvidenceTier.PassiveStringMatch,
                "Offline firmware ASCII string",firmwareSha256=sha,sourceOffset=m.offset))
        },limited)
    }
}
