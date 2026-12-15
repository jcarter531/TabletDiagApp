package com.tabletdiag
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class RecoverySupervisorTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1000L
    private var pending: String? = null
    private val action = RecoveryActionType.RESTART_INTERNAL_SERVICE
    private lateinit var engine: IncidentDetectionEngine
    private lateinit var s: RecoverySupervisor
    private lateinit var id: String
    private val a = Adapter()
    private class Adapter : SafeRecoveryAdapter {
        var ok = false
        var healthy = false
        var calls = 0
        var checks = 0
        var after: () -> Unit = {}
        override suspend fun performInternalMaintenance(action: RecoveryActionType): Boolean { calls++; after(); return ok }
        override suspend fun verifyFreshHealth(): Boolean { checks++; return healthy }
    }
    private fun make(policy: RecoveryPolicy = RecoveryPolicy(3,100,250,500)) =
        RecoverySupervisor(engine,{pending},mapOf(action to a),policy,{now})
    @Before fun setup() { runBlocking {
        engine = IncidentDetectionEngine(clock={now})
        engine.reportIncident(IncidentCategory.SERVICE_CRASH_OR_EXCEPTION,MonitoredComponentId.HEALTH_MONITOR,IncidentSeverity.ERROR,"exception")
        id=engine.snapshot.value.incidents.single().incidentId
        s=make()
    } }
    @After fun cleanup() { runBlocking { s.shutdown(); engine.shutdown() } }
    private suspend fun go() = s.recover(id,action)
    private fun state() = engine.snapshot.value.incidents.single().resolutionState
    @Test fun verified() { runBlocking { a.ok=true; a.healthy=true; assertEquals(RecoveryOutcome.SUCCEEDED_VERIFIED, go().outcome); assertEquals(IncidentResolutionState.RESOLVED,state()); assertEquals(1,a.checks) } }
    @Test fun unhealthy() { runBlocking { a.ok=true; assertFalse(go().healthVerified); assertEquals(IncidentResolutionState.RECOVERING,state()) } }
    @Test fun failedMaintenance() { runBlocking { go(); assertEquals(0,a.checks) } }
    @Test fun firstBackoff() { runBlocking { assertEquals(1100L,go().nextEligibleEpochMs!!) } }
    @Test fun secondBackoff() { runBlocking { go(); now=1100; assertEquals(1300L,go().nextEligibleEpochMs!!) } }
    @Test fun cappedBackoff() { runBlocking { go(); now=1100; now=go().nextEligibleEpochMs!!; assertEquals(RecoveryOutcome.FAILED_ESCALATED_MANUAL,go().outcome); assertEquals(1550L,s.snapshot.value.nextEligibleEpochMs[id]!!) } }
    @Test fun earlyRetry() { runBlocking { go(); now=1099; assertEquals(1,go().attemptNumber); assertEquals(1,a.calls) } }
    @Test fun boundaryRetry() { runBlocking { go(); now=1100; assertEquals(2,go().attemptNumber) } }
    @Test fun exhaustion() { runBlocking { go(); now=1100; go(); now=1300; go(); assertEquals(IncidentResolutionState.ESCALATED_MANUAL,state()); assertTrue(id in s.snapshot.value.manualEscalationIncidentIds) } }
    @Test fun maxRetries() { runBlocking { go(); now=1100; go(); now=1300; go(); now=2000; assertEquals(RecoveryOutcome.BLOCKED_MAX_RETRIES,go().outcome); assertEquals(3,a.calls) } }
    @Test fun oneRetry() { runBlocking { s=make(RecoveryPolicy(1,100,250,500)); assertEquals(RecoveryOutcome.FAILED_ESCALATED_MANUAL,go().outcome) } }
    @Test fun rearm() { runBlocking { assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,s.recover(id,action,requestsRearm=true).outcome); assertEquals(0,a.calls) } }
    @Test fun destructive() { runBlocking { assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,s.recover(id,action,destructiveOrStateChanging=true).outcome); assertEquals(0,a.calls) } }
    @Test fun unsafeRestore() { runBlocking { assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,s.recover(id,action,restoresUnsafeConfiguration=true).outcome); assertEquals(0,a.calls) } }
    @Test fun pending() { runBlocking { pending="operation"; assertEquals(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING,go().outcome); assertEquals(0,a.calls); assertEquals(IncidentResolutionState.ESCALATED_MANUAL,state()) } }
    @Test fun pendingDuringAction() { runBlocking { a.after={pending="operation"}; a.ok=true; assertEquals(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING,go().outcome); assertEquals(0,a.checks) } }
    @Test fun pendingRedacted() { runBlocking { pending="private-id"; go(); assertEquals("pending",s.snapshot.value.uncertainInFlightOperationId) } }
    @Test fun missingAdapter() { runBlocking { assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,s.recover(id,RecoveryActionType.REBUILD_CACHE).outcome) } }
    @Test fun unknownIncident() { runBlocking { assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,s.recover("unknown",action).outcome) } }
    @Test fun closed() { runBlocking { s.shutdown(); assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,go().outcome) } }
    @Test fun successCooldown() { runBlocking { a.ok=true; a.healthy=true; assertEquals(1500L,go().nextEligibleEpochMs!!) } }
    @Test fun resolvedBlocked() { runBlocking { a.ok=true; a.healthy=true; go(); assertEquals(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE,go().outcome) } }
    @Test fun incompleteSession() { runBlocking { val f=File(tmp.root,"marker"); val first=CrashRecoverySentinel(f){now}; assertTrue(first.persistenceAvailable); val next=CrashRecoverySentinel(f){now}; assertTrue(next.marker.wasIncompletePriorSession) } }
    @Test fun cleanSession() { runBlocking { val f=File(tmp.root,"marker"); val first=CrashRecoverySentinel(f){now}; first.shutdown(); assertFalse(CrashRecoverySentinel(f){now}.marker.wasIncompletePriorSession) } }
    @Test fun corruptMarker() { runBlocking { val f=File(tmp.root,"marker"); f.writeText("bad"); val marker=CrashRecoverySentinel(f){now}.marker; assertFalse(marker.wasIncompletePriorSession); assertTrue(marker.crashSummarySanitized!!.contains("unknown")) } }
}
