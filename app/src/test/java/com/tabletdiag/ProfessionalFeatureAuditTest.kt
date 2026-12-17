package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfessionalFeatureAuditTest {
    private val empty = ProfessionalAuditInputs(emptySet(), false, false, 0, false, false,
        false, false, false, false, false)
    private fun audit(input: ProfessionalAuditInputs) = runBlocking { professionalFeatureAudit(input, 100L) }
    private fun status(input: ProfessionalAuditInputs, id: String) =
        audit(input).entries.single { it.featureId == id }.wiringStatus
    private val ready = FeatureWiringStatus.WIRED_OPERATIONAL
    private val missing = FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN
    private val degraded = FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE
    private val serial = empty.copy(serialVisited = true, serialConnected = true)
    private val owner = TransportOwnerObservation(1, "b", "s", "BLE", "target", true)
    private val connected = CentralSessionSnapshot(sessionId = "s", ownerBindingId = "b",
        transportType = "BLE", targetDeviceId = "target", connectionState = CentralConnectionState.CONNECTED)

    @Test fun noEvidenceLeavesAllChecksUnverified() {
        val report = audit(empty)
        assertEquals(35, report.totalAuditedCount)
        assertEquals(35, report.stubViolationCount)
        assertFalse(report.isReleaseReady)
    }
    @Test fun allDestinationsCoverOnlyNavigation() {
        val report = audit(empty.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true))
        assertEquals(8, report.wiredCount)
        assertEquals(27, report.stubViolationCount)
    }
    @Test fun workspaceAndReportsAreIndependent() {
        val input = empty.copy(visited = setOf(ProfessionalDestination.WORKSPACE))
        assertEquals(ready, status(input, "WORKSPACE"))
        assertEquals(missing, status(input, "REPORTS"))
    }
    @Test fun toolScreenAloneCannotVerifyBindings() {
        assertEquals(degraded, status(empty.copy(visited = setOf(ProfessionalDestination.TOOLS)), "TOOLS"))
    }
    @Test fun staleHealthIsDegraded() {
        assertEquals(degraded, status(empty.copy(healthInitialized = true), "health-monitor"))
        assertEquals(ready, status(empty.copy(healthInitialized = true, freshComponents = 1), "health-monitor"))
    }
    @Test fun incidentBindingDoesNotClaimRecovery() {
        val input = empty.copy(healthInitialized = true)
        assertEquals(ready, status(input, "incident-detection"))
        assertEquals(missing, status(input, "safe-recovery"))
    }
    @Test fun reportArchiveRequiresGenerationEvidence() {
        val input = empty.copy(reportsLoaded = true)
        assertEquals(degraded, status(input, "sanitized-reports"))
        assertEquals(ready, status(input.copy(reportGenerated = true), "sanitized-reports"))
    }
    @Test fun missingSessionGatesObservedTerminal() {
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE,
            status(empty.copy(serialVisited = true), "serial-hex"))
    }
    @Test fun matchingOwnerRequiredForSerialReadiness() {
        assertTrue(matchingSerialOwner(connected, owner))
        assertFalse(matchingSerialOwner(connected, owner.copy(bindingId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(sessionId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(targetDeviceId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(transportReady = false)))
    }
    @Test fun busyAndUncertainWritesPreventReadyLabel() {
        assertEquals(ready, status(serial, "serial-hex"))
        assertEquals(degraded, status(serial.copy(writePending = true), "serial-hex"))
        assertEquals(degraded, status(serial.copy(deliveryUncertain = true), "serial-hex"))
    }
    @Test fun previousEvidenceCannotLeakToLaterAudit() {
        assertEquals(ready, status(serial, "serial-hex"))
        assertEquals(missing, status(empty, "serial-hex"))
    }
    @Test fun sessionPresenceCannotCertifySecurityOrMutation() {
        val input = serial.copy(sessionObserved = true)
        assertEquals(degraded, status(input, "session-security"))
        assertTrue(audit(input).entries.filter { it.requiresWriteGateArm }.all { it.wiringStatus == missing })
    }
    @Test fun everyClassificationHasDistinctLabel() {
        assertEquals(4, FeatureWiringStatus.values().map(::auditStatusLabel).toSet().size)
    }
    @Test fun auditDoesNotDisarmAnExistingGate() {
        WriteGate.arm("audit-fixture")
        try {
            audit(serial)
            assertTrue(WriteGate.allowed("audit-fixture", true))
        } finally { WriteGate.disarm() }
    }
    @Test fun activeOwnerDoesNotCertifyUnopenedTerminal() {
        assertEquals(missing, status(empty.copy(serialConnected = true), "serial-hex"))
    }
}
