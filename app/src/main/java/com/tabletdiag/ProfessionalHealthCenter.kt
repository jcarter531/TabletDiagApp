package com.tabletdiag

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Operational coverage is not a composite health score or physical certification. */
data class ProfessionalHealthCoverage(val operational: Int, val warnings: Int, val faults: Int,
    val unavailable: Int, val observed: Int, val total: Int) {
    val fraction: Float? get() = if (observed == 0 || total == 0) null else operational.toFloat() / total
}

fun professionalHealthStatus(record: MonitoredComponentRecord, now: Long): ProfessionalStatus =
    when {
        record.isEvidenceStale(now) -> ProfessionalStatus.UNAVAILABLE
        record.status == EngineHealthState.OPERATIONAL -> ProfessionalStatus.OPERATIONAL
        record.status == EngineHealthState.FAILED -> ProfessionalStatus.FAULT
        record.status in setOf(EngineHealthState.DEGRADED, EngineHealthState.NOT_RESPONDING) -> ProfessionalStatus.WARNING
        else -> ProfessionalStatus.UNAVAILABLE
    }

fun professionalHealthCoverage(snapshot: SystemHealthSnapshot, now: Long): ProfessionalHealthCoverage {
    val records = snapshot.records.values
    val statuses = records.map { professionalHealthStatus(it, now) }
    return ProfessionalHealthCoverage(statuses.count { it == ProfessionalStatus.OPERATIONAL },
        statuses.count { it == ProfessionalStatus.WARNING }, statuses.count { it == ProfessionalStatus.FAULT },
        statuses.count { it == ProfessionalStatus.UNAVAILABLE }, records.count { !it.isEvidenceStale(now) },
        records.size)
}

/** Values must come from actual measurements, not a default or a synthetic trend. */
data class ProfessionalResourceMetrics(val cpuPercent: Float? = null, val memoryPercent: Float? = null,
    val storagePercent: Float? = null, val temperatureC: Float? = null) {
    init {
        listOfNotNull(cpuPercent, memoryPercent, storagePercent).forEach { require(it.isFinite() && it in 0f..100f) }
        temperatureC?.let { require(it.isFinite() && it >= -273.15f) }
    }
}
data class ProfessionalHealthSample(val epochMs: Long, val metrics: ProfessionalResourceMetrics) {
    init { require(epochMs > 0) }
}

fun professionalRecentHealthSamples(samples: List<ProfessionalHealthSample>, now: Long): List<ProfessionalHealthSample> =
    samples.filter { it.epochMs <= now && now - it.epochMs <= 86_400_000L }.sortedBy { it.epochMs }

@Composable
private fun ProfessionalHealthGauge(label: String, fraction: Float?, display: String?, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            if (fraction != null) CircularProgressIndicator(progress = fraction, modifier = Modifier.fillMaxSize(),
                color = StudioBoxProfessionalTokens.Accent, trackColor = StudioBoxProfessionalTokens.Border)
            Text(display ?: "N/A", style = MaterialTheme.typography.labelMedium)
        }
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ProfessionalHealthTrends(samples: List<ProfessionalHealthSample>?, now: Long) {
    val recent = professionalRecentHealthSamples(samples.orEmpty(), now)
    val cpu = recent.mapNotNull { s -> s.metrics.cpuPercent?.let { s.epochMs to it } }
    val memory = recent.mapNotNull { s -> s.metrics.memoryPercent?.let { s.epochMs to it } }
    if (cpu.size < 2 && memory.size < 2) {
        Text("Measured 24-hour trend unavailable")
        return
    }
    Text(listOfNotNull(if (cpu.size >= 2) "CPU (blue)" else null,
        if (memory.size >= 2) "Memory (green)" else null).joinToString(" · ") + " · 0–100%")
    val accent = StudioBoxProfessionalTokens.Accent
    val operational = StudioBoxProfessionalTokens.Operational
    Canvas(Modifier.fillMaxWidth().height(100.dp)) {
        fun drawSeries(values: List<Pair<Long, Float>>, color: Color) {
            values.zipWithNext().forEach { (a, b) ->
                fun point(p: Pair<Long, Float>) = Offset(
                    ((p.first - (now - 86_400_000L)).toDouble() / 86_400_000.0).toFloat() * size.width,
                    (1f - p.second / 100f) * size.height)
                drawLine(color, point(a), point(b), strokeWidth = 2.dp.toPx())
            }
        }
        drawSeries(cpu, accent)
        drawSeries(memory, operational)
    }
    val temp = recent.mapNotNull { it.metrics.temperatureC }
    Text(if (temp.isEmpty()) "Battery temperature history unavailable" else "Recorded battery temperature range: ${temp.minOrNull()}–${temp.maxOrNull()} °C")
}

