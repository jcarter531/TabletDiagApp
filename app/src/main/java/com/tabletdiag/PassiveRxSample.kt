package com.tabletdiag

/** Keep only the classification of one RX chunk. A chunk may be part of a frame. */
internal class PassiveRxSample private constructor(
    private val binding: String, private val session: String, private val generation: Long,
    private val revision: Long, private val target: String, val transport: String,
    val format: FrameEncodingFormat, val status: ProtocolVerificationStatus, val size: Int
) {
    fun current(snapshot: CentralSessionSnapshot, owner: TransportOwnerObservation): Boolean =
        eligible(session, snapshot, owner) && generation == snapshot.generation &&
            binding == owner.bindingId && target == owner.targetDeviceId &&
            revision == owner.revision && transport == owner.transportType

    val label: String get() {
        val kind = when (format) {
            FrameEncodingFormat.AT_COMMAND_SET -> "AT command pattern"
            FrameEncodingFormat.KEY_VALUE_TELEMETRY -> "Key/value data"
            FrameEncodingFormat.JSON_STRUCTURED -> "JSON"
            FrameEncodingFormat.ASCII_LINE -> "ASCII text"
            FrameEncodingFormat.UTF8_TEXT -> "UTF-8 text"
            FrameEncodingFormat.BINARY_HEX -> "Binary data"
            FrameEncodingFormat.SCPI_INSTRUMENT -> "SCPI pattern"
            FrameEncodingFormat.MODBUS_LIKE_BINARY -> "Possible Modbus"
            FrameEncodingFormat.UNKNOWN_RAW -> "Unknown format"
        }
        return "RX sample · $size bytes · " + when (status) {
            ProtocolVerificationStatus.REJECTED_MALFORMED -> "Incomplete or malformed data"
            else -> "$kind · Unverified"
        }
    }

    companion object {
        const val LIMIT = 16384
        fun eligible(source: String?, snapshot: CentralSessionSnapshot, owner: TransportOwnerObservation) =
            !source.isNullOrBlank() && source == owner.sessionId && matchingSerialOwner(snapshot,owner) &&
                !owner.bindingId.isNullOrBlank() && !owner.targetDeviceId.isNullOrBlank() &&
                !snapshot.isOperationInFlight && snapshot.uncertainInFlightOperationId == null &&
                owner.activeWriteId == null && owner.uncertainWriteId == null

        suspend fun analyze(source: String?, snapshot: CentralSessionSnapshot,
            owner: TransportOwnerObservation, bytes: ByteArray): PassiveRxSample? {
            if (bytes.size !in 1..LIMIT || !eligible(source,snapshot,owner)) return null
            val engine = AdaptiveProtocolEngine(maxObservations = 1, maxFrameBytes = LIMIT)
            if (!engine.resetForSession(snapshot) || !engine.ingestFrame(snapshot.sessionId,
                    snapshot.generation, ProtocolFrameDirection.RX, bytes)) return null
            val result = engine.snapshot.value.latestDecodedSummary ?: return null
            if (result.verificationStatus == ProtocolVerificationStatus.SESSION_VERIFIED) return null
            return PassiveRxSample(checkNotNull(owner.bindingId),snapshot.sessionId,snapshot.generation,
                owner.revision,checkNotNull(owner.targetDeviceId),checkNotNull(owner.transportType),
                result.encodingFormat,result.verificationStatus,result.evidenceByteCount)
        }
    }
}
