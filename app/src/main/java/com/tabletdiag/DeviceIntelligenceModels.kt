package com.tabletdiag

import java.time.Instant
import java.util.UUID

/** Intelligence is descriptive metadata, never an authorization credential. */
enum class IntelligenceEvidenceTier {
    Documented, PassiveStringMatch, ObservedResponse, ExecutionVerified, UnverifiedCandidate
}
enum class IntelligenceConfidence { Unknown, Candidate, Documented, Observed, Verified }
enum class IntelligenceTransport { USB, USB_SERIAL, BLE, ADB, FASTBOOT, OFFLINE }
enum class IntelligenceEffect { READ_ONLY, MODIFICATION, UNKNOWN }

data class IntelligenceEvidence(
    val tier: IntelligenceEvidenceTier,
    val source: String,
    val observedAt: Instant? = null,
    val sessionId: UUID? = null,
    val firmwareSha256: String? = null,
    val sourceOffset: Long? = null,
    val responseSha256: String? = null
) {
    init {
        require(source.isNotBlank() && source.length <= 512 && source.none { it.isISOControl() })
        require(sourceOffset == null || sourceOffset >= 0)
        require(listOfNotNull(firmwareSha256,responseSha256).all { it.matches(Regex("[a-f0-9]{64}")) })
        if (tier == IntelligenceEvidenceTier.ObservedResponse || tier == IntelligenceEvidenceTier.ExecutionVerified)
            require(sessionId != null && observedAt != null && responseSha256 != null)
    }
}

