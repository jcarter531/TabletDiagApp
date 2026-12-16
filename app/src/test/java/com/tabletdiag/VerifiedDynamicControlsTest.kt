package com.tabletdiag

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VerifiedDynamicControlsTest {
    private val read = OperationRiskTier.READ_ONLY
    private val mutate = OperationRiskTier.STATE_MUTATING
    private val ready = ControlAvailabilityStatus.READY_AUTHORIZED
    private val locked = ControlAvailabilityStatus.LOCKED_DISARMED
    private val confirmation = ControlAvailabilityStatus.LOCKED_CONFIRMATION_REQUIRED
    private val invalid = ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED
    private val unavailable = ControlAvailabilityStatus.UNAVAILABLE_UNVERIFIED_OPERATION
    private val spec = DynamicControlParameterSpec("value", "[0-9]+(?:\\.[0-9]+)?", BigDecimal("1.5"), BigDecimal("10.5"))

    private fun template(state: CommandVerificationState = CommandVerificationState.SESSION_REVALIDATED,
        risk: OperationRiskTier = read, sid: String = "session", gen: Long = 1,
        families: Set<String> = setOf("target"), params: List<DynamicControlParameterSpec> = emptyList()) =
        LearnedCommandTemplate("template", "QUERY", "QUERY", params.map {
            LearnedCommandParameter(it.name, "decimal", "fixture", true)
        }, CommandSemantics.READ_ONLY_QUERY, risk, state, families, emptySet(), "OK", "fixture",
            lastValidatedSessionId = sid.takeUnless { state == CommandVerificationState.UNVERIFIED_GUESS },
            lastValidatedGeneration = gen.takeUnless { state == CommandVerificationState.UNVERIFIED_GUESS },
            learnedEpochMs = 1)

    private suspend fun VerifiedDynamicControlManager.register(t: LearnedCommandTemplate = template(),
        risk: OperationRiskTier = read, target: String = "target",
        params: List<DynamicControlParameterSpec> = emptyList(), id: String = "control",
        kind: DynamicControlKind = DynamicControlKind.READ_QUERY_ACTION) =
        registerVerifiedControl(t, id, target, "Query", "Fixture", kind, risk, params, "Preview", "OK",
            { token, values -> token + values.values.joinToString("", prefix = if (values.isEmpty()) "" else " ") },
            if (params.isEmpty()) "QUERY" else null)

    private fun scenario(armed: Boolean = true, gate: () -> Boolean = { true },
        block: suspend VerifiedDynamicControlManager.() -> Unit) = runBlocking {
        val manager = VerifiedDynamicControlManager({ 42L }, { gate() })
        try {
            manager.invalidateForSessionTransition("session", 1, "target", armed)
            manager.block()
        } finally { manager.shutdown() }
    }

    private suspend fun rejects(block: suspend () -> Unit) {
        try { block(); fail("Expected IllegalArgumentException") }
        catch (_: IllegalArgumentException) { }
    }
    private fun VerifiedDynamicControlManager.current() = snapshot.value.controls.single()
    private fun digest(payload: String) = MessageDigest.getInstance("SHA-256")
        .digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun revalidatedRegisters() = scenario {
        assertEquals(ready, register().availabilityStatus)
        assertEquals(1, snapshot.value.readyCount)
    }
    @Test fun guessesRejected() = scenario {
        rejects { register(template(CommandVerificationState.UNVERIFIED_GUESS)) }
        assertTrue(snapshot.value.controls.isEmpty())
    }
    @Test fun ambiguousRejected() = scenario {
        rejects { register(template(CommandVerificationState.REJECTED_AMBIGUOUS)) }
    }
    @Test fun intermediateEvidenceRejected() = scenario {
        for (state in listOf(CommandVerificationState.DOC_OR_HELP_PARSED, CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED))
            rejects { register(template(state)) }
    }
    @Test fun riskDowngradeRejected() = scenario {
        rejects { register(template(risk = mutate)) }
    }
    @Test fun wrongSessionRejected() = scenario { rejects { register(template(sid = "other")) } }
    @Test fun wrongGenerationRejected() = scenario { rejects { register(template(gen = 2)) } }
    @Test fun wrongTargetRejected() = scenario { rejects { register(target = "other") } }
    @Test fun incompatibleFamilyRejected() = scenario {
        rejects { register(template(families = setOf("other"))) }
        assertEquals(ready, register(template(families = emptySet())).availabilityStatus)
    }
    @Test fun parameterSchemaMismatchRejected() = scenario {
        rejects { register(template(params = listOf(spec))) }
    }
    @Test fun malformedParameterRejected() = scenario {
        register(template(params = listOf(spec)), params = listOf(spec))
        rejects { prepareValidatedControlExecution("control", mapOf("value" to "abc")) }
    }
    @Test fun isoControlRejected() = scenario {
        val permissive = DynamicControlParameterSpec("value", "(?s).+")
        register(template(params = listOf(permissive)), params = listOf(permissive))
        rejects { prepareValidatedControlExecution("control", mapOf("value" to "a\u0000b")) }
    }
    @Test fun missingParameterRejected() = scenario {
        register(template(params = listOf(spec)), params = listOf(spec))
        rejects { prepareValidatedControlExecution("control", emptyMap()) }
    }
    @Test fun extraParameterRejected() = scenario {
        register(template(params = listOf(spec)), params = listOf(spec))
        rejects { prepareValidatedControlExecution("control", mapOf("value" to "2", "extra" to "3")) }
    }
    @Test fun numericBoundsExact() = scenario {
        register(template(params = listOf(spec)), params = listOf(spec))
        for (value in listOf("1.4999", "10.5001"))
            rejects { prepareValidatedControlExecution("control", mapOf("value" to value)) }
        for (value in listOf("1.5", "10.5"))
            assertEquals("QUERY " + value, prepareValidatedControlExecution("control", mapOf("value" to value)).renderedPayload)
    }
    @Test fun exactPayloadDigest() = scenario {
        register(template(params = listOf(spec)), params = listOf(spec))
        assertEquals(unavailable, current().availabilityStatus)
        val p = prepareValidatedControlExecution("control", mapOf("value" to "2.50"))
        assertEquals("QUERY 2.50", p.renderedPayload)
        assertEquals(digest("QUERY 2.50"), p.exactPayloadSha256)
        assertEquals(p.exactPayloadSha256, current().exactAuthorizedPayloadSha256)
        assertEquals(ready, current().availabilityStatus)
    }
    @Test fun disarmedLocked() = scenario(armed = false) { assertEquals(locked, register().availabilityStatus) }
    @Test fun gateFailureLocked() = scenario(gate = { false }) { assertEquals(locked, register().availabilityStatus) }
    @Test fun readReadyWithDigest() = scenario {
        assertEquals(digest("QUERY"), register().exactAuthorizedPayloadSha256)
        assertEquals(ready, current().availabilityStatus)
    }
    @Test fun confirmationNotConsumed() = runBlocking {
        val manager = VerifiedDynamicControlManager({ 42L })
        try {
            WriteGate.arm("target")
            manager.invalidateForSessionTransition("session", 1, "target", true)
            val token = Confirmation.issue("target", "QUERY")
            assertEquals(confirmation, manager.register(template(risk = mutate), risk = mutate,
                kind = DynamicControlKind.STATE_MUTATING_ACTION).availabilityStatus)
            val write = OperationRiskTier.NON_VOLATILE_WRITE
            assertEquals(confirmation, manager.register(template(risk = write), risk = write,
                kind = DynamicControlKind.NON_VOLATILE_WRITE_ACTION, id = "write").availabilityStatus)
            manager.refreshAuthorizationStatuses()
            manager.prepareValidatedControlExecution("control", emptyMap())
            assertTrue(Confirmation.consume(token, "target", "QUERY"))
            assertFalse(Confirmation.consume(token, "target", "QUERY"))
        } finally { manager.shutdown(); WriteGate.disarm() }
    }
    @Test fun generationInvalidates() = scenario {
        register()
        invalidateForSessionTransition("session", 2, "target", true)
        assertEquals(invalid, current().availabilityStatus)
        assertNull(current().exactAuthorizedPayloadSha256)
        rejects { prepareValidatedControlExecution("control", emptyMap()) }
    }
    private suspend fun connect(c: CentralSessionController): Long {
        val gen = c.beginSession("USB", "target")
        assertTrue(c.markConnected(gen))
        return gen
    }
    private suspend fun VerifiedDynamicControlManager.registerBound(c: CentralSessionController) =
        register(template(sid = requireNotNull(c.state.value.sessionId), gen = c.state.value.generation))

    @Test fun bindAndUnbind() = runBlocking {
        val c = CentralSessionController()
        val m = VerifiedDynamicControlManager({ 42L }, { true })
        try {
            connect(c); m.bindToSession(c); m.registerBound(c)
            assertEquals(c.state.value.sessionId, m.snapshot.value.activeSessionId)
            m.unbindSession()
            assertNull(m.snapshot.value.activeSessionId)
            assertEquals(invalid, m.current().availabilityStatus)
        } finally { m.shutdown(); c.shutdown() }
    }
    @Test fun disconnectAndRevocationListener() = runBlocking {
        val c = CentralSessionController()
        val m = VerifiedDynamicControlManager({ 42L }, { true })
        try {
            val gen = connect(c)
            var callbacks = 0
            assertTrue(c.addRevocationListener { callbacks++ })
            m.bindToSession(c); m.registerBound(c)
            c.onTransportDisconnected(gen)
            assertEquals(1, callbacks)
            assertEquals(invalid, m.current().availabilityStatus)
            assertNull(m.snapshot.value.activeSessionId)
            val next = connect(c)
            m.applySessionSnapshot(c.state.value)
            m.registerBound(c)
            c.onPermissionRevoked(next)
            assertEquals(2, callbacks)
            assertEquals(invalid, m.current().availabilityStatus)
        } finally { m.shutdown(); c.shutdown() }
    }
    @Test fun staleControllerCannotInvalidateNewBinding() = runBlocking {
        val old = CentralSessionController()
        val next = CentralSessionController()
        val m = VerifiedDynamicControlManager({ 42L }, { true })
        try {
            val oldGen = connect(old); connect(next)
            m.bindToSession(old); m.registerBound(old)
            m.bindToSession(next); m.registerBound(next)
            val epoch = m.snapshot.value.activeAuthorizationEpoch
            old.onTransportDisconnected(oldGen)
            assertEquals(next.state.value.sessionId, m.snapshot.value.activeSessionId)
            assertEquals(epoch, m.snapshot.value.activeAuthorizationEpoch)
            assertEquals(locked, m.current().availabilityStatus)
        } finally { m.shutdown(); old.shutdown(); next.shutdown() }
    }
    @Test fun legacyIdsRemainOpaque() = scenario {
        val sha = "a".repeat(64)
        val op = IntelligenceOperation(IntelligenceControlSpec("opaque", "Read firmware", "Fixture",
            IntelligenceControlKind.BUTTON, IntelligenceEffect.READ_ONLY, emptyList()),
            IntelligenceTransport.USB_SERIAL, listOf(IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,
                "Fixture", Instant.EPOCH, UUID(0L, 1L), sha, responseSha256 = sha)), sha, false)
        val record = DeviceIntelligenceRecord("fixture", sha,
            HardwareIntelligenceProfile(null, null, IntelligenceTarget("fixture", "Fixture", null,
                IntelligenceConfidence.Observed), 1, 2), listOf(op), Instant.EPOCH)
        assertTrue(syncFromLegacyControls(record, setOf("opaque"), "target").single().available)
        refreshAuthorizationStatuses()
        assertEquals(unavailable, current().availabilityStatus)
        assertNull(current().exactAuthorizedPayloadSha256)
        rejects { prepareValidatedControlExecution("opaque", emptyMap()) }
    }
}
