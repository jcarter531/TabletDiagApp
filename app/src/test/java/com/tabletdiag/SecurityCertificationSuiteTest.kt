package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SecurityCertificationSuiteTest {
    private val categories = SecurityInvariantCategory.values()
    private fun result(id: String = "fixture", passed: Boolean = true,
        category: SecurityInvariantCategory = categories.first()) =
        SecurityInvariantResult(id, category, "Fixture", passed, "Evidence")
    private fun report(items: List<SecurityInvariantResult>) =
        SecurityCertificationReport(STUDIOBOX_PRODUCT_NAME,
            items.isNotEmpty() && items.all { it.passed }, items.size,
            items.count { it.passed }, items.count { !it.passed }, items, 42L)
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected rejection") } catch (_: IllegalArgumentException) {}
    }
    @Test fun blankIdRejected() { rejects { result(" ") } }
    @Test fun blankDescriptionRejected() {
        rejects { SecurityInvariantResult("id", categories.first(), " ", true, "Evidence") }
    }
    @Test fun blankEvidenceRejected() {
        rejects { SecurityInvariantResult("id", categories.first(), "Fixture", true, "") }
    }
    @Test fun duplicateIdsRejected() { rejects { report(listOf(result(), result())) } }
    @Test fun inconsistentCountsRejected() {
        val items = listOf(result())
        rejects { SecurityCertificationReport("StudioBox", true, 2, 1, 1, items, 42) }
        rejects { SecurityCertificationReport("StudioBox", false, 1, 0, 1, items, 42) }
        rejects { SecurityCertificationReport("StudioBox", true, 1, 1, 1, items, 42) }
    }
    @Test fun immutableResults() {
        val source = mutableListOf(result())
        val r = report(source)
        source.clear()
        assertEquals(1, r.invariantResults.size)
        try {
            (r.invariantResults as MutableList<SecurityInvariantResult>).clear()
            fail("Expected immutable list")
        } catch (_: UnsupportedOperationException) {}
        assertEquals(1, r.invariantResults.size)
    }
    @Test fun categoryTruthTable() {
        assertEquals(5, categories.size)
        for (mask in 0 until 32) {
            val items = categories.mapIndexed { i, c -> result(c.name, mask and (1 shl i) != 0, c) }
            val r = report(items)
            assertEquals(mask == 31, r.allInvariantsPassed)
            assertEquals(Integer.bitCount(mask), r.passedCount)
            assertEquals(5 - Integer.bitCount(mask), r.failedCount)
            rejects { SecurityCertificationReport("StudioBox", !r.allInvariantsPassed,
                5, r.passedCount, r.failedCount, items, 42) }
        }
        assertFalse(report(emptyList()).allInvariantsPassed)
    }
    private suspend fun connected(c: CentralSessionController): Long {
        val g = c.beginSession("USB_SERIAL", "target")
        assertTrue(c.markConnected(g))
        return g
    }
    private fun session(block: suspend (CentralSessionController, Long) -> Unit) = runBlocking {
        WriteGate.disarm()
        val c = CentralSessionController()
        try { block(c, connected(c)) } finally {
            try { c.shutdown() } finally { WriteGate.disarm() }
        }
    }
    private suspend fun arm(c: CentralSessionController, g: Long) {
        WriteGate.arm("target")
        assertTrue(c.armSession(g, "target"))
        assertEquals(CentralAuthorizationState.ARMED, c.state.value.authorizationState)
    }
    @Test fun armedLifecycle() = session { c, g ->
        val sid = c.state.value.sessionId
        assertFalse(sid.isNullOrBlank())
        arm(c, g)
        assertEquals(sid, c.state.value.sessionId)
        assertEquals("target", c.state.value.targetDeviceId)
        assertEquals(CentralConnectionState.CONNECTED, c.state.value.connectionState)
    }
    @Test fun disarmRevokes() = session { c, g ->
        arm(c, g)
        var calls = 0
        assertTrue(c.addRevocationListener { calls++ })
        c.disarmAndRevoke("fixture")
        assertEquals(CentralAuthorizationState.REVOKED, c.state.value.authorizationState)
        assertFalse(WriteGate.allowed("target", true))
        assertTrue(c.state.value.generation > g)
        assertEquals(1, calls)
    }
    @Test fun disconnectRevokes() = session { c, g ->
        arm(c, g)
        c.onTransportDisconnected(g)
        assertEquals(CentralConnectionState.DISCONNECTED, c.state.value.connectionState)
        assertEquals(CentralAuthorizationState.REVOKED, c.state.value.authorizationState)
        assertFalse(WriteGate.allowed("target", true))
        assertTrue(c.state.value.generation > g)
    }
    @Test fun uncertainOperationRevokes() = session { c, g ->
        arm(c, g)
        assertTrue(c.beginOperation(g, "op"))
        c.finishOperation(g, "op", deliveryCertain = false)
        assertEquals("op", c.state.value.uncertainInFlightOperationId)
        assertNotEquals(CentralAuthorizationState.ARMED, c.state.value.authorizationState)
    }
    private suspend fun controlRevocation(c: CentralSessionController, g: Long, disconnect: Boolean) {
        arm(c, g)
        val m = VerifiedDynamicControlManager({ 42L }, { true })
        try {
            m.bindToSession(c)
            val t = LearnedCommandTemplate("template", "QUERY", "QUERY", emptyList(),
                CommandSemantics.READ_ONLY_QUERY, OperationRiskTier.READ_ONLY,
                CommandVerificationState.SESSION_REVALIDATED, setOf("target"), emptySet(),
                "OK", "Fixture", lastValidatedSessionId = requireNotNull(c.state.value.sessionId),
                lastValidatedGeneration = g, learnedEpochMs = 1)
            m.registerVerifiedControl(t, "control", "target", "Query", "Fixture",
                DynamicControlKind.READ_QUERY_ACTION, OperationRiskTier.READ_ONLY,
                emptyList(), "Preview", "OK", { token, _ -> token }, "QUERY")
            assertEquals(ControlAvailabilityStatus.READY_AUTHORIZED,
                m.snapshot.value.controls.single().availabilityStatus)
            if (disconnect) c.onTransportDisconnected(g) else c.disarmAndRevoke("fixture")
            assertEquals(ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED,
                m.snapshot.value.controls.single().availabilityStatus)
            assertNull(m.snapshot.value.controls.single().exactAuthorizedPayloadSha256)
        } finally { m.shutdown() }
    }
    @Test fun controlsInvalidatedOnDisarm() = session { c, g -> controlRevocation(c, g, false) }
    @Test fun controlsInvalidatedOnDisconnect() = session { c, g -> controlRevocation(c, g, true) }
    @Test fun sanitizedReport() {
        val r = OperationsSupportEngine().generateSanitizedReport("certification", 42L,
            "private topology", "Healthy", listOf("private incident"))
        assertTrue(r.redactionApplied)
        assertEquals("[REDACTED]", r.topologySummary)
        assertEquals(listOf("[REDACTED]"), r.incidentSummaries)
        assertEquals("Healthy", r.healthSummary)
        assertTrue(r.verifyChecksum())
    }
    @Test fun auditStartsWithoutCertification() = runBlocking {
        val audit = FeatureAccountabilityAuditEngine()
        assertNull(audit.latestReport.value)
        val r = report(listOf(result("audit-zero-stub", false,
            SecurityInvariantCategory.ZERO_STUB_RELEASE_READINESS)))
        assertFalse(r.allInvariantsPassed)
        assertEquals(1, r.failedCount)
    }
}
