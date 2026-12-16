package com.tabletdiag

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Severity is reported by the producer; unclassified log lines stay unclassified. */
enum class ProfessionalEventSeverity { INFO, WARNING, FAULT, UNKNOWN }
data class ProfessionalActivityEvent(val source: String, val severity: ProfessionalEventSeverity,
    val message: String, val observedUtc: Instant?) {
    init { require(source.isNotBlank() && message.isNotBlank()) }
}

fun professionalIncidentEvent(incident: HardwareIncident) = ProfessionalActivityEvent(
    incident.componentId.name, when (incident.severity) {
        IncidentSeverity.INFO -> ProfessionalEventSeverity.INFO
        IncidentSeverity.WARNING -> ProfessionalEventSeverity.WARNING
        IncidentSeverity.ERROR, IncidentSeverity.CRITICAL -> ProfessionalEventSeverity.FAULT
    }, incident.evidenceSummary.ifBlank { incident.category.name },
    incident.lastSeenEpochMs.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it) })

/** Existing history search returns sanitized text, but does not classify severity. */
fun professionalHistoryEvent(hit: HistorySearchHit) = ProfessionalActivityEvent(
    hit.logKind.name, ProfessionalEventSeverity.UNKNOWN,
    hit.sanitizedText.ifBlank { "Empty recorded line" }, hit.observedUtc)

fun filterProfessionalActivity(events: List<ProfessionalActivityEvent>, source: String?,
    severity: ProfessionalEventSeverity?, query: String, since: Instant?): List<ProfessionalActivityEvent> =
    events.filter { event ->
        (source == null || event.source == source) &&
        (severity == null || event.severity == severity) &&
        (query.isBlank() || event.message.contains(query, true) || event.source.contains(query, true)) &&
        (since == null || event.observedUtc?.let { !it.isBefore(since) } == true)
    }.sortedWith(compareByDescending<ProfessionalActivityEvent> { it.observedUtc })

fun professionalEventColor(severity: ProfessionalEventSeverity) = when (severity) {
    ProfessionalEventSeverity.INFO -> ProfessionalStatus.OPERATIONAL
    ProfessionalEventSeverity.WARNING -> ProfessionalStatus.WARNING
    ProfessionalEventSeverity.FAULT -> ProfessionalStatus.FAULT
    ProfessionalEventSeverity.UNKNOWN -> ProfessionalStatus.UNAVAILABLE
}

@Composable
fun ProfessionalActivity(events: List<ProfessionalActivityEvent>?, incidents: IncidentSnapshot?,
    onRefresh: (() -> Unit)? = null, onSanitizedExport: (() -> Unit)? = null,
    modifier: Modifier = Modifier, observedNow: Instant = Instant.now()) {
    var source by remember { mutableStateOf<String?>(null) }
    var severity by remember { mutableStateOf<ProfessionalEventSeverity?>(null) }
    var query by remember { mutableStateOf("") }
    var lastDay by remember { mutableStateOf(false) }
    val visible = events?.let { filterProfessionalActivity(it, source, severity, query,
        if (lastDay) observedNow.minusSeconds(86400) else null) }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Activity", style = MaterialTheme.typography.headlineMedium)
        Text("Chronological system activity and event log")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfessionalMetric("Supplied events", events?.size?.toString(), Modifier.width(144.dp))
            ProfessionalMetric("Informational", events?.count { it.severity == ProfessionalEventSeverity.INFO }?.toString(), Modifier.width(144.dp))
            ProfessionalMetric("Warnings", events?.count { it.severity == ProfessionalEventSeverity.WARNING }?.toString(), Modifier.width(144.dp))
            ProfessionalMetric("Faults", events?.count { it.severity == ProfessionalEventSeverity.FAULT }?.toString(), Modifier.width(144.dp))
            ProfessionalMetric("Active incidents", incidents?.openCount?.toString(), Modifier.width(144.dp))
        }
        if (events?.any { it.severity == ProfessionalEventSeverity.UNKNOWN } == true)
            Text("Unclassified entries are included in total events only.")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val sources = events.orEmpty().map { it.source }.distinct().sorted()
            var sourceMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { sourceMenu = true }) { Text(source ?: "All sources") }
                DropdownMenu(expanded = sourceMenu, onDismissRequest = { sourceMenu = false }) {
                    (listOf<String?>(null) + sources).forEach { option ->
                        DropdownMenuItem(text = { Text(option ?: "All sources") }, onClick = { source = option; sourceMenu = false })
                    }
                }
            }
            var severityMenu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { severityMenu = true }) { Text(severity?.name ?: "All severities") }
                DropdownMenu(expanded = severityMenu, onDismissRequest = { severityMenu = false }) {
                    (listOf<ProfessionalEventSeverity?>(null) + ProfessionalEventSeverity.values().toList()).forEach { option ->
                        DropdownMenuItem(text = { Text(option?.name ?: "All severities") }, onClick = { severity = option; severityMenu = false })
                    }
                }
            }
            FilterChip(selected = lastDay, onClick = { lastDay = !lastDay }, label = { Text(if (lastDay) "Last 24 hours" else "All times") })
            ProfessionalAction("Refresh", onRefresh != null, { onRefresh?.invoke() })
            ProfessionalAction("Export", onSanitizedExport != null, { onSanitizedExport?.invoke() })
            OutlinedButton(onClick = { source = null; severity = null; query = ""; lastDay = false }) { Text("Clear filters") }
        }
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Filter messages") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Filters do not delete stored activity or security audit records.", style = MaterialTheme.typography.bodySmall)
        ProfessionalPanel("Event / Message", Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth()) {
                Text("Time (local)", Modifier.weight(1f)); Text("Source", Modifier.weight(1f))
                Text("Severity", Modifier.weight(1f)); Text("Event / Message", Modifier.weight(3f))
            }
            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
            if (visible == null) Text("Activity evidence unavailable")
            else if (visible.isEmpty()) Text("No matching supplied events")
            else visible.take(200).forEach { event ->
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(event.observedUtc?.let { formatter.format(it) } ?: "Unknown", Modifier.weight(1f))
                    Text(event.source, Modifier.weight(1f))
                    Box(Modifier.weight(1f)) { ProfessionalStatusLabel(event.severity.name, professionalEventColor(event.severity)) }
                    Text(event.message, Modifier.weight(3f))
                }
            }
            if ((visible?.size ?: 0) > 200) Text("Showing newest 200 matching events; refine filters for earlier entries.")
        }
    }
}
