package com.tabletdiag

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncidentDetectionEngineTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 100L
    private val category = IncidentCategory.SERIAL_OPEN_OR_IO_TIMEOUT
    private val component = MonitoredComponentId.USB_SERIAL
    private suspend fun report(e: IncidentDetectionEngine, reason: String) =
        e.reportIncident(category, component, IncidentSeverity.WARNING, reason)
    private suspend fun await(e: IncidentDetectionEngine, predicate: (IncidentSnapshot) -> Boolean) =
        withTimeout(5000L) { e.snapshot.first(predicate) }
    private fun <T> immutable(list: List<T>) {
        try { (list as MutableList<T>).clear(); fail("Collection must be unmodifiable") }
        catch (_: UnsupportedOperationException) { }
    }
    private fun scenario(block: suspend (IncidentDetectionEngine) -> Unit): Unit = runBlocking {
        val e = IncidentDetectionEngine(clock = { now })
        try { block(e) } finally { e.shutdown() }
    }
    @Test fun categories() = scenario { e ->
        for (c in IncidentCategory.values()) e.reportIncident(c, component, IncidentSeverity.INFO, "fault")
        assertEquals(15, IncidentCategory.values().size)
        assertEquals(IncidentCategory.values().toSet(), e.snapshot.value.incidents.map { it.category }.toSet())
    }

    @Test fun severities() = scenario { e ->
        assertEquals(4, IncidentSeverity.values().size)
        for ((i,s) in IncidentSeverity.values().withIndex()) e.reportIncident(IncidentCategory.values()[i], component,s,"fault")
        assertEquals(IncidentSeverity.values().toSet(),e.snapshot.value.incidents.map { it.severity }.toSet())
    }

    @Test fun dedup() = scenario { e ->
        report(e,"timeout one"); now++; report(e,"TIMED OUT two")
        val r=e.snapshot.value.incidents.single()
        assertEquals(2,r.occurrenceCount); assertEquals(100L,r.firstSeenEpochMs); assertEquals(101L,r.lastSeenEpochMs)
        assertEquals("${category.name}:${component.name}:Timeout",r.dedupKey)
    }

    @Test fun distinctReasons() = scenario { e ->
        report(e,"timeout"); report(e,"permission"); assertEquals(2,e.snapshot.value.incidents.size)
    }

    @Test fun distinctComponents() = scenario { e ->
        report(e,"timeout"); e.reportIncident(category,MonitoredComponentId.USB_DETECTION,IncidentSeverity.WARNING,"timeout"); assertEquals(2,e.snapshot.value.incidents.size)
    }

    @Test fun timestampCap() = scenario { e ->
        repeat(60) { now=100L+it; report(e,"timeout") }; val r=e.snapshot.value.incidents.single(); assertEquals(60,r.occurrenceCount); assertEquals((110L..159L).toList(),r.occurrenceTimestamps)
    }

    @Test fun severityEscalates() = scenario { e ->
        report(e,"timeout"); e.reportIncident(category,component,IncidentSeverity.CRITICAL,"timeout"); report(e,"timeout"); assertEquals(IncidentSeverity.CRITICAL,e.snapshot.value.incidents.single().severity)
    }

    @Test fun emptyScan() = scenario { e ->
        val h=SystemHealthMonitor({now}); val s=CentralSessionController()
        try { h.recordBluetoothScan(0); assertEquals(EngineHealthState.STANDBY,h.snapshot.value.records.getValue(MonitoredComponentId.BLE_TRANSPORT).status); e.bindTo(h,s); h.recordFailure(MonitoredComponentId.USB_DETECTION,"missing"); await(e){it.incidents.isNotEmpty()}; assertEquals(1,e.snapshot.value.incidents.size) } finally { e.shutdown(); h.shutdown(); s.shutdown() }
    }

    @Test fun onlineScan() = scenario { e ->
        val h=SystemHealthMonitor({now}); val s=CentralSessionController()
        try { h.recordBluetoothScan(1); assertEquals(EngineHealthState.ONLINE,h.snapshot.value.records.getValue(MonitoredComponentId.BLE_TRANSPORT).status); e.bindTo(h,s); h.recordFailure(MonitoredComponentId.USB_DETECTION,"missing"); await(e){it.incidents.isNotEmpty()}; assertEquals(1,e.snapshot.value.incidents.size) } finally { e.shutdown(); h.shutdown(); s.shutdown() }
    }

    @Test fun serialStages() = scenario { e ->
        val actions=listOf("Inspect USB adapter detection and cable","Inspect USB permission state","Inspect serial driver and port availability","Verify candidate baud rate, parity and stop bits","Inspect target-specific authorization; do not rearm automatically","Inspect guarded TX result; do not replay uncertain writes","Inspect guarded TX result; do not replay uncertain writes","Inspect RX wiring, framing and target response","Inspect response framing and protocol validation","Verify downstream identity independently of adapter identity")
        val causes=listOf(listOf("Adapter absent","Cable or USB host issue"),listOf("USB permission unavailable"),listOf("Driver unavailable","Port busy"),listOf("Framing mismatch"),listOf("Authorization unavailable or revoked"),listOf("Transport interruption","Delivery uncertain"),listOf("Transport interruption","Delivery uncertain"),listOf("RX wiring issue","Framing mismatch","Target not responding"),listOf("Unexpected response format","Protocol mismatch"),listOf("Identity not independently verified"))
        assertEquals(10,IncidentDetectionEngine.SerialStage.values().size)
        for ((i,stage) in IncidentDetectionEngine.SerialStage.values().withIndex()) { e.reportIncident(category,component,IncidentSeverity.WARNING,"timeout",serialStage=stage); val r=e.snapshot.value.incidents.single(); assertEquals(actions[i],r.recommendedNextAction); assertEquals(causes[i],r.possibleCauses); assertEquals("Observed fault at ${stage.name}",r.evidenceSummary) }
    }

    @Test fun reasonVocabulary() = scenario { e ->
        val pairs=listOf("timed out" to "Timeout","permission" to "Permission unavailable","disarmed" to "Authorization revoked","queue full" to "Queue overflow","stale" to "Invalid or stale session","not found" to "Required resource missing","disconnect" to "Unexpected disconnect","no response" to "No response","crash" to "Service exception","denied" to "Access denied","secret" to "Reported fault; cause unconfirmed")
        for ((raw,expected) in pairs) { report(e,raw); assertTrue(e.snapshot.value.incidents.any { it.knownReason==expected }) }; assertEquals(pairs.size,e.snapshot.value.incidents.size)
    }

    @Test fun recovering() = scenario { e ->
        report(e,"timeout"); val id=e.snapshot.value.incidents.single().incidentId; e.markRecovering(id,"working"); assertEquals(IncidentResolutionState.RECOVERING,e.snapshot.value.incidents.single().resolutionState); assertEquals(1,e.snapshot.value.openCount)
    }

    @Test fun resolve() = scenario { e ->
        report(e,"timeout"); e.resolveIncident(e.snapshot.value.incidents.single().incidentId,"done"); assertEquals(IncidentResolutionState.RESOLVED,e.snapshot.value.incidents.single().resolutionState); assertEquals(0,e.snapshot.value.openCount); assertEquals(1,e.snapshot.value.resolvedCount)
    }

    @Test fun escalate() = scenario { e ->
        report(e,"timeout"); e.escalateManual(e.snapshot.value.incidents.single().incidentId,"manual"); assertEquals(IncidentResolutionState.ESCALATED_MANUAL,e.snapshot.value.incidents.single().resolutionState); assertEquals(4,IncidentResolutionState.values().size)
    }

    @Test fun counters() = scenario { e ->
        report(e,"timeout"); e.reportIncident(category,component,IncidentSeverity.CRITICAL,"missing"); e.reportIncident(category,component,IncidentSeverity.INFO,"denied"); val a=e.snapshot.value; assertEquals(3,a.openCount); assertEquals(1,a.criticalCount); assertEquals(1,a.warningCount); e.resolveIncident(a.incidents.first{it.severity==IncidentSeverity.CRITICAL}.incidentId,"done"); val b=e.snapshot.value; assertEquals(2,b.openCount); assertEquals(0,b.criticalCount); assertEquals(1,b.warningCount); assertEquals(1,b.resolvedCount)
    }

    @Test fun boundFailure() = scenario { e ->
        val h=SystemHealthMonitor({now}); val s=CentralSessionController(); try { e.bindTo(h,s); h.recordFailure(MonitoredComponentId.NATIVE_BINARIES,"missing"); val a=await(e){it.incidents.isNotEmpty()}; assertEquals(IncidentCategory.MISSING_BINARY_OR_LIBRARY,a.incidents.single().category) } finally { e.shutdown(); h.shutdown(); s.shutdown() }
    }

    @Test fun boundRevocation() = scenario { e ->
        val h=SystemHealthMonitor({now}); val s=CentralSessionController(); try { e.bindTo(h,s); s.beginSession("USB","test"); s.disarmAndRevoke("test"); val a=await(e){it.incidents.any{r->r.category==IncidentCategory.AUTHORIZATION_REVOCATION}}; assertEquals(s.state.value.sessionId,a.incidents.single().sessionId); assertEquals(IncidentSeverity.INFO,a.incidents.single().severity) } finally { e.shutdown(); h.shutdown(); s.shutdown() }
    }

    @Test fun recordCap() = scenario { e ->
        for(c in IncidentCategory.values()) for(id in MonitoredComponentId.values()) e.reportIncident(c,id,IncidentSeverity.INFO,"fault"); assertEquals(200,e.snapshot.value.incidents.size)
    }

    @Test fun restoreLimit() = scenario { e ->
        val f=folder.newFile(); java.io.RandomAccessFile(f,"rw").use{it.setLength(2000001L)}; val p=IncidentDetectionEngine(f,{now}); try { report(p,"timeout"); assertEquals(1,p.snapshot.value.incidents.size); assertTrue(f.length()<2000000L) } finally {p.shutdown()}
    }

    @Test fun restoreCountLimit() = scenario { e ->
        val f=folder.newFile(); java.io.DataOutputStream(f.outputStream()).use{it.writeInt(1);it.writeInt(201)}; val p=IncidentDetectionEngine(f,{now}); try { report(p,"timeout"); assertEquals(1,p.snapshot.value.incidents.size) } finally {p.shutdown()}
    }

    @Test fun sanitizedPersistence() = scenario { e ->
        val f=folder.newFile(); val p=IncidentDetectionEngine(f,{now}); try { p.reportIncident(category,component,IncidentSeverity.WARNING,"password=SECRET_PAYLOAD","timeout SECRET_PAYLOAD","SECRET_PAYLOAD"); val r=p.snapshot.value.incidents.single(); assertEquals("Timeout",r.knownReason); assertNull(r.sessionId); assertFalse(r.toString().contains("SECRET_PAYLOAD")); assertFalse(String(f.readBytes(),Charsets.ISO_8859_1).contains("SECRET_PAYLOAD")) } finally {p.shutdown()}
    }

    @Test fun unwritablePath() = scenario { e ->
        val parent=folder.newFile(); val p=IncidentDetectionEngine(java.io.File(parent,"child"),{now}); try { report(p,"timeout"); assertFalse(p.persistenceAvailable); assertEquals(1,p.snapshot.value.incidents.size) } finally {p.shutdown()}
    }

    @Test fun snapshotImmutable() = scenario { e ->
        report(e,"timeout"); val a=e.snapshot.value; immutable(a.incidents); now++; report(e,"timeout"); assertEquals(1,a.incidents.single().occurrenceCount)
    }

    @Test fun nestedImmutable() = scenario { e ->
        e.reportIncident(category,component,IncidentSeverity.WARNING,"timeout",serialStage=IncidentDetectionEngine.SerialStage.RX_TIMEOUT); val r=e.snapshot.value.incidents.single(); immutable(r.possibleCauses); immutable(r.occurrenceTimestamps); report(e,"timeout"); assertEquals(1,r.occurrenceTimestamps.size)
    }

    @Test fun shutdownIdempotent() = scenario { e ->
        report(e,"timeout"); val a=e.snapshot.value; e.shutdown(); e.shutdown(); report(e,"missing"); assertEquals(a,e.snapshot.value)
    }

}
