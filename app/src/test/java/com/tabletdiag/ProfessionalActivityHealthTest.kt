package com.tabletdiag

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ProfessionalActivityHealthTest {
    private val now = 100000L
    private fun record(status: EngineHealthState, observed: Long = now,
        id: MonitoredComponentId = MonitoredComponentId.USB_DETECTION) =
        MonitoredComponentRecord(id, id.name, "Engine", status,
            ImplementationStatus.IMPLEMENTED, AvailabilityStatus.UNKNOWN,
            AuthorizationStatus.UNKNOWN, VerificationLevel.UNVERIFIED,
            null, observed, observed, 30000L, null, emptyList(), emptySet(),
            emptyList(), null, 0, null, "Inspect evidence")

    private val first = ProfessionalActivityEvent("USB", ProfessionalEventSeverity.INFO, "Attached", Instant.ofEpochMilli(1000))
    private val second = ProfessionalActivityEvent("BLE", ProfessionalEventSeverity.WARNING, "Permission required", Instant.ofEpochMilli(2000))
    private val unknown = ProfessionalActivityEvent("USB", ProfessionalEventSeverity.UNKNOWN, "Unclassified", null)
    private val events = listOf(first, second, unknown)

    @Test fun activitySortsNewestFirst() {
        assertEquals(listOf(second, first, unknown), filterProfessionalActivity(events, null, null, "", null))
    }
    @Test fun activityFiltersSource() {
        assertEquals(listOf(first, unknown), filterProfessionalActivity(events, "USB", null, "", null))
    }
    @Test fun activityFiltersSeverity() {
        assertEquals(listOf(second), filterProfessionalActivity(events, null, ProfessionalEventSeverity.WARNING, "", null))
    }
    @Test fun activitySearchIgnoresCase() {
        assertEquals(listOf(second), filterProfessionalActivity(events, null, null, "PERMISSION", null))
    }
    @Test fun activityTimeFilterExcludesUnknownTimes() {
        assertEquals(listOf(second), filterProfessionalActivity(events, null, null, "", Instant.ofEpochMilli(2000)))
    }
    @Test fun filtersNeverMutateSource() {
        filterProfessionalActivity(events, "missing", null, "", null)
        assertEquals(3, events.size)
        assertEquals(first, events[0])
    }
    @Test fun unknownSeverityIsNotOperational() {
        assertEquals(ProfessionalStatus.UNAVAILABLE, professionalEventColor(ProfessionalEventSeverity.UNKNOWN))
    }
    @Test fun staleOperationalEvidenceCannotBeHealthy() {
        assertEquals(ProfessionalStatus.UNAVAILABLE, professionalHealthStatus(record(EngineHealthState.OPERATIONAL, 70000L), now))
    }
    @Test fun detectionIsNotVerifiedOperation() {
        assertEquals(ProfessionalStatus.UNAVAILABLE, professionalHealthStatus(record(EngineHealthState.ONLINE), now))
        assertEquals(ProfessionalStatus.UNAVAILABLE, professionalHealthStatus(record(EngineHealthState.AWAITING_RESPONSE), now))
    }
    @Test fun failureAndDegradationStayDistinct() {
        assertEquals(ProfessionalStatus.FAULT, professionalHealthStatus(record(EngineHealthState.FAILED), now))
        assertEquals(ProfessionalStatus.WARNING, professionalHealthStatus(record(EngineHealthState.DEGRADED), now))
    }
    @Test fun coverageUsesFreshRecordsNotCachedCounts() {
        val a = record(EngineHealthState.OPERATIONAL)
        val b = record(EngineHealthState.OPERATIONAL, 1L, MonitoredComponentId.BLE_TRANSPORT)
        val s = SystemHealthSnapshot(mapOf(a.componentId to a, b.componentId to b), 2, 0, 0, 0, 0, 0, 0, 1, false, null, now)
        val c = professionalHealthCoverage(s, now)
        assertEquals(1, c.operational)
        assertEquals(1, c.unavailable)
        assertEquals(0.5f, c.fraction!!, 0.0001f)
    }
    @Test fun noFreshEvidenceHasNoCoveragePercentage() {
        assertNull(ProfessionalHealthCoverage(0, 0, 0, 1, 0, 1).fraction)
    }
    @Test fun absentMetricsStayNull() {
        val m = ProfessionalResourceMetrics()
        assertNull(m.cpuPercent)
        assertNull(m.memoryPercent)
        assertNull(m.storagePercent)
        assertNull(m.temperatureC)
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidPercentRejected() { ProfessionalResourceMetrics(cpuPercent = 101f) }
    @Test fun trendExcludesFutureAndExpiredSamples() {
        val end = 100000000L
        val valid = ProfessionalHealthSample(end - 1000L, ProfessionalResourceMetrics(memoryPercent = 50f))
        val samples = listOf(ProfessionalHealthSample(end + 1L, ProfessionalResourceMetrics()),
            valid, ProfessionalHealthSample(1L, ProfessionalResourceMetrics()))
        assertEquals(listOf(valid), professionalRecentHealthSamples(samples, end))
    }
}
