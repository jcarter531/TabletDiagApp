package com.tabletdiag

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

enum class ProfessionalToolCategory(val label: String) {
    DIAGNOSTIC("Diagnostic"), FIRMWARE("Flash / Firmware"),
    COMMUNICATION("Communication"), MAINTENANCE("Maintenance")
}

/** Navigation destinations only. Opening a workspace never grants hardware authorization. */
enum class ProfessionalToolRoute(val existingPage: String?) {
    SCANNER("Dashboard"), FILES("Files"), FIRMWARE("Memory Explorer"),
    SERIAL("USB"), ADB_FASTBOOT("Tools"), USB("USB"), MEMORY("Memory Explorer"),
    PROTOCOL("Discovery"), RECOVERY(null), INTELLIGENCE("Intelligence"),
    COMMAND_CENTER("Command Center"), HISTORY("Session History"), BLE("BLE"),
    ROOT("Root"), THERMOSTAT("W960T"), PROJECTS("Workspace")
}

enum class ProfessionalTool(
    val title: String, val category: ProfessionalToolCategory, val description: String,
    val primaryLabel: String, val primaryRoute: ProfessionalToolRoute,
    val secondaryLabel: String, val secondaryRoute: ProfessionalToolRoute
) {
    SCANNER("Hardware Scanner", ProfessionalToolCategory.DIAGNOSTIC,
        "Discover and inspect available hardware.", "Scan", ProfessionalToolRoute.SCANNER, "Details", ProfessionalToolRoute.INTELLIGENCE),
    FILES("File Explorer", ProfessionalToolCategory.MAINTENANCE,
        "Browse device files through supported transports.", "Open", ProfessionalToolRoute.FILES, "Browse", ProfessionalToolRoute.FILES),
    FIRMWARE("Firmware Manager", ProfessionalToolCategory.FIRMWARE,
        "Inspect firmware and open guarded flashing tools.", "Flash tools", ProfessionalToolRoute.ADB_FASTBOOT, "Manage", ProfessionalToolRoute.FIRMWARE),
    SERIAL("Serial Terminal", ProfessionalToolCategory.COMMUNICATION,
        "Serial / UART communication and session logs.", "Connect", ProfessionalToolRoute.SERIAL, "Logs", ProfessionalToolRoute.HISTORY),
    ADB_FASTBOOT("ADB / Fastboot", ProfessionalToolCategory.COMMUNICATION,
        "Android diagnostics and guarded device operations.", "Connect", ProfessionalToolRoute.ADB_FASTBOOT, "Commands", ProfessionalToolRoute.ADB_FASTBOOT),
    USB("USB Tools", ProfessionalToolCategory.DIAGNOSTIC,
        "USB descriptors, interfaces and guarded transfers.", "Analyze", ProfessionalToolRoute.USB, "Test", ProfessionalToolRoute.USB),
    MEMORY("Memory & Partitions", ProfessionalToolCategory.FIRMWARE,
        "Inspect supported storage and partition evidence.", "Analyze", ProfessionalToolRoute.MEMORY, "Explore", ProfessionalToolRoute.MEMORY),
    PROTOCOL("Protocol Analyzer", ProfessionalToolCategory.COMMUNICATION,
        "Discover commands and inspect actual transport responses.", "Capture", ProfessionalToolRoute.PROTOCOL, "Analyze", ProfessionalToolRoute.INTELLIGENCE),
    RECOVERY("Recovery & Repair", ProfessionalToolCategory.MAINTENANCE,
        "Review incidents and available health checks.", "Health checks", ProfessionalToolRoute.RECOVERY, "Review incidents", ProfessionalToolRoute.RECOVERY)
}

fun professionalToolsFor(category: ProfessionalToolCategory?): List<ProfessionalTool> =
    ProfessionalTool.values().filter { category == null || it.category == category }

/** A callback means a real host navigation binding exists, not that a device is operational. */
class ProfessionalToolBindings(routes: Map<ProfessionalToolRoute, () -> Unit>) {
    private val routes = routes.toMap()
    fun has(route: ProfessionalToolRoute): Boolean = routes.containsKey(route)
    fun open(route: ProfessionalToolRoute): Boolean {
        val action = routes[route] ?: return false
        action()
        return true
    }
}

/** Preserve readable tool-card widths when Android text size increases. */
fun professionalToolColumns(contentWidthDp: Float, fontScale: Float): Int {
    val width = contentWidthDp / fontScale.coerceAtLeast(1f)
    return if (width >= 840f) 3 else if (width >= 480f) 2 else 1
}

@Composable
fun ProfessionalTools(
    bindings: ProfessionalToolBindings,
    evidence: Map<ProfessionalTool, ProfessionalStatus> = emptyMap(),
    modifier: Modifier = Modifier
) {
    var category by remember { mutableStateOf<ProfessionalToolCategory?>(null) }
    val fontScale = LocalDensity.current.fontScale
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Tools", style = MaterialTheme.typography.headlineMedium)
        Text("Advanced diagnostic, engineering and device management utilities")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf<ProfessionalToolCategory?>(null) + ProfessionalToolCategory.values().toList()).forEach { item ->
                FilterChip(selected = category == item, onClick = { category = item },
                    label = { Text(item?.label ?: "All Tools") }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = professionalToolColumns(maxWidth.value, fontScale)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                professionalToolsFor(category).chunked(columns).forEach { group ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        group.forEach { tool ->
                            ProfessionalPanel(tool.title, Modifier.weight(1f).fillMaxHeight()) {
                                val status = evidence[tool] ?: ProfessionalStatus.UNAVAILABLE
                                ProfessionalStatusLabel(if (status == ProfessionalStatus.UNAVAILABLE) "Evidence unavailable"
                                    else status.name.lowercase().replaceFirstChar { it.uppercase() }, status)
                                Text(tool.description, style = MaterialTheme.typography.bodySmall)
                                ProfessionalAction(tool.primaryLabel, bindings.has(tool.primaryRoute),
                                    { bindings.open(tool.primaryRoute) }, Modifier.fillMaxWidth())
                                OutlinedButton(onClick = { bindings.open(tool.secondaryRoute) },
                                    enabled = bindings.has(tool.secondaryRoute),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tool.secondaryLabel) }
                                if (!bindings.has(tool.primaryRoute) || !bindings.has(tool.secondaryRoute))
                                    Text("Unbound workspace action", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}
