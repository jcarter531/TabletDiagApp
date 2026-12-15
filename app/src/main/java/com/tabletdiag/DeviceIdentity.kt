package com.tabletdiag

import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Storage identity only; never use for hardware authorization. */
class DeviceIdentity private constructor(
    val vendorId: Int,
    val productId: Int,
    val model: String,
    val serialFingerprint: String?,
    val kind: Kind,
    val downstreamModel: String?,
    val downstreamFingerprint: String?,
    val stable: Boolean,
    val folderName: String
) {
    enum class Kind { USB_DEVICE, USB_BRIDGE, CONFIRMED_DOWNSTREAM }
    companion object {
        internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        internal fun safeSegment(value: String): String = value.replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('_', '-').take(40).ifEmpty { "Unknown" }
        private fun serialHash(value: String?): String? = value?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= 512 && it.lowercase(Locale.ROOT) !in setOf("unknown", "none", "null", "n/a", "123456", "0123456789") &&
                !it.all { c -> c == '0' || c == 'f' || c == 'F' }
        }?.let { digest(it) }

        /** connectionNonce must be unique per attachment and reused within that attachment.
         * serialUnique must be established by the caller, not assumed from descriptor presence.
         * A downstream model is accepted only after explicit confirmation by the caller.
         */
        fun usb(vendorId: Int, productId: Int, model: String?, serial: String?,
                serialUnique: Boolean, connectionNonce: UUID,
                bridge: Boolean = false, confirmedDownstreamModel: String? = null,
                confirmedDownstreamSerial: String? = null, downstreamSerialUnique: Boolean = false): DeviceIdentity {
            require(vendorId in 0..65535 && productId in 0..65535)
            val isBridge = bridge || (vendorId == 0x10c4 && productId == 0xea60)
            val downstream = confirmedDownstreamModel?.trim()?.takeIf { it.isNotEmpty() }
            require(downstream == null || isBridge)
            require(confirmedDownstreamSerial == null || downstream != null)
            val kind = if (downstream != null) Kind.CONFIRMED_DOWNSTREAM else if (isBridge) Kind.USB_BRIDGE else Kind.USB_DEVICE
            val serialId = serialHash(serial)
            val downstreamId = serialHash(confirmedDownstreamSerial)
            val stable = serialId != null && serialUnique &&
                (kind != Kind.CONFIRMED_DOWNSTREAM || (downstreamId != null && downstreamSerialUnique))
            val label = safeSegment(model.orEmpty())
            val downstreamLabel = downstream?.let { safeSegment(it) }
            val vidPid = "%04X_%04X".format(Locale.ROOT, vendorId, productId)
            val key = digest(listOf(vidPid, kind.name, serialId.orEmpty(), downstreamId.orEmpty(),
                if (stable) "" else connectionNonce.toString()).joinToString("|"))
            // Stable folder names do not depend on mutable product/model descriptors.
            val prefix = when(kind) {
                Kind.USB_DEVICE -> "USB"
                Kind.USB_BRIDGE -> "Bridge"
                Kind.CONFIRMED_DOWNSTREAM -> "Downstream"
            }
            val folder = "${prefix}_${vidPid}_${if(stable) "SN" else "ATTACH"}_$key"
            return DeviceIdentity(vendorId, productId, label, serialId, kind, downstreamLabel,
                downstreamId, stable, folder)
        }
    }
}

/** Metadata models; serialization and atomic persistence are handled by the storage registry. */
data class DeviceProfile(
    val identity: DeviceIdentity,
    val firstDetectedUtc: Instant,
    val lastConnectedUtc: Instant,
    val manufacturer: String? = null,
    val firmwareVersion: String? = null,
    val schemaVersion: Int = 1
) {
    companion object { const val FILE_NAME = "Device_Profile.json" }
    init { require(!lastConnectedUtc.isBefore(firstDetectedUtc)) }
}

data class SessionMetadata(
    val deviceFolder: String,
    val sessionId: UUID,
    val startedUtc: Instant,
    val connectionType: String,
    val endedUtc: Instant? = null,
    val schemaVersion: Int = 1
) {
    companion object { const val FILE_NAME = "Session_Metadata.json" }
    init {
        require(deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(connectionType.matches(Regex("[A-Za-z0-9_-]{1,32}")))
        require(endedUtc == null || !endedUtc.isBefore(startedUtc))
    }
}
