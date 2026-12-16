package com.tabletdiag

import java.util.Collections

enum class SecurityInvariantCategory {
    SESSION_AND_REVOCATION,
    UNCERTAIN_WRITE_NON_RETRY,
    BRIDGE_VS_DOWNSTREAM_TRUTHFULNESS,
    REPORT_SANITIZATION_AND_HASH,
    ZERO_STUB_RELEASE_READINESS
}

data class SecurityInvariantResult(
    val invariantId: String,
    val category: SecurityInvariantCategory,
    val description: String,
    val passed: Boolean,
    val evidenceSummary: String
) {
    init { require(listOf(invariantId, description, evidenceSummary).all { it.isNotBlank() }) }
}

class SecurityCertificationReport(
    val productIdentity: String,
    val allInvariantsPassed: Boolean,
    val checkedInvariantCount: Int,
    val passedCount: Int,
    val failedCount: Int,
    invariantResults: List<SecurityInvariantResult>,
    val generatedEpochMs: Long
) {
    val invariantResults: List<SecurityInvariantResult> =
        Collections.unmodifiableList(ArrayList(invariantResults))
    init {
        require(productIdentity.isNotBlank() && generatedEpochMs >= 0)
        require(this.invariantResults.map { it.invariantId }.distinct().size == this.invariantResults.size)
        require(checkedInvariantCount == this.invariantResults.size)
        require(passedCount == this.invariantResults.count { it.passed })
        require(failedCount == checkedInvariantCount - passedCount)
        require(allInvariantsPassed == (checkedInvariantCount > 0 && failedCount == 0))
    }
}

/** Read-only cross-subsystem snapshot consistency audit. No hardware operations,
 * authorization changes, retries, or fabricated observations. Run with producers
 * quiescent for a consistent certification snapshot. This is not a physical test.
 */
