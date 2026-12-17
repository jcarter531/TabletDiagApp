package com.tabletdiag

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject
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

fun professionalReportEntry(report: SanitizedDiagnosticReport): ProfessionalReportEntry {
    // Measure the same sanitized UTF-8 representation used by the export action.
    val size = runCatching { professionalReportJson(report).toString(2).toByteArray(Charsets.UTF_8).size.toLong() }
        .getOrNull()
    return ProfessionalReportEntry(report.reportId, "Sanitized diagnostic report", ProfessionalReportType.DIAGNOSTIC,
        null, if (size != null) ProfessionalReportResult.UNKNOWN else ProfessionalReportResult.ERROR,
        Instant.ofEpochMilli(report.generatedEpochMs), size)
}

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

/** Re-sanitize every supplied record before display, persistence or external export. */
fun requireProfessionalSanitizedReport(report: SanitizedDiagnosticReport): SanitizedDiagnosticReport {
    val regenerated = OperationsSupportEngine().generateSanitizedReport(
        report.reportId, report.generatedEpochMs, report.topologySummary,
        report.healthSummary, report.incidentSummaries)
    require(report.verifyChecksum() && regenerated.canonicalSha256 == report.canonicalSha256) {
        "Report is invalid or contains non-allowlisted metadata"
    }
    return regenerated
}

fun professionalReportJson(report: SanitizedDiagnosticReport): JSONObject {
    val safe = requireProfessionalSanitizedReport(report)
    return JSONObject().put("schema", 1).put("reportId", safe.reportId)
        .put("generatedEpochMs", safe.generatedEpochMs).put("productIdentity", safe.productIdentity)
        .put("topology", safe.topologySummary).put("health", safe.healthSummary)
        .put("incidents", JSONArray(safe.incidentSummaries)).put("redactionApplied", true)
        .put("sha256", safe.canonicalSha256)
}

private fun restoreProfessionalReport(json: JSONObject): SanitizedDiagnosticReport {
    require(json.keys().asSequence().toSet() == setOf("schema", "reportId", "generatedEpochMs",
        "productIdentity", "topology", "health", "incidents", "redactionApplied", "sha256"))
    require(json.get("schema") == 1 && json.get("redactionApplied") == true)
    val epoch = json.get("generatedEpochMs")
    require(epoch is Int || epoch is Long)
    val incidents = json.get("incidents") as? JSONArray ?: error("Invalid incident summaries")
    require(incidents.length() <= 256)
    fun string(key: String) = json.get(key) as? String ?: error("Invalid report field")
    return requireProfessionalSanitizedReport(SanitizedDiagnosticReport(
        string("reportId"), string("productIdentity"), (epoch as Number).toLong(),
        string("topology"), string("health"),
        List(incidents.length()) { incidents.get(it) as? String ?: error("Invalid incident summary") },
        true, string("sha256")))
}

/** Bounded archive in an app-private directory. Failed or corrupt reads are not silently replaced. */
class ProfessionalReportHistory(private val directory: File) {
    private val archive = File(directory, "sanitized-reports.json")
    private val maxBytes = 4 * 1024 * 1024
    @Synchronized fun load(): List<SanitizedDiagnosticReport> {
        if (!archive.exists()) return emptyList()
        check(archive.isFile && archive.length() in 1L..maxBytes.toLong()) { "Invalid report archive" }
        // Bound the actual stream as well as the initial length: a file may change during a read.
        val bytes = archive.inputStream().buffered().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(count <= maxBytes - out.size()) { "Report archive exceeds size limit" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        check(bytes.isNotEmpty()) { "Invalid report archive" }
        val decoded = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        require('\u0000' !in decoded) { "Invalid report archive character" }
        val tokens = org.json.JSONTokener(decoded)
        val array = tokens.nextValue() as? JSONArray ?: error("Invalid report archive")
        require(tokens.nextClean() == '\u0000') { "Trailing report archive data" }
        require(array.length() <= 200)
        val reports = List(array.length()) { restoreProfessionalReport(array.getJSONObject(it)) }
        require(reports.map { it.reportId }.distinct().size == reports.size)
        return reports.sortedByDescending { it.generatedEpochMs }
    }

    @Synchronized fun append(report: SanitizedDiagnosticReport): List<SanitizedDiagnosticReport> {
        val safe = requireProfessionalSanitizedReport(report)
        val old = load()
        require(old.none { it.reportId == safe.reportId }) { "Report timestamp already recorded" }
        val next = (old + safe).sortedByDescending { it.generatedEpochMs }.take(200)
        val bytes = JSONArray(next.map { professionalReportJson(it) }).toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= maxBytes)
        check(directory.isDirectory || directory.mkdirs()) { "Report directory unavailable" }
        val temp = File.createTempFile("report-", ".tmp", directory)
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            Files.move(temp.toPath(), archive.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        return next
    }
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
            Text("Up to 200 locally archived sanitized reports")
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
