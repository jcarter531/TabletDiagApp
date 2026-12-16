package com.tabletdiag

import java.util.Collections
import java.security.MessageDigest
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

enum class SnapshotScope {
    DEVICE_CONFIGURATION, FIRMWARE_METADATA_AND_LAYOUT, PARTITION_TABLE_AND_HEADERS, WORKSPACE_PREFERENCES
}

enum class RollbackEligibility {
    ELIGIBLE_WITH_CONFIRMATION, BLOCKED_DISARMED, BLOCKED_TARGET_OR_FIRMWARE_MISMATCH,
    BLOCKED_CHECKSUM_INVALID, BLOCKED_UNCERTAIN_WRITE_PENDING, NON_REVERSIBLE_HARDWARE_STATE
}

private fun snapshotIdentity(value: String) =
    value.isNotBlank() && value.none { it.isISOControl() }

private fun snapshotDigest(value: String) = value.matches(Regex("[0-9a-f]{64}"))

/** Immutable metadata snapshot; not proof that hardware state can be restored. */
class ConfigurationSnapshotRecord(
    val snapshotId: String,
    val scope: SnapshotScope,
    val targetIdentity: String,
    val firmwareVersion: String,
    val sessionId: String,
    val generation: Long,
    val capturedEpochMs: Long,
    entries: Map<String, String>,
    val canonicalSha256: String,
    limitations: List<String>
) {
    val entries: Map<String, String> = Collections.unmodifiableMap(LinkedHashMap(entries))
    val limitations: List<String> = Collections.unmodifiableList(ArrayList(limitations))

    init {
        require(listOf(snapshotId, targetIdentity, firmwareVersion, sessionId).all(::snapshotIdentity))
        require(generation >= 0 && capturedEpochMs >= 0)
        require(this.entries.keys.all(::snapshotIdentity))
        require(this.limitations.all(::snapshotIdentity))
        require(snapshotDigest(canonicalSha256))
    }

    fun computeCanonicalSha256(): String = canonicalSha256(
        snapshotId, scope, targetIdentity, firmwareVersion, sessionId, generation,
        capturedEpochMs, entries, limitations
    )

    fun verifyChecksum(): Boolean = MessageDigest.isEqual(
        canonicalSha256.toByteArray(Charsets.US_ASCII),
        computeCanonicalSha256().toByteArray(Charsets.US_ASCII)
    )

    companion object {
        /** Versioned, length-prefixed UTF-16 code units preserve every String exactly.
         * Map order is canonical; limitation list order is preserved.
         */
        fun canonicalSha256(
            snapshotId: String, scope: SnapshotScope, targetIdentity: String,
            firmwareVersion: String, sessionId: String, generation: Long,
            capturedEpochMs: Long, entries: Map<String, String>, limitations: List<String>
        ): String {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun field(s: String) {
                    out.writeInt(s.length)
                    out.writeChars(s)
                }
                field("StudioBox.ConfigurationSnapshot.v1")
                field(snapshotId)
                field(scope.name)
                field(targetIdentity)
                field(firmwareVersion)
                field(sessionId)
                out.writeLong(generation)
                out.writeLong(capturedEpochMs)
                val sorted = entries.toSortedMap()
                out.writeInt(sorted.size)
                sorted.forEach { (key, value) -> field(key); field(value) }
                out.writeInt(limitations.size)
                limitations.forEach { field(it) }
            }
            return MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun create(
            snapshotId: String, scope: SnapshotScope, targetIdentity: String,
            firmwareVersion: String, sessionId: String, generation: Long,
            capturedEpochMs: Long, entries: Map<String, String>, limitations: List<String> = emptyList()
        ): ConfigurationSnapshotRecord {
            val frozenEntries = LinkedHashMap(entries)
            val frozenLimitations = ArrayList(limitations)
            val digest = canonicalSha256(snapshotId, scope, targetIdentity, firmwareVersion,
                sessionId, generation, capturedEpochMs, frozenEntries, frozenLimitations)
            return ConfigurationSnapshotRecord(snapshotId, scope, targetIdentity, firmwareVersion,
                sessionId, generation, capturedEpochMs, frozenEntries, digest, frozenLimitations)
        }
    }
}

class SnapshotDiffReport(
    addedKeys: Set<String>, removedKeys: Set<String>, changedKeys: Set<String>,
    val summary: String
) {
    val addedKeys: Set<String> = Collections.unmodifiableSet(LinkedHashSet(addedKeys.sorted()))
    val removedKeys: Set<String> = Collections.unmodifiableSet(LinkedHashSet(removedKeys.sorted()))
    val changedKeys: Set<String> = Collections.unmodifiableSet(LinkedHashSet(changedKeys.sorted()))

    init {
        require(snapshotIdentity(summary))
        require((this.addedKeys + this.removedKeys + this.changedKeys).all(::snapshotIdentity))
        require(this.addedKeys.intersect(this.removedKeys).isEmpty())
        require(this.addedKeys.intersect(this.changedKeys).isEmpty())
        require(this.removedKeys.intersect(this.changedKeys).isEmpty())
    }
}

/** Planning only. Eligibility never grants authorization or consumes confirmation. */
class RollbackPreflightPlan(
    val snapshot: ConfigurationSnapshotRecord,
    val targetIdentity: String,
    val firmwareVersion: String,
    val eligibility: RollbackEligibility,
    val riskTier: OperationRiskTier = OperationRiskTier.NON_VOLATILE_WRITE,
    val requiresExplicitConfirmation: Boolean = true
) {
    init {
        require(snapshotIdentity(targetIdentity) && snapshotIdentity(firmwareVersion))
        require(riskTier == OperationRiskTier.NON_VOLATILE_WRITE ||
            riskTier == OperationRiskTier.DESTRUCTIVE_RECOVERY)
        require(requiresExplicitConfirmation)
        if (eligibility == RollbackEligibility.ELIGIBLE_WITH_CONFIRMATION) {
            require(snapshot.verifyChecksum())
            require(snapshot.targetIdentity == targetIdentity && snapshot.firmwareVersion == firmwareVersion)
        }
    }
}