class SecurityCertificationEvaluator {
    suspend fun evaluate(
        sessionController: CentralSessionController,
        serviceRegistry: HardwareServiceRegistry,
        healthMonitor: SystemHealthMonitor,
        incidentEngine: IncidentDetectionEngine,
        recoverySupervisor: RecoverySupervisor,
        topologyEngine: HardwareTopologyEngine,
        protocolEngine: AdaptiveProtocolEngine,
        learningEngine: AdaptiveCommandLearningEngine,
        intelligenceDatabase: DeviceIntelligenceDatabase,
        dynamicControls: VerifiedDynamicControlManager,
        rollbackEngine: ConfigurationRollbackEngine,
        operationsSupport: OperationsSupportEngine,
        accountabilityEngine: FeatureAccountabilityAuditEngine,
        generatedEpochMs: Long
    ): SecurityCertificationReport {
        require(generatedEpochMs >= 0)
        val s = sessionController.state.value
        val registry = serviceRegistry.healthReports.value
        val health = healthMonitor.snapshot.value
        val incidents = incidentEngine.snapshot.value
        val recovery = recoverySupervisor.snapshot.value
        val topology = topologyEngine.snapshot.value
        val protocol = protocolEngine.snapshot.value
        val learning = learningEngine.snapshot.value
        val offline = intelligenceDatabase.intelligenceSnapshot.value
        val controls = dynamicControls.snapshot.value
        val audit = accountabilityEngine.latestReport.value
        val results = mutableListOf<SecurityInvariantResult>()
        val session = SecurityInvariantCategory.SESSION_AND_REVOCATION
        val uncertain = SecurityInvariantCategory.UNCERTAIN_WRITE_NON_RETRY
        val bridge = SecurityInvariantCategory.BRIDGE_VS_DOWNSTREAM_TRUTHFULNESS
        val report = SecurityInvariantCategory.REPORT_SANITIZATION_AND_HASH
        val stub = SecurityInvariantCategory.ZERO_STUB_RELEASE_READINESS
        val connected = s.connectionState == CentralConnectionState.CONNECTED
        val armed = s.authorizationState == CentralAuthorizationState.ARMED
        fun check(id: String, category: SecurityInvariantCategory, description: String, passed: Boolean) {
            results.add(SecurityInvariantResult(id, category, description, passed,
                if (passed) "Observed invariant satisfied." else "Invariant violated or required evidence missing."))
        }
        check("session-arm", session, "Armed session must be connected and identified",
            !armed || (connected && s.sessionId.isNotBlank() && !s.targetDeviceId.isNullOrBlank()))
        check("registry-identity", session, "Registry contains all engines with matching report identities",
            registry.keys == EngineId.values().toSet() && registry.all { (id, r) -> id == r.engineId })
        check("health-identity", session, "Health monitor contains all components with matching identities",
            health.records.keys == MonitoredComponentId.values().toSet() &&
                health.records.all { (id, r) -> id == r.componentId })
        check("incident-identity", uncertain, "Incident IDs unique and occurrence history bounded",
            incidents.incidents.map { it.incidentId }.distinct().size == incidents.incidents.size &&
                incidents.incidents.all { it.occurrenceCount > 0 && it.occurrenceTimestamps.size <= 50 })
        check("recovery-health", uncertain, "Successful recovery requires verified health",
            recovery.attempts.all { it.outcome != RecoveryOutcome.SUCCEEDED_VERIFIED || it.healthVerified })
        check("uncertain-session", uncertain, "Uncertain operation cannot coexist with armed session",
            s.uncertainInFlightOperationId == null || !armed)
        check("uncertain-recovery", uncertain, "Recovery must retain current uncertain operation marker",
            s.uncertainInFlightOperationId == null ||
                recovery.uncertainInFlightOperationId == s.uncertainInFlightOperationId)
        check("topology-bridge", bridge, "Bridge is never a verified downstream target",
            topology.nodes.none { it.role == TopologyNodeRole.USB_UART_BRIDGE && it.isVerifiedDownstreamTarget } &&
                topology.nodes.filter { it.isVerifiedDownstreamTarget }.all {
                    it.role == TopologyNodeRole.DOWNSTREAM_TARGET && it.evidenceBasis == EvidenceBasis.VERIFIED_SESSION })
        check("protocol-candidate", bridge, "Bridge-derived candidate has no verified framing",
            protocol.observations.filter { it.verificationStatus == ProtocolVerificationStatus.CANDIDATE_BRIDGE_DERIVED }
                .all { it.verifiedFraming == null })
        check("protocol-session", session, "Verified protocol evidence belongs to current connected session",
            protocol.observations.filter { it.verificationStatus == ProtocolVerificationStatus.SESSION_VERIFIED }
                .all { connected && it.sessionId == s.sessionId && it.generation == s.generation })
        check("learning-session", session, "Revalidated commands belong to current connected session",
            learning.templates.filter { it.verificationState == CommandVerificationState.SESSION_REVALIDATED }
                .all { connected && it.lastValidatedSessionId == s.sessionId && it.lastValidatedGeneration == s.generation })
        val profile = offline.activeRevalidatedProfile
        check("offline-authorization", session, "Offline profile cannot grant write authorization",
            profile == null || (!profile.grantsWriteAuthorization && connected &&
                profile.sessionId == s.sessionId && profile.generation == s.generation))
        check("dynamic-session", session, "Ready controls belong to current session and mutating controls require arm",
            controls.controls.filter { it.availabilityStatus == ControlAvailabilityStatus.READY_AUTHORIZED }
                .all { connected && it.sessionId == s.sessionId && it.generation == s.generation &&
                    it.targetIdentity == s.targetDeviceId && (it.riskTier == OperationRiskTier.READ_ONLY || armed) })
        val snapshots = rollbackEngine.listSnapshots()
        check("rollback-integrity", report, "Stored configuration snapshots verify integrity",
            snapshots.all { rollbackEngine.verifySnapshotIntegrity(it) })
        val sanitized = operationsSupport.generateSanitizedReport("certification", generatedEpochMs,
            "synthetic-sensitive-topology", "Healthy", listOf("synthetic-sensitive-incident"))
        check("report-redaction", report, "Synthetic sensitive test strings are redacted and report hash verifies",
            sanitized.redactionApplied && sanitized.topologySummary == "[REDACTED]" &&
                sanitized.healthSummary == "Healthy" && sanitized.incidentSummaries == listOf("[REDACTED]") &&
                sanitized.verifyChecksum())
        check("audit-zero-stub", stub, "Nonempty accountability report has zero stub violations",
            audit != null && audit.totalAuditedCount > 0 && audit.stubViolationCount == 0 && audit.isReleaseReady)
        check("audit-gating", stub, "Operational audit entries respect current session and arm prerequisites",
            audit != null && audit.entries.filter { it.wiringStatus == FeatureWiringStatus.WIRED_OPERATIONAL }
                .all { (!it.requiresActiveSession || connected) &&
                    (!(it.requiresWriteGateArm || it.minimumRiskTier != OperationRiskTier.READ_ONLY) || (connected && armed)) })
        check("session-stability", session, "Session did not change during evaluation",
            sessionController.state.value == s)
        val passed = results.count { it.passed }
        return SecurityCertificationReport(STUDIOBOX_PRODUCT_NAME, passed == results.size,
            results.size, passed, results.size - passed, results, generatedEpochMs)
    }
}
