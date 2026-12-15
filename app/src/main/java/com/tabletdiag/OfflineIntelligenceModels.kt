package com.tabletdiag

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

const val OFFLINE_INTELLIGENCE_SCHEMA_VERSION = 3

enum class IntelligenceIntegrityStatus {
    VALID_VERIFIED, MIGRATED_LEGACY, QUARANTINED_CHECKSUM_MISMATCH,
    REJECTED_SCHEMA_UNSUPPORTED
}

private fun <T> offlineList(values: List<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))
private fun <T> offlineSet(values: Set<T>): Set<T> =
    Collections.unmodifiableSet(LinkedHashSet(values))

/** Historical metadata only. A checksum detects corruption, not authenticity. */
class DeviceFingerprintRecord(
    val fingerprintId: String,
    val schemaVersion: Int = OFFLINE_INTELLIGENCE_SCHEMA_VERSION,
    val vidPid: String?,
    val adapterIdentity: String?,
    val downstreamTargetFamily: String?,
    val firmwareVersion: String?,
    val verifiedProtocolName: String?,
    val candidateFraming: String?,
    val verifiedFraming: String?,
    verifiedCommandIds: Set<String>,
    capabilities: Set<String>,
    knownErrorSignatures: List<String>,
    recoveryProcedures: List<String>,
    val evidenceProvenance: String,
    limitations: List<String>,
    val recordSha256: String,
    val updatedEpochMs: Long,
    val requiresCurrentSessionRevalidation: Boolean = true
) {
    val verifiedCommandIds = offlineSet(verifiedCommandIds)
    val capabilities = offlineSet(capabilities)
    val knownErrorSignatures = offlineList(knownErrorSignatures)
    val recoveryProcedures = offlineList(recoveryProcedures)
    val limitations = offlineList(limitations)

    init {
        require(fingerprintId.isNotBlank())
        require(requiresCurrentSessionRevalidation)
        require(schemaVersion > 0 && updatedEpochMs >= 0)
    }

    /** Canonical binary encoding v1: fixed field order, signed big-endian
     * lengths, UTF-8 strings, null length -1, sorted sets, ordered lists.
     * Includes every record field except the checksum itself.
     * Unsupported schema versions must be rejected by the persistence layer.
     */
    fun computeCanonicalSha256(): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun field(value: String?) {
                if (value == null) out.writeInt(-1)
                else {
                    val encoded = value.toByteArray(Charsets.UTF_8)
                    out.writeInt(encoded.size)
                    out.write(encoded)
                }
            }
            fun fields(values: Collection<String>) {
                out.writeInt(values.size)
                values.forEach { field(it) }
            }
            field("StudioBox.DeviceFingerprintRecord.canonical.v1")
            field(fingerprintId)
            out.writeInt(schemaVersion)
            field(vidPid)
            field(adapterIdentity)
            field(downstreamTargetFamily)
            field(firmwareVersion)
            field(verifiedProtocolName)
            field(candidateFraming)
            field(verifiedFraming)
            fields(verifiedCommandIds.sorted())
            fields(capabilities.sorted())
            fields(knownErrorSignatures)
            fields(recoveryProcedures)
            field(evidenceProvenance)
            fields(limitations)
            out.writeLong(updatedEpochMs)
            out.writeBoolean(requiresCurrentSessionRevalidation)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }
}

/** Current-session evidence is metadata, never a write permission. */
class SessionRevalidatedProfile(
    val record: DeviceFingerprintRecord,
    val sessionId: String,
    val generation: Long,
    val authorizationEpoch: Long,
    val revalidatedEpochMs: Long,
    val grantsWriteAuthorization: Boolean = false
) {
    init {
        require(!grantsWriteAuthorization)
        require(sessionId.isNotBlank())
        require(generation >= 0 && authorizationEpoch >= 0 && revalidatedEpochMs >= 0)
        require(record.schemaVersion == OFFLINE_INTELLIGENCE_SCHEMA_VERSION)
        require(record.recordSha256.equals(record.computeCanonicalSha256(), ignoreCase = true))
    }
}

/** Sanitized is a producer assertion; import must independently validate content. */
class IntelligenceBackupBundle(
    val schemaVersion: Int,
    val exportedEpochMs: Long,
    records: List<DeviceFingerprintRecord>,
    val bundleSha256: String,
    val sanitized: Boolean = true
) {
    val records = offlineList(records)
    init {
        require(schemaVersion > 0 && exportedEpochMs >= 0)
        require(this.records.map { it.fingerprintId }.distinct().size == this.records.size)
    }
}

class OfflineIntelligenceSnapshot(
    records: List<DeviceFingerprintRecord>,
    val activeRevalidatedProfile: SessionRevalidatedProfile?,
    val quarantinedCount: Int,
    val schemaVersion: Int,
    val generatedEpochMs: Long
) {
    val records = offlineList(records)
    init {
        require(quarantinedCount >= 0 && schemaVersion > 0 && generatedEpochMs >= 0)
        require(this.records.map { it.fingerprintId }.distinct().size == this.records.size)
        require(activeRevalidatedProfile == null || this.records.any {
            it.fingerprintId == activeRevalidatedProfile.record.fingerprintId &&
                it.computeCanonicalSha256() == activeRevalidatedProfile.record.computeCanonicalSha256() &&
                it.recordSha256.equals(activeRevalidatedProfile.record.recordSha256, ignoreCase = true)
        })
    }
}
