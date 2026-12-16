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

enum class ProfessionalReportType(val label: String) {
    DEVICE("Device"), OPERATION("Operation"), DIAGNOSTIC("Diagnostic"), SECURITY("Security"), CUSTOM("Custom")
}
enum class ProfessionalReportResult { SUCCESS, WARNING, ERROR, UNKNOWN }

/** A report checksum is not an operation outcome. Unknown outcomes remain unknown. */
data class ProfessionalReportEntry(
    val id: String, val name: String, val type: ProfessionalReportType, val target: String?,
    val result: ProfessionalReportResult, val created: Instant?, val byteCount: Long?
) {
    init { require(id.isNotBlank() && name.isNotBlank()); require(byteCount == null || byteCount >= 0) }
}

fun professionalReportEntry(report: SanitizedDiagnosticReport): ProfessionalReportEntry =
    ProfessionalReportEntry(report.reportId, "Sanitized diagnostic report", ProfessionalReportType.DIAGNOSTIC,
        null, if (report.verifyChecksum()) ProfessionalReportResult.UNKNOWN else ProfessionalReportResult.ERROR,
        Instant.ofEpochMilli(report.generatedEpochMs), null)

fun filterProfessionalReports(entries: List<ProfessionalReportEntry>, type: ProfessionalReportType?,
    query: String): List<ProfessionalReportEntry> = entries.filter {
    (type == null || it.type == type) && (query.isBlank() ||
        listOfNotNull(it.name, it.target, it.type.label, it.result.name).any { field -> field.contains(query, true) })
}.sortedWith(compareByDescending<ProfessionalReportEntry> { it.created })

fun professionalReportStatus(result: ProfessionalReportResult): ProfessionalStatus = when (result) {
    ProfessionalReportResult.SUCCESS -> ProfessionalStatus.OPERATIONAL
    ProfessionalReportResult.WARNING -> ProfessionalStatus.WARNING
    ProfessionalReportResult.ERROR -> ProfessionalStatus.FAULT
    ProfessionalReportResult.UNKNOWN -> ProfessionalStatus.UNAVAILABLE
}

@Composable
fun ProfessionalReports(
    reports: List<ProfessionalReportEntry>?,
    onGenerate: (() -> Unit)? = null, onView: ((String) -> Unit)? = null,
    onExport: ((String) -> Unit)? = null, modifier: Modifier = Modifier
) {
    var type by remember { mutableStateOf<ProfessionalReportType?>(null) }
    var query by remember { mutableStateOf("") }
    val visible = reports?.let { filterProfessionalReports(it, type, query) }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("Reports", style = MaterialTheme.typography.headlineMedium)
                Text("Generate, view and manage system, device and operation reports.")
            }
            ProfessionalAction("Generate Report", onGenerate != null, { onGenerate?.invoke() })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfessionalMetric("Total Reports", reports?.size?.toString(), Modifier.width(160.dp))
            ProfessionalMetric("Successful", reports?.count { it.result == ProfessionalReportResult.SUCCESS }?.toString(), Modifier.width(160.dp))
            ProfessionalMetric("Warnings", reports?.count { it.result == ProfessionalReportResult.WARNING }?.toString(), Modifier.width(160.dp))
            ProfessionalMetric("Errors", reports?.count { it.result == ProfessionalReportResult.ERROR }?.toString(), Modifier.width(160.dp))
        }
        if (reports?.any { it.result == ProfessionalReportResult.UNKNOWN } == true)
            Text("Reports with unknown outcomes are counted in total reports only.")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf<ProfessionalReportType?>(null) + ProfessionalReportType.values().toList()).forEach { option ->
                FilterChip(selected = type == option, onClick = { type = option },
                    label = { Text(option?.let { it.label + " Reports" } ?: "All Reports") },
                    modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        ProfessionalPanel("Report History", Modifier.fillMaxWidth()) {
            Text("Recent and archived reports")
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search reports") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Column(Modifier.horizontalScroll(rememberScrollState()).widthIn(min = 850.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    listOf("Report Name", "Type", "Device / Target", "Status", "Date & Time", "Size", "Actions").forEachIndexed { i, label ->
                        Text(label, Modifier.weight(if (i == 0 || i == 6) 1.7f else 1f))
                    }
                }
                val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
                if (visible == null) Text("Report history unavailable")
                else if (visible.isEmpty()) Text("No matching supplied reports")
                else visible.take(200).forEach { report ->
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(report.name, Modifier.weight(1.7f))
                        Text(report.type.label, Modifier.weight(1f))
                        Text(report.target ?: "Unknown", Modifier.weight(1f))
                        Box(Modifier.weight(1f)) { ProfessionalStatusLabel(report.result.name, professionalReportStatus(report.result)) }
                        Text(report.created?.let { formatter.format(it) } ?: "Unknown", Modifier.weight(1f))
                        Text(report.byteCount?.let { "$it B" } ?: "Unknown", Modifier.weight(1f))
                        Row(Modifier.weight(1.7f)) {
                            TextButton(onClick = { onView?.invoke(report.id) }, enabled = onView != null) { Text("View") }
                            TextButton(onClick = { onExport?.invoke(report.id) }, enabled = onExport != null) { Text("Export") }
                        }
                    }
                }
                if ((visible?.size ?: 0) > 200) Text("Showing newest 200 matching reports; refine filters for earlier entries.")
            }
        }
    }
}