@Composable
fun ProfessionalHealthCenter(
    health: SystemHealthSnapshot?, incidents: IncidentSnapshot?, snapshot: CentralSessionSnapshot,
    metrics: ProfessionalResourceMetrics? = null, devices: List<ProfessionalDeviceRow>? = null,
    samples: List<ProfessionalHealthSample>? = null,
    onRefresh: (() -> Unit)? = null, onFullCheck: (() -> Unit)? = null,
    onDeviceDiagnostic: ((String) -> Unit)? = null, onIncidentDetails: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier, now: Long = System.currentTimeMillis()
) {
    val coverage = health?.let { professionalHealthCoverage(it, now) }
    val idle = !snapshot.isOperationInFlight && snapshot.uncertainInFlightOperationId == null
    val safeCheck = idle && snapshot.authorizationState != CentralAuthorizationState.ARMED
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Health Center", style = MaterialTheme.typography.headlineMedium)
        Text("System health, service status, diagnostics and fault management")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfessionalAction("Refresh", onRefresh != null, { onRefresh?.invoke() })
            ProfessionalAction("Run Full Health Check", safeCheck && onFullCheck != null, { onFullCheck?.invoke() })
        }
        if (!safeCheck) Text("Diagnostics require a disarmed, idle session with no uncertain write.")
        ProfessionalPanel("Overall Health", Modifier.fillMaxWidth()) {
            val fraction = coverage?.fraction
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ProfessionalHealthGauge("Operational coverage", fraction, fraction?.let { "${(it * 100).toInt()}%" })
                Column {
                    Text(health?.primaryAlertSummary ?: "No alert summary supplied")
                    Text("Coverage of monitored components, not physical certification.")
                    Text("Fresh observations: " + (coverage?.let { "${it.observed} / ${it.total}" } ?: "Unavailable"))
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfessionalMetric("Operational", coverage?.operational?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Warnings", coverage?.warnings?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Faults", coverage?.faults?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Components", coverage?.total?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Devices", devices?.size?.toString(), Modifier.width(136.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val left: @Composable (Modifier) -> Unit = { m ->
                Column(m, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfessionalPanel("System Health Metrics", Modifier.fillMaxWidth()) {
                        Text("Measured RAM and app storage utilization; battery sensor temperature. Device-wide CPU usage may be unavailable.",
                            style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            listOf("CPU" to metrics?.cpuPercent, "Memory" to metrics?.memoryPercent,
                                "Storage" to metrics?.storagePercent).forEach { (label, value) ->
                                ProfessionalHealthGauge(label, value?.div(100f), value?.let { "${it}%" })
                            }
                            ProfessionalHealthGauge("Battery temp", null, metrics?.temperatureC?.let { "${it}°C" })
                        }
                    }
                    ProfessionalPanel("Device Diagnostics", Modifier.fillMaxWidth()) {
                        if (devices == null) Text("Device evidence unavailable")
                        else if (devices.isEmpty()) Text("No devices in supplied inventory")
                        else devices.forEach { d ->
                            Text("${d.name} · ${d.type} · ${d.status}")
                            ProfessionalAction("Run diagnostic", safeCheck && onDeviceDiagnostic != null,
                                { onDeviceDiagnostic?.invoke(d.id) })
                        }
                    }
                    ProfessionalPanel("Health Trends (Last 24 Hours)", Modifier.fillMaxWidth()) {
                        ProfessionalHealthTrends(samples, now)
                    }
                }
            }
            val right: @Composable (Modifier) -> Unit = { m ->
                Column(m, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ProfessionalPanel("Service Checks", Modifier.fillMaxWidth()) {
                        if (health == null) Text("Service evidence unavailable")
                        else health.records.values.sortedBy { it.displayName }.forEach { record ->
                            val stale = record.isEvidenceStale(now)
                            Text(record.displayName)
                            ProfessionalStatusLabel(if (stale) "Evidence stale" else record.status.name,
                                professionalHealthStatus(record, now))
                            Text("Verification: " + record.verificationLevel.name, style = MaterialTheme.typography.bodySmall)
                            record.failureReason?.let { Text(it) }
                            Text(record.recommendedNextAction, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    ProfessionalPanel("Warnings & Faults", Modifier.fillMaxWidth()) {
                        val active = incidents?.incidents?.filter { it.resolutionState != IncidentResolutionState.RESOLVED &&
                            it.severity != IncidentSeverity.INFO }?.sortedByDescending { it.lastSeenEpochMs }
                        if (active == null) Text("Incident evidence unavailable")
                        else if (active.isEmpty()) Text("No active warnings or faults in supplied incidents")
                        else active.forEach { incident ->
                            ProfessionalStatusLabel(incident.severity.name, professionalEventColor(professionalIncidentEvent(incident).severity))
                            Text(incident.evidenceSummary)
                            Text(incident.recommendedNextAction)
                            ProfessionalAction("View details", onIncidentDetails != null, { onIncidentDetails?.invoke(incident.incidentId) })
                        }
                    }
                    ProfessionalPanel("Fault Summary", Modifier.fillMaxWidth()) {
                        IncidentSeverity.values().forEach { level ->
                            Text(level.name + ": " + (incidents?.incidents?.count {
                                it.severity == level && it.resolutionState != IncidentResolutionState.RESOLVED
                            }?.toString() ?: "Unavailable"))
                        }
                    }
                }
            }
            if (maxWidth >= 720.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                left(Modifier.weight(1f)); right(Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                left(Modifier.fillMaxWidth()); right(Modifier.fillMaxWidth())
            }
        }
    }
}
