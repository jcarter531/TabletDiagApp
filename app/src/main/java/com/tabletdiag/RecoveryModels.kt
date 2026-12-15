package com.tabletdiag

import java.util.Collections

enum class RecoveryActionType {
    RESTART_INTERNAL_SERVICE,
    REFRESH_DETECTION_AND_PERMISSIONS,
    RELEASE_STALE_CONNECTION,
    REINITIALIZE_ENGINE,
    CLEAR_INVALID_SESSION,
    REBUILD_CACHE,
    RECOVER_LOGGING_OR_STORAGE,
    RETRY_NON_DESTRUCTIVE_INIT
}

enum class RecoveryOutcome {
    SUCCEEDED_VERIFIED,
    DEFERRED_COOLDOWN,
    BLOCKED_MAX_RETRIES,
    BLOCKED_UNSAFE_OR_DESTRUCTIVE,
    BLOCKED_UNCERTAIN_WRITE_PENDING,
    FAILED_ESCALATED_MANUAL
}

data class RecoveryPolicy(
    val maxRetriesPerIncident: Int = 3,
    val baseBackoffMs: Long = 1_000L,
    val maxBackoffMs: Long = 30_000L,
    val cooldownWindowMs: Long = 60_000L
) {
    init {
        require(maxRetriesPerIncident in 1..3)
        require(baseBackoffMs > 0 && maxBackoffMs >= baseBackoffMs)
        require(cooldownWindowMs >= 0)
    }
}

/** Sanitized metadata only; never store command payloads or credentials. */
data class RecoveryAttemptRecord(
    val incidentId: String,
    val actionType: RecoveryActionType,
    val outcome: RecoveryOutcome,
    val attemptNumber: Int,
    val startedEpochMs: Long,
    val completedEpochMs: Long,
    val nextEligibleEpochMs: Long? = null,
    val healthVerified: Boolean = false,
    val summarySanitized: String = ""
) {
    init {
        require(attemptNumber >= 0)
        require(outcome != RecoveryOutcome.SUCCEEDED_VERIFIED || healthVerified)
    }
}

/** A missing clean shutdown timestamp indicates an incomplete session, not proof of a crash. */
data class CrashSessionMarker(
    val sessionId: String,
    val startedEpochMs: Long,
    val cleanShutdownEpochMs: Long? = null,
    val wasIncompletePriorSession: Boolean = false,
    val lastActiveStage: String? = null,
    val crashSummarySanitized: String? = null
)

/** Defensive copies prevent callers from mutating published recovery state. */
class RecoverySnapshot(
    attempts: List<RecoveryAttemptRecord> = emptyList(),
    retryCounts: Map<String, Int> = emptyMap(),
    nextEligibleEpochMs: Map<String, Long> = emptyMap(),
    manualEscalationIncidentIds: Set<String> = emptySet(),
    val crashSessionMarker: CrashSessionMarker? = null,
    val uncertainInFlightOperationId: String? = null
) {
    val attempts: List<RecoveryAttemptRecord> =
        Collections.unmodifiableList(ArrayList(attempts))
    val retryCounts: Map<String, Int> =
        Collections.unmodifiableMap(LinkedHashMap(retryCounts))
    val nextEligibleEpochMs: Map<String, Long> =
        Collections.unmodifiableMap(LinkedHashMap(nextEligibleEpochMs))
    val manualEscalationIncidentIds: Set<String> =
        Collections.unmodifiableSet(LinkedHashSet(manualEscalationIncidentIds))
}
