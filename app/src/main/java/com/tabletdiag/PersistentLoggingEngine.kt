package com.tabletdiag

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/** Pass Context.filesDir (or Context.noBackupFilesDir) as root. */
class PersistentLoggingEngine(
    root: File,
    device: String,
    session: UUID = UUID.randomUUID(),
    private val utc: () -> Instant = { Instant.now() },
    private val monotonic: () -> Long = { System.nanoTime() }
) {
    enum class Direction { TX, RX }
    enum class Sensitivity { NORMAL, ADB_AUTH, CONFIRMATION, SECRET }
    private val deviceHash = MessageDigest.getInstance("SHA-256")
        .digest(device.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    val directory = File(File(File(root, "hardware-logs"), deviceHash), session.toString())
    @Volatile var storageFailure: Boolean = false
        private set

    companion object {
        private val lock = Any()
        private val secretPattern = Regex(
            """(?i)(-----BEGIN [^-]*PRIVATE KEY-----[\\s\\S]*?-----END [^-]*PRIVATE KEY-----|(?:token|password|authorization|adbkey)\\s*[:=]\\s*[^\\s]+|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"""
        )
    }

    private fun clean(value: String): String =
        secretPattern.replace(value, "[REDACTED]").replace("\\r", "\\r").replace("\\n", "\\n")

    private fun append(name: String, bytes: ByteArray) {
        FileOutputStream(File(directory, name), true).use {
            it.write(bytes)
            it.fd.sync()
        }
    }

    private fun record(block: () -> Unit): Boolean = synchronized(lock) {
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Log directory unavailable")
            block()
            true
        } catch (e: IOException) {
            storageFailure = true
            false
        } catch (e: SecurityException) {
            storageFailure = true
            false
        }
    }

    private fun stamp() = "${utc()} mono_ns=${monotonic()}"

    fun operation(message: String, sensitivity: Sensitivity = Sensitivity.NORMAL): Boolean =
        event("Operations.txt", message, sensitivity)

    fun error(message: String, sensitivity: Sensitivity = Sensitivity.NORMAL): Boolean =
        event("Errors.txt", message, sensitivity)

    private fun event(file: String, message: String, sensitivity: Sensitivity): Boolean = record {
        val safe = if (sensitivity == Sensitivity.NORMAL) clean(message) else "[REDACTED]"
        val line = "${stamp()} $safe\\n".toByteArray(Charsets.UTF_8)
        append(file, line)
        append("Complete_Session.txt", line)
    }

    /** Only call for confirmed bytes. Mark authentication packets and secret-bearing streams explicitly. */
    fun transfer(direction: Direction, bytes: ByteArray, count: Int,
                 offset: Int = 0, sensitivity: Sensitivity = Sensitivity.NORMAL): Boolean {
        require(offset in 0..bytes.size && count in 0..bytes.size-offset)
        val payload = bytes.copyOfRange(offset, offset+count)
        return record {
            val decoded = payload.toString(Charsets.UTF_8)
            val redact = sensitivity != Sensitivity.NORMAL || secretPattern.containsMatchIn(decoded)
            val raw = File(directory, "Raw_TX_RX.bin")
            val position = raw.length()
            if (!redact) append("Raw_TX_RX.bin", payload)
            val detail = if (redact) "[REDACTED]" else
                "raw_offset=$position hex=" + payload.joinToString(" ") { "%02X".format(it.toInt() and 255) } +
                    " text=" + clean(decoded)
            val line = "${stamp()} $direction count=$count $detail\\n".toByteArray(Charsets.UTF_8)
            append("Complete_Session.txt", line)
            append("Operations.txt", line)
        }
    }
}
