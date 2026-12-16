package com.tabletdiag

import java.util.Collections
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory snapshot and preflight service. Inputs must come from verified backend
 * observations; this service neither reads nor writes hardware.
 */
class ConfigurationRollbackEngine(private val maxSnapshots: Int = 64) {
    init { require(maxSnapshots in 1..1024) }

    private val mutex = Mutex()
    private val snapshots = LinkedHashMap<String, ConfigurationSnapshotRecord>()
    private val uncertainTargets = mutableSetOf<String>()

    private fun identity(value: String) {
        require(value.isNotBlank() && value.none { it.isISOControl() })
    }

    suspend fun captureSnapshot(
        snapshotId: String, scope: SnapshotScope, targetIdentity: String,
        firmwareVersion: String, sessionId: String, generation: Long,
        capturedEpochMs: Long, entries: Map<String, String>,
        limitations: List<String> = emptyList()
    ): ConfigurationSnapshotRecord = mutex.withLock {
        require(snapshotId !in snapshots) { "Snapshot ID already retained" }
        val explicitLimitations = (limitations + listOf(
            "Metadata snapshot only; not a complete hardware backup.",
            "Non-reversible hardware, fuse and bootloader state cannot be restored by this snapshot.",
            "Live target, firmware, reversibility and authorization must be verified before rollback."
        )).distinct()
        val record = ConfigurationSnapshotRecord.create(
            snapshotId, scope, targetIdentity, firmwareVersion, sessionId,
            generation, capturedEpochMs, entries, explicitLimitations
        )
        snapshots[snapshotId] = record
        while (snapshots.size > maxSnapshots) {
            snapshots.remove(snapshots.keys.first())
        }
        record
    }

    suspend fun listSnapshots(): List<ConfigurationSnapshotRecord> = mutex.withLock {
        Collections.unmodifiableList(ArrayList(snapshots.values))
    }

    suspend fun getSnapshot(snapshotId: String): ConfigurationSnapshotRecord? = mutex.withLock {
        snapshots[snapshotId]
    }

    fun verifySnapshotIntegrity(record: ConfigurationSnapshotRecord): Boolean =
        record.verifyChecksum()

    fun computeSnapshotDiff(
        beforeSnapshot: ConfigurationSnapshotRecord,
        afterSnapshot: ConfigurationSnapshotRecord
    ): SnapshotDiffReport {
        require(verifySnapshotIntegrity(beforeSnapshot) && verifySnapshotIntegrity(afterSnapshot)) {
            "Snapshot checksum invalid"
        }
        require(beforeSnapshot.scope == afterSnapshot.scope &&
            beforeSnapshot.targetIdentity == afterSnapshot.targetIdentity) {
            "Snapshots must describe the same target and scope"
        }
        val before = beforeSnapshot.entries
        val after = afterSnapshot.entries
        val added = (after.keys - before.keys).toSortedSet()
        val removed = (before.keys - after.keys).toSortedSet()
        val changed = before.keys.intersect(after.keys)
            .filter { before[it] != after[it] }.toSortedSet()
        return SnapshotDiffReport(added, removed, changed,
            "Added: ${added.size}; removed: ${removed.size}; changed: ${changed.size}")
    }

    suspend fun markUncertainRollbackPending(targetIdentity: String) = mutex.withLock {
        identity(targetIdentity)
        uncertainTargets.add(targetIdentity)
        WriteGate.disarm()
        Unit
    }

    suspend fun isUncertainRollbackPending(targetIdentity: String): Boolean = mutex.withLock {
        identity(targetIdentity)
        targetIdentity in uncertainTargets
    }

    // Only a trusted recovery backend may supply independent manual verification.
    // No timer, retry, snapshot eviction or authorization change clears uncertainty.
    suspend fun clearUncertainRollbackAfterManualVerification(
        targetIdentity: String, verificationEvidence: String,
        independentlyVerified: Boolean
    ): Boolean = mutex.withLock {
        identity(targetIdentity)
        identity(verificationEvidence)
        if (!independentlyVerified) return@withLock false
        WriteGate.disarm()
        uncertainTargets.remove(targetIdentity)
    }

    /**
     * Reversibility and connection must be independently established by the caller.
     * Metadata/layout and partition/header snapshots are inspection-only.
     * Eligibility is advisory; execution must recheck all gates and consume a
     * genuine single-use confirmation through the existing guarded backend.
     */
    suspend fun prepareRollbackPlan(
        snapshot: ConfigurationSnapshotRecord,
        targetIdentity: String,
        firmwareVersion: String,
        connected: Boolean,
        reversibleHardwareStateVerified: Boolean = false,
        uncertainWritePending: Boolean = false
    ): RollbackPreflightPlan = mutex.withLock {
        identity(targetIdentity)
        identity(firmwareVersion)
        val inspectionOnly = snapshot.scope == SnapshotScope.FIRMWARE_METADATA_AND_LAYOUT ||
            snapshot.scope == SnapshotScope.PARTITION_TABLE_AND_HEADERS
        val eligibility = when {
            !verifySnapshotIntegrity(snapshot) -> RollbackEligibility.BLOCKED_CHECKSUM_INVALID
            uncertainWritePending || targetIdentity in uncertainTargets ->
                RollbackEligibility.BLOCKED_UNCERTAIN_WRITE_PENDING
            snapshot.targetIdentity != targetIdentity || snapshot.firmwareVersion != firmwareVersion ->
                RollbackEligibility.BLOCKED_TARGET_OR_FIRMWARE_MISMATCH
            inspectionOnly || !reversibleHardwareStateVerified ->
                RollbackEligibility.NON_REVERSIBLE_HARDWARE_STATE
            !connected || !WriteGate.allowed(targetIdentity, true) ->
                RollbackEligibility.BLOCKED_DISARMED
            else -> RollbackEligibility.ELIGIBLE_WITH_CONFIRMATION
        }
        if (!connected || uncertainWritePending) WriteGate.disarm()
        RollbackPreflightPlan(snapshot, targetIdentity, firmwareVersion, eligibility,
            if (inspectionOnly) OperationRiskTier.DESTRUCTIVE_RECOVERY
            else OperationRiskTier.NON_VOLATILE_WRITE,
            requiresExplicitConfirmation = true)
    }
}
