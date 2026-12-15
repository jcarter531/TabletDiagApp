package com.tabletdiag

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** Pass Context.filesDir (or Context.noBackupFilesDir) as root. */
class PersistentLoggingEngine(
    root: File,
    private val device: String,
    private val session: UUID = UUID.randomUUID(),
    private val utc: () -> Instant = { Instant.now() },
    private val monotonic: () -> Long = { System.nanoTime() },
    private val identity: DeviceIdentity? = null
) {
    enum class Direction { TX, RX }
    enum class Sensitivity { NORMAL, ADB_AUTH, CONFIRMATION, SECRET }
    private val deviceHash = MessageDigest.getInstance("SHA-256")
        .digest(device.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    private val started = utc()
    private val base = File(root, "hardware-logs")
    private val folder = identity?.folderName ?: when(device) {
        "tablet-host-root" -> "Tablet_Host_Root"
        "tablet-host-native" -> "Tablet_Host_Native"
        else -> "Device_$deviceHash"
    }
    private val deviceDirectory = File(base, folder)
    private val legacyDirectory = File(File(base, deviceHash), session.toString())
    val directory: File = synchronized(lock) {
        val suffix = "_"+session.toString()
        val existing = deviceDirectory.listFiles()?.filter { it.isDirectory && it.name.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }
            ?.flatMap { day -> day.listFiles()?.filter { it.isDirectory && it.name.endsWith(suffix) }.orEmpty() }.orEmpty()
        val day = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC).format(started)
        val clock = DateTimeFormatter.ofPattern("HH-mm-ss", Locale.ROOT).withZone(ZoneOffset.UTC).format(started)
        if (legacyDirectory.isDirectory) legacyDirectory
        else existing.sortedBy { it.path }.firstOrNull() ?: File(File(deviceDirectory,day),clock+"_UTC+0000"+suffix)
    }
    val firmwareDumps = File(directory,"Firmware_Dumps")
    val memoryDumps = File(directory,"Memory_Dumps")
    val diagnostics = File(directory,"Diagnostics")
    private fun json(value:String):String = buildString {
        append('"')
        for(ch in value) {
            when(ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                else -> if(ch.code < 32) append("\\u%04x".format(Locale.ROOT,ch.code)) else append(ch)
            }
        }
        append('"')
    }
    private fun createMetadata(file:File,body:String) {
        if(file.exists()) return
        val tmp=File.createTempFile("metadata-", ".tmp", file.parentFile!!)
        try {
            FileOutputStream(tmp).use { it.write(body.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            if(!file.exists() && !tmp.renameTo(file)) throw IOException("Metadata creation failed")
        } finally { tmp.delete() }
    }
    private fun ensureDirectory(file:File) {
        if(!file.isDirectory && !file.mkdirs()) throw IOException("Log directory unavailable")
        if(!file.canonicalFile.toPath().startsWith(base.canonicalFile.toPath())) throw IOException("Log path outside storage")
    }
    private fun prepareStorage() {
        ensureDirectory(directory)
        ensureDirectory(firmwareDumps)
        ensureDirectory(memoryDumps)
        ensureDirectory(diagnostics)
        val profileDir=if(directory==legacyDirectory) legacyDirectory.parentFile!! else deviceDirectory
        ensureDirectory(profileDir)
        val fields=identity?.let {
            ",\"vendorId\":${it.vendorId},\"productId\":${it.productId},\"model\":${json(it.model)},\"kind\":${json(it.kind.name)},\"stable\":${it.stable},\"serialFingerprint\":${it.serialFingerprint?.let(::json) ?: "null"},\"downstreamModel\":${it.downstreamModel?.let(::json) ?: "null"},\"downstreamFingerprint\":${it.downstreamFingerprint?.let(::json) ?: "null"}"
        }.orEmpty()
        createMetadata(File(profileDir,"Device_Profile.json"),"{\"schemaVersion\":1,\"deviceFolder\":${json(profileDir.name)},\"firstDetectedUtc\":${json(started.toString())}$fields}")
        createMetadata(File(directory,"Session_Metadata.json"),"{\"schemaVersion\":1,\"deviceFolder\":${json(profileDir.name)},\"sessionId\":${json(session.toString())},\"startedUtc\":${json(started.toString())},\"connectionType\":${json(if(device.startsWith("tablet-host-")) "HOST" else "UNKNOWN")}}")
    }
    @Volatile var storageFailure: Boolean = false
        private set

    companion object {
        private val lock = Any()
        private val secretPattern = Regex(
            """(?i)(-----BEGIN [^-]*PRIVATE KEY-----[\s\S]*?-----END [^-]*PRIVATE KEY-----|(?:token|password|authorization|adbkey)\s*[:=]\s*[^\s]+|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})"""
        )
    }

    private fun clean(value: String): String =
        secretPattern.replace(value, "[REDACTED]").replace("\r", "\\r").replace("\n", "\\n")

    private fun append(name: String, bytes: ByteArray) {
        FileOutputStream(File(directory, name), true).use {
            it.write(bytes)
            it.fd.sync()
        }
    }

    private fun record(block: () -> Unit): Boolean = synchronized(lock) {
        try {
            prepareStorage()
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
        val line = "${stamp()} $safe\n".toByteArray(Charsets.UTF_8)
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
            val line = "${stamp()} $direction count=$count $detail\n".toByteArray(Charsets.UTF_8)
            append("Complete_Session.txt", line)
            append("Operations.txt", line)
        }
    }
}
