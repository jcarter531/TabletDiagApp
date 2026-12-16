package com.tabletdiag

import java.util.Collections

enum class FeatureWiringStatus {
    WIRED_OPERATIONAL,
    WIRED_GATED_BY_SESSION_OR_WRITEGATE,
    DEGRADED_MISSING_PREREQUISITE,
    UNWIRED_STUB_FORBIDDEN
}

/** Static audit evidence, not a live authorization or hardware readiness decision. */
data class FeatureAuditEntry(
    val featureId: String,
    val sectionRef: String,
    val displayName: String,
    val ownerComponentName: String,
    val wiringStatus: FeatureWiringStatus,
    val minimumRiskTier: OperationRiskTier,
    val requiresActiveSession: Boolean,
    val requiresWriteGateArm: Boolean,
    val unavailabilityExplanation: String,
    val evidenceSummary: String
) {
    init {
        require(listOf(featureId, sectionRef, displayName, ownerComponentName,
            unavailabilityExplanation, evidenceSummary).all { it.isNotBlank() })
    }

    /** Operational classification only; never grants permission to execute. */
    val isReady: Boolean
        get() = wiringStatus == FeatureWiringStatus.WIRED_OPERATIONAL &&
            !requiresActiveSession && !requiresWriteGateArm &&
            minimumRiskTier == OperationRiskTier.READ_ONLY
}

/** Immutable audit snapshot. Release readiness here means the specified zero-stub
 * criterion only; it does not certify completeness, hardware, or runtime authorization.
 */
class FeatureAccountabilityReport(
    val productIdentity: String,
    entries: List<FeatureAuditEntry>,
    val totalAuditedCount: Int,
    val wiredCount: Int,
    val gatedCount: Int,
    val stubViolationCount: Int,
    val isReleaseReady: Boolean,
    val generatedEpochMs: Long
) {
    val entries: List<FeatureAuditEntry> = Collections.unmodifiableList(ArrayList(entries))

    init {
        require(productIdentity.isNotBlank())
        require(generatedEpochMs >= 0)
        require(this.entries.map { it.featureId }.distinct().size == this.entries.size)
        require(totalAuditedCount == this.entries.size)
        require(wiredCount == this.entries.count { it.wiringStatus == FeatureWiringStatus.WIRED_OPERATIONAL })
        require(gatedCount == this.entries.count { it.wiringStatus == FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE })
        require(stubViolationCount == this.entries.count { it.wiringStatus == FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN })
        require(isReleaseReady == (stubViolationCount == 0 && totalAuditedCount > 0))
    }

    companion object {
        fun create(productIdentity: String, entries: List<FeatureAuditEntry>,
                   generatedEpochMs: Long): FeatureAccountabilityReport {
            val snapshot = ArrayList(entries)
            val wired = snapshot.count { it.wiringStatus == FeatureWiringStatus.WIRED_OPERATIONAL }
            val gated = snapshot.count { it.wiringStatus == FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE }
            val stubs = snapshot.count { it.wiringStatus == FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN }
            return FeatureAccountabilityReport(productIdentity, snapshot, snapshot.size,
                wired, gated, stubs, stubs == 0 && snapshot.isNotEmpty(), generatedEpochMs)
        }
    }
}