data class IntelligenceEndpoint(val address: Int, val transferType: Int, val maxPacketSize: Int) {
    init { require(address in 0..255 && transferType in 0..3 && maxPacketSize in 1..65535) }
    val inbound: Boolean get() = address and 128 != 0
}
data class IntelligenceUsbInterface(
    val id: Int, val interfaceClass: Int, val subclass: Int, val protocol: Int,
    val endpoints: List<IntelligenceEndpoint>
) {
    init {
        require(listOf(id,interfaceClass,subclass,protocol).all { it in 0..255 })
        require(endpoints.size <= 32 && endpoints.map { it.address }.distinct().size == endpoints.size)
    }
}
data class IntelligenceGattCharacteristic(val uuid: UUID, val properties: Int) {
    init { require(properties in 0..255) }
}
data class IntelligenceGattService(val uuid: UUID, val characteristics: List<IntelligenceGattCharacteristic>) {
    init { require(characteristics.size <= 128) }
}
data class IntelligenceTarget(
    val storageFolder: String,
    val model: String?,
    val fingerprint: String?,
    val confidence: IntelligenceConfidence
) {
    init {
        require(storageFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(model == null || (model.length in 1..256 && model.none { it.isISOControl() }))
        require(fingerprint == null || fingerprint.matches(Regex("[a-f0-9]{64}")))
    }
}
data class IntelligenceFraming(
    val framing: SerialBleConnectionEngine.Framing?,
    val confidence: IntelligenceConfidence,
    val evidence: List<IntelligenceEvidence> = emptyList(),
    val limitations: List<String> = emptyList()
) {
    init {
        framing?.validate()
        require(framing != null || confidence == IntelligenceConfidence.Unknown)
        require(confidence == IntelligenceConfidence.Unknown || evidence.isNotEmpty())
        require(evidence.size <= 64 && limitations.size <= 32 && limitations.all { it.length <= 512 })
    }
}
data class HardwareIntelligenceProfile(
    val adapter: IntelligenceTarget?,
    val downstream: IntelligenceTarget?,
    val directDevice: IntelligenceTarget?,
    val vendorId: Int?,
    val productId: Int?,
    val usbInterfaces: List<IntelligenceUsbInterface> = emptyList(),
    val gattServices: List<IntelligenceGattService> = emptyList(),
    val transportCandidates: Set<IntelligenceTransport> = emptySet(),
    val framing: IntelligenceFraming = IntelligenceFraming(null,IntelligenceConfidence.Unknown),
    val limitations: List<String> = emptyList()
) {
    init {
        require((adapter == null) != (directDevice == null))
        require(downstream == null || adapter != null)
        require(downstream == null || downstream.storageFolder != adapter?.storageFolder)
        require((vendorId == null) == (productId == null))
        require(listOfNotNull(vendorId,productId).all { it in 0..65535 })
        require(usbInterfaces.size <= 256 && gattServices.size <= 128 && limitations.size <= 32)
    }
}

enum class IntelligenceDecodeState { Recognized, Partial, Unknown }
data class IntelligenceDecodedField(
    val label: String, val value: String, val unit: String? = null,
    val confidence: IntelligenceConfidence
) {
    init {
        require(label.length in 1..128 && value.length <= 4096 && (unit?.length ?: 0) <= 32)
        require(confidence != IntelligenceConfidence.Unknown)
    }
}
/** No raw payload or credential storage in this record. Unknown bytes remain unknown. */
data class IntelligenceDecodedResponse(
    val state: IntelligenceDecodeState,
    val fields: List<IntelligenceDecodedField>,
    val receivedBytes: Long,
    val unknownBytes: Long,
    val truncated: Boolean,
    val responseSha256: String?,
    val limitations: List<String> = emptyList()
) {
    init {
        require(receivedBytes >= 0 && unknownBytes in 0..receivedBytes)
        require(fields.size <= 256 && limitations.size <= 32)
        require(responseSha256 == null || responseSha256.matches(Regex("[a-f0-9]{64}")))
        if (state == IntelligenceDecodeState.Unknown) require(fields.isEmpty() && unknownBytes == receivedBytes)
        if (state == IntelligenceDecodeState.Recognized) require(unknownBytes == 0L && !truncated)
    }
}

enum class IntelligenceControlKind { BUTTON, DROPDOWN, SWITCH }
data class IntelligenceChoice(val id: String, val label: String) {
    init { require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")) && label.length in 1..128) }
}
/** Opaque operation IDs resolve through a trusted runtime registry, not arbitrary wire bytes. */
data class IntelligenceControlSpec(
    val operationId: String,
    val label: String,
    val description: String,
    val kind: IntelligenceControlKind,
    val effect: IntelligenceEffect,
    val choices: List<IntelligenceChoice> = emptyList()
) {
    init {
        require(operationId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(label.length in 1..128 && description.length <= 512)
        require(choices.size <= 128 && choices.map { it.id }.distinct().size == choices.size)
        require(when(kind) {
            IntelligenceControlKind.BUTTON -> choices.isEmpty()
            IntelligenceControlKind.DROPDOWN -> choices.size >= 2
            IntelligenceControlKind.SWITCH -> choices.size == 2
        })
    }
    val requiresConfirmation: Boolean get() = effect != IntelligenceEffect.READ_ONLY
}

data class IntelligenceOperation(
    val control: IntelligenceControlSpec,
    val transport: IntelligenceTransport,
    val evidence: List<IntelligenceEvidence>,
    val firmwareSha256: String? = null,
    val needsRevalidation: Boolean = true
) {
    init {
        require(evidence.size in 1..64)
        require(firmwareSha256 == null || firmwareSha256.matches(Regex("[a-f0-9]{64}")))
    }
    // This is evidence readiness only. Runtime policy, session and confirmation are mandatory.
    val hasExecutionEvidence: Boolean get() = !needsRevalidation &&
        control.effect != IntelligenceEffect.UNKNOWN &&
        evidence.any { it.tier == IntelligenceEvidenceTier.ExecutionVerified }
}

/** Runtime identity from validated live responses, not a firmware image checksum.
 * Persisted identity is historical until independently revalidated in a new session.
 * Store a fingerprint of the serial/node ID rather than the raw identifier. */
data class VerifiedRuntimeIdentity(
    val targetModel: String,
    val firmwareVersion: String,
    val serialOrNodeFingerprint: String,
    val verifiedAt: Instant,
    val sessionId: UUID
) {
    init {
        require(targetModel.isNotBlank() && targetModel.length <= 256 &&
            targetModel.none { it.isISOControl() })
        require(firmwareVersion.isNotBlank() && firmwareVersion.length <= 256 &&
            firmwareVersion.none { it.isISOControl() })
        require(serialOrNodeFingerprint.matches(Regex("[a-f0-9]{64}")))
    }
}

data class DeviceIntelligenceRecord(
    val deviceFolder: String,
    val firmwareSha256: String?,
    val hardware: HardwareIntelligenceProfile,
    val operations: List<IntelligenceOperation>,
    val updatedAt: Instant,
    val schemaVersion: Int = CURRENT_SCHEMA,
    val runtimeIdentity: VerifiedRuntimeIdentity? = null
) {
    companion object {
        const val FILE_NAME = "Device_Intelligence.json"
        const val CURRENT_SCHEMA = 1
    }
    init {
        require(schemaVersion == CURRENT_SCHEMA)
        require(deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(deviceFolder == (hardware.downstream ?: hardware.directDevice ?: hardware.adapter)?.storageFolder)
        require(firmwareSha256 == null || firmwareSha256.matches(Regex("[a-f0-9]{64}")))
        require(operations.size <= 512 && operations.map { it.control.operationId }.distinct().size == operations.size)
    }
    /** Unknown or changed firmware invalidates execution evidence readiness, never grants access. */
    fun forFirmware(observedSha256: String?, now: Instant): DeviceIntelligenceRecord {
        require(observedSha256 == null || observedSha256.matches(Regex("[a-f0-9]{64}")))
        val unchanged = observedSha256 != null && observedSha256 == firmwareSha256
        return copy(firmwareSha256 = observedSha256, updatedAt = now,
            operations = operations.map { operation ->
                if (unchanged && operation.firmwareSha256 == observedSha256) operation
                else operation.copy(needsRevalidation = true)
            })
    }
}
