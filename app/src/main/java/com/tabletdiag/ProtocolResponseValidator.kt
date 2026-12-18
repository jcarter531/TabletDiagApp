package com.tabletdiag

import java.security.MessageDigest
import java.util.UUID

/** Structural validation only. Call with bytes from the guarded live exchange.
 * A matching structure does not prove command effects, causality or firmware integrity. */
class ProtocolResponseValidator {
    enum class Signature { W960_VERSION, W960_SERIAL, W960_USB_CONFIG, W960_USAGE, CLI_USAGE }
    data class Match(val signature: Signature, val responseSha256: String,
        val value: String? = null)
    data class RuntimeIdentity(val deviceFolder: String, val session: UUID,
        val version: String, val serialFingerprint: String)
    class LocalFirmwareImage private constructor(val sha256: String) {
        companion object {
            fun read(file: java.io.File): LocalFirmwareImage {
                require(file.isFile)
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                return LocalFirmwareImage(digest.digest().joinToString("") {
                    "%02x".format(it.toInt() and 255)
                })
            }
        }
    }
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Exact success frame observed on a physical W960T (20-byte LF request,
     * 62-byte response). No extra or duplicated lines, partial prompts, or
     * alternative acknowledgement markers are accepted as identity evidence. */
    internal fun capturedW960Version(rx: ByteArray): Match? {
        if (rx.size !in 1..65536 || rx.any {
            val b = it.toInt() and 255
            b !in 32..126 && b !in setOf(10,13)
        }) return null
        val captured = Regex("""custom CheckVersion (A[0-9]{4}B[0-9]{4}) \(\[ATEdone\)\]\r\nW960T_MG12_ZB_app>""")
            .matchEntire(rx.toString(Charsets.US_ASCII)) ?: return null
        return Match(Signature.W960_VERSION,hash(rx),captured.groupValues[1])
    }

    /** Conservative candidate grammars; exact vendor response formats require capture validation.
     * Unknown commands, including sensor diagnostics with unknown effects, are excluded. */
    fun validate(command: String, rx: ByteArray, protocol: DiscoveryTransport): Match? {
        if (protocol !in setOf(DiscoveryTransport.USB_SERIAL, DiscoveryTransport.BLE_UART) ||
            rx.size !in 1..65536 || rx.any {
                val b = it.toInt() and 255
                b !in 32..126 && b !in setOf(9,10,13)
            }) return null
        val lines = rx.toString(Charsets.US_ASCII).lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty() || lines.any {
            Regex("(?i)^(error|err|fail(?:ed|ure)?|unknown command|invalid|unsupported|denied)(?:[ :].*|$)").matches(it)
        }) return null
        val prompt = "W960T_MG12_ZB_app>"
        val w960 = lines.last() == prompt
        val body = lines.filter { it != prompt && it != command && it != prompt + command &&
            it != prompt + " " + command }
        val digest = hash(rx)
        fun field(pattern: String, signature: Signature): Match? {
            if (!w960 || body.size != 1) return null
            val value = Regex(pattern).matchEntire(body.single())?.groupValues?.get(1) ?: return null
            return Match(signature,digest,value)
        }
        return when (command) {
            "Custom CheckVersion" -> capturedW960Version(rx) ?: field("(?i)(?:firmware version|version|CheckVersion)\\s*[:=]\\s*([A-Z0-9][A-Z0-9._-]{2,63})",Signature.W960_VERSION)
            "Custom readSN" -> field("(?i)(?:serial number|SN|readSN)\\s*[:=]\\s*([A-Z0-9][A-Z0-9_-]{3,63})",Signature.W960_SERIAL)
            "Custom usbConfigGet" -> field("(?i)(?:USB config|usbConfigGet)\\s*[:=]\\s*(0|1|enabled|disabled)",Signature.W960_USB_CONFIG)
            "Custom help", "custom ?", "help", "?" -> {
                if (body.isEmpty() || body.size > 512 || body.any {
                    !Regex("(?i)Usage: [A-Za-z0-9_?][A-Za-z0-9_? <>.\\-]{0,1023}").matches(it)
                }) null else Match(if (w960) Signature.W960_USAGE else Signature.CLI_USAGE,digest)
            }
            else -> null
        }
    }

    /** Identity metadata only, never a firmware-image digest or authorization.
     * Caller must establish both exchanges belong to the same active target/session. */
    fun runtimeIdentity(deviceFolder: String, session: UUID, versionRx: ByteArray,
        serialRx: ByteArray, protocol: DiscoveryTransport): RuntimeIdentity? {
        if (!deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
        val version = validate("Custom CheckVersion",versionRx,protocol)?.value ?: return null
        val serial = validate("Custom readSN",serialRx,protocol)?.value ?: return null
        return RuntimeIdentity(deviceFolder,session,version,hash(serial.toByteArray(Charsets.US_ASCII)))
    }
}
