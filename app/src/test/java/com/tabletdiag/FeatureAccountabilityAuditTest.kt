package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FeatureAccountabilityAuditTest {
    private val engine = FeatureAccountabilityAuditEngine()
    // Unit-test evidence only; not hardware observations or production wiring certification.
    private val ready = FeatureBackendEvidence(true, true, "Test wiring evidence", "Test prerequisite")
    private val degraded = FeatureBackendEvidence(true, false, "Test wiring evidence", "Missing prerequisite")
    private suspend fun audit(session: Boolean = false, armed: Boolean = false) =
        engine.runAccountabilityAudit(session, armed, 1234L)
    private fun FeatureAccountabilityReport.entry(id: String) = entries.single { it.featureId == id }
    private fun custom(id: String = "custom", risk: OperationRiskTier = OperationRiskTier.READ_ONLY,
                       session: Boolean = false, write: Boolean = false) =
        FeatureAuditEntry(id, "37", "Custom", "Test owner", FeatureWiringStatus.WIRED_OPERATIONAL,
            risk, session, write, "Test explanation", "Test evidence")
    private suspend fun rejects(block: suspend () -> Unit) {
        try { block(); fail("Expected IllegalArgumentException") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun exactClassifications() = runBlocking<Unit> {
        assertEquals(setOf("WIRED_OPERATIONAL", "WIRED_GATED_BY_SESSION_OR_WRITEGATE",
            "DEGRADED_MISSING_PREREQUISITE", "UNWIRED_STUB_FORBIDDEN"),
            FeatureWiringStatus.values().map { it.name }.toSet())
    }

    @Test fun completeBuiltinMatrix() = runBlocking<Unit> {
        val expected = setOf("HOME", "DEVICES", "TOOLS", "ACTIVITY", "HEALTH", "SETTINGS",
            "session-security", "service-registry", "health-monitor", "incident-detection",
            "safe-recovery", "crash-sentinel", "topology", "protocol-intelligence",
            "command-learning", "offline-intelligence", "dynamic-controls", "dynamic-control-write",
            "file-explorer", "firmware-manager", "memory-partitions", "usb-bulk-control",
            "otg-storage", "serial-hex", "adb-fastboot", "root-ethernet", "workspace-write",
            "configuration-snapshots", "rollback", "extension-packs", "dependency-manager",
            "sanitized-reports", "offline-help")
        val r = audit()
        assertEquals(33, r.totalAuditedCount)
        assertEquals(expected, r.entries.map { it.featureId }.toSet())
        assertTrue(r.entries.all { it.unavailabilityExplanation.isNotBlank() })
        assertEquals(STUDIOBOX_PRODUCT_NAME, r.productIdentity)
        assertEquals(1234L, r.generatedEpochMs)
    }

    @Test fun navigationTabs() = runBlocking<Unit> {
        val r = audit()
        for (id in listOf("HOME", "DEVICES", "TOOLS", "ACTIVITY", "HEALTH", "SETTINGS")) {
            assertFalse(r.entry(id).requiresActiveSession)
            assertFalse(r.entry(id).requiresWriteGateArm)
        }
    }

    @Test fun specializedWorkspaces() = runBlocking<Unit> {
        val r = audit()
        for (id in listOf("file-explorer", "firmware-manager", "memory-partitions", "usb-bulk-control",
            "otg-storage", "serial-hex", "adb-fastboot", "root-ethernet")) {
            assertEquals("SpecializedWorkspaceEngine", r.entry(id).ownerComponentName)
            assertTrue(r.entry(id).requiresActiveSession)
        }
    }

    @Test fun missingEvidenceIsStubEvenDisconnected() = runBlocking<Unit> {
        // Current engine explicitly treats absent evidence as a stub, not degraded.
        val r = audit()
        assertEquals(33, r.stubViolationCount)
        assertEquals(0, r.gatedCount)
        assertTrue(r.entries.all { it.wiringStatus == FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN })
        assertFalse(r.isReleaseReady)
    }

    @Test fun missingEvidenceIsStubEvenArmed() = runBlocking<Unit> {
        assertEquals(FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN, audit(true, true).entry("rollback").wiringStatus)
    }

    @Test fun explicitUnwiredEvidenceCannotHideBehindGate() = runBlocking<Unit> {
        engine.registerBackendEvidence("rollback", FeatureBackendEvidence(false, false, "Test absent wiring", "Unavailable"))
        assertEquals(FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN, audit().entry("rollback").wiringStatus)
    }

    @Test fun wiredReadyOfflineFeature() = runBlocking<Unit> {
        engine.registerBackendEvidence("HOME", ready)
        val r = audit()
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, r.entry("HOME").wiringStatus)
        assertTrue(r.entry("HOME").isReady)
        assertEquals(1, r.wiredCount)
    }

    @Test fun wiredMissingPrerequisiteIsDegraded() = runBlocking<Unit> {
        engine.registerBackendEvidence("HOME", degraded)
        val e = audit().entry("HOME")
        assertEquals(FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE, e.wiringStatus)
        assertEquals(degraded.limitation, e.unavailabilityExplanation)
        assertFalse(e.isReady)
    }

    @Test fun sessionGatingTransition() = runBlocking<Unit> {
        engine.registerBackendEvidence("file-explorer", ready)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit().entry("file-explorer").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, audit(true, false).entry("file-explorer").wiringStatus)
    }

    @Test fun writeGateTransition() = runBlocking<Unit> {
        engine.registerBackendEvidence("rollback", ready)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit(true, false).entry("rollback").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, audit(true, true).entry("rollback").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit(true, false).entry("rollback").wiringStatus)
    }

    @Test fun armedWithoutSessionStillGated() = runBlocking<Unit> {
        engine.registerBackendEvidence("rollback", ready)
        val e = audit(false, true).entry("rollback")
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, e.wiringStatus)
        assertTrue(e.unavailabilityExplanation.contains("active target session"))
    }

    @Test fun gatesPrecedeDegradedForWiredBackend() = runBlocking<Unit> {
        engine.registerBackendEvidence("rollback", degraded)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit(true, false).entry("rollback").wiringStatus)
        assertEquals(FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE, audit(true, true).entry("rollback").wiringStatus)
    }

    @Test fun nonReadRiskRequiresBothGates() = runBlocking<Unit> {
        engine.registerCustomFeatureAudit(custom(risk = OperationRiskTier.STATE_MUTATING))
        engine.registerBackendEvidence("custom", ready)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit(false, true).entry("custom").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE, audit(true, false).entry("custom").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, audit(true, true).entry("custom").wiringStatus)
        assertFalse(audit(true, true).entry("custom").isReady)
    }

    @Test fun zeroStubReleaseReadiness() = runBlocking<Unit> {
        for (e in audit().entries) engine.registerBackendEvidence(e.featureId, ready)
        val r = audit()
        assertEquals(0, r.stubViolationCount)
        assertTrue(r.gatedCount > 0)
        assertTrue(r.isReleaseReady)
        engine.clearBackendEvidence("HOME")
        assertFalse(audit().isReleaseReady)
    }

    @Test fun emptyReportNotReleaseReady() = runBlocking<Unit> {
        val r = FeatureAccountabilityReport.create("StudioBox 3.0", emptyList(), 0L)
        assertEquals(0, r.totalAuditedCount)
        assertFalse(r.isReleaseReady)
    }

    @Test fun reportRejectsFalseCountsAndReadiness() = runBlocking<Unit> {
        val e = custom().copy(wiringStatus = FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN)
        rejects { FeatureAccountabilityReport("StudioBox 3.0", listOf(e), 1, 0, 0, 1, true, 0L) }
        rejects { FeatureAccountabilityReport("StudioBox 3.0", listOf(e), 1, 0, 0, 0, true, 0L) }
        rejects { FeatureAccountabilityReport("StudioBox 3.0", listOf(e), 2, 0, 0, 1, false, 0L) }
        rejects { FeatureAccountabilityReport.create("StudioBox 3.0", listOf(e, e), 0L) }
    }

    @Test fun entryAndEvidenceValidation() = runBlocking<Unit> {
        rejects { custom().copy(unavailabilityExplanation = " ") }
        rejects { custom().copy(evidenceSummary = "") }
        rejects { FeatureBackendEvidence(false, true, "Evidence", "Limitation") }
        assertFalse(custom().copy(wiringStatus = FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN).isReady)
    }

    @Test fun customRegistrationRequiresEvidence() = runBlocking<Unit> {
        engine.registerCustomFeatureAudit(custom())
        assertEquals(34, audit().totalAuditedCount)
        assertEquals(FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN, audit().entry("custom").wiringStatus)
        engine.registerBackendEvidence("custom", ready)
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, audit().entry("custom").wiringStatus)
    }

    @Test fun duplicateIdsRejected() = runBlocking<Unit> {
        rejects { engine.registerCustomFeatureAudit(custom("HOME")) }
        engine.registerCustomFeatureAudit(custom())
        rejects { engine.registerCustomFeatureAudit(custom()) }
        assertEquals(34, audit().totalAuditedCount)
    }

    @Test fun customCapacityBound() = runBlocking<Unit> {
        repeat(256) { engine.registerCustomFeatureAudit(custom("custom-$it")) }
        rejects { engine.registerCustomFeatureAudit(custom("overflow")) }
        assertEquals(289, audit().totalAuditedCount)
    }

    @Test fun unknownBackendRejected() = runBlocking<Unit> {
        rejects { engine.registerBackendEvidence("unknown", ready) }
        assertEquals(33, audit().totalAuditedCount)
    }

    @Test fun clearEvidenceInvalidatesReport() = runBlocking<Unit> {
        engine.registerBackendEvidence("HOME", ready)
        val old = audit()
        engine.clearBackendEvidence("HOME")
        assertNull(engine.latestReport.value)
        assertEquals(FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN, audit().entry("HOME").wiringStatus)
        assertEquals(FeatureWiringStatus.WIRED_OPERATIONAL, old.entry("HOME").wiringStatus)
    }

    @Test fun latestReportUpdatesAndInvalidates() = runBlocking<Unit> {
        assertNull(engine.latestReport.value)
        assertSame(audit(), engine.latestReport.value)
        engine.registerBackendEvidence("HOME", ready)
        assertNull(engine.latestReport.value)
        assertSame(audit(), engine.latestReport.value)
        engine.registerCustomFeatureAudit(custom())
        assertNull(engine.latestReport.value)
        assertSame(audit(), engine.latestReport.value)
    }

    @Test fun reportDefensiveCopyAndImmutableEntries() = runBlocking<Unit> {
        val input = mutableListOf(custom())
        val r = FeatureAccountabilityReport.create("StudioBox 3.0", input, 0L)
        input.clear()
        assertEquals(1, r.entries.size)
        try {
            (r.entries as MutableList<FeatureAuditEntry>).clear()
            fail("Expected immutable entries")
        } catch (_: UnsupportedOperationException) {}
        assertTrue(r.isReleaseReady)
    }
}
