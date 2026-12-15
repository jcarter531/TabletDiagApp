package com.tabletdiag

import java.util.Collections

enum class ProtocolVerificationStatus {
    UNKNOWN, CANDIDATE_BRIDGE_DERIVED, CANDIDATE_PATTERN_MATCHED,
    SESSION_VERIFIED, REJECTED_MALFORMED
}

enum class FrameEncodingFormat {
    ASCII_LINE, UTF8_TEXT, BINARY_HEX, JSON_STRUCTURED, KEY_VALUE_TELEMETRY,
    AT_COMMAND_SET, SCPI_INSTRUMENT, MODBUS_LIKE_BINARY, UNKNOWN_RAW
}

enum class ProtocolConfidenceTier {
    NONE, LOW_HEURISTIC, MEDIUM_STRUCTURAL, HIGH_SESSION_VALIDATED
}

private fun <T> protocolFrozenList(values: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))

private fun <K,V> protocolFrozenMap(values: Map<K,V>): Map<K,V> =
    Collections.unmodifiableMap(LinkedHashMap(values))

/** Evidence metadata only. No authorization or protocol execution capability.
 * Producers must independently validate session evidence before assigning SESSION_VERIFIED.
 */
class ProtocolSignatureObservation(
    val observationId: String,
    val sessionId: String,
    val generation: Long,
    val protocolName: String,
    val encodingFormat: FrameEncodingFormat,
    val verificationStatus: ProtocolVerificationStatus,
    val confidenceTier: ProtocolConfidenceTier,
    val appliedFraming: String?,
    val candidateFraming: String?,
    val verifiedFraming: String?,
    val delimiterSummary: String,
    val commandStructureSummary: String,
    decodedFields: Map<String, String>,
    detectedErrorIndicators: List<String>,
    val evidenceByteCount: Int,
    val observedEpochMs: Long
) {
    val decodedFields: Map<String, String> = protocolFrozenMap(decodedFields)
    val detectedErrorIndicators: List<String> = protocolFrozenList(detectedErrorIndicators)

    init {
        require(observationId.isNotBlank() && sessionId.isNotBlank())
        require(generation >= 0 && evidenceByteCount >= 0 && observedEpochMs >= 0)
        require(verifiedFraming == null ||
            (verificationStatus == ProtocolVerificationStatus.SESSION_VERIFIED && evidenceByteCount > 0))
        require(verificationStatus != ProtocolVerificationStatus.SESSION_VERIFIED || evidenceByteCount > 0)
        require(confidenceTier != ProtocolConfidenceTier.HIGH_SESSION_VALIDATED ||
            verificationStatus == ProtocolVerificationStatus.SESSION_VERIFIED)
    }
}

/** Decoded presentation of received evidence, never a synthesized device reply.
 * The decoder is responsible for bounding and sanitizing displayed fields.
 */
class DecodedResponseSummary(
    val observationId: String,
    val sessionId: String,
    val generation: Long,
    val encodingFormat: FrameEncodingFormat,
    val verificationStatus: ProtocolVerificationStatus,
    val humanReadableSummary: String,
    decodedFields: Map<String, String>,
    detectedErrorIndicators: List<String>,
    val evidenceByteCount: Int,
    val observedEpochMs: Long
) {
    val decodedFields: Map<String, String> = protocolFrozenMap(decodedFields)
    val detectedErrorIndicators: List<String> = protocolFrozenList(detectedErrorIndicators)

    init {
        require(observationId.isNotBlank() && sessionId.isNotBlank())
        require(generation >= 0 && evidenceByteCount >= 0 && observedEpochMs >= 0)
        require(verificationStatus != ProtocolVerificationStatus.SESSION_VERIFIED || evidenceByteCount > 0)
    }
}

/** Current-session-only immutable publication. Counts refer to distinct protocol names
 * in each evidence category; a verified name is not also counted as a candidate.
 */
class ProtocolAnalysisSnapshot(
    val activeSessionId: String?,
    val activeGeneration: Long?,
    observations: List<ProtocolSignatureObservation>,
    val latestDecodedSummary: DecodedResponseSummary?,
    val verifiedProtocolCount: Int,
    val candidateProtocolCount: Int,
    val generatedEpochMs: Long
) {
    val observations: List<ProtocolSignatureObservation> = protocolFrozenList(observations)

    init {
        require((activeSessionId == null) == (activeGeneration == null))
        require(activeSessionId == null || activeSessionId.isNotBlank())
        require(activeGeneration == null || activeGeneration >= 0)
        require(generatedEpochMs >= 0)
        require(this.observations.all { it.sessionId == activeSessionId && it.generation == activeGeneration })
        require(this.observations.map { it.observationId }.distinct().size == this.observations.size)
        require(latestDecodedSummary == null ||
            (latestDecodedSummary.sessionId == activeSessionId && latestDecodedSummary.generation == activeGeneration &&
                this.observations.any { it.observationId == latestDecodedSummary.observationId &&
                    it.encodingFormat == latestDecodedSummary.encodingFormat &&
                    it.verificationStatus == latestDecodedSummary.verificationStatus &&
                    it.evidenceByteCount == latestDecodedSummary.evidenceByteCount }))
        val verified = this.observations.filter {
            it.verificationStatus == ProtocolVerificationStatus.SESSION_VERIFIED
        }.map { it.protocolName }.toSet()
        val candidates = this.observations.filter {
            it.verificationStatus == ProtocolVerificationStatus.CANDIDATE_BRIDGE_DERIVED ||
                it.verificationStatus == ProtocolVerificationStatus.CANDIDATE_PATTERN_MATCHED
        }.map { it.protocolName }.toSet() - verified
        require(verifiedProtocolCount == verified.size && candidateProtocolCount == candidates.size)
    }
}
