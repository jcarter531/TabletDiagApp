package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Host-supplied project data. A transport session is not automatically a project. */
data class ProfessionalProjectContext(val name: String, val objective: String?, val startedLabel: String?) {
    init { require(name.isNotBlank()) }
}

/** Observed progress only; no estimates or successful completion are inferred. */
data class ProfessionalTaskEvidence(
    val title: String, val detail: String, val completedUnits: Long? = null, val totalUnits: Long? = null
) {
    init {
        require(title.isNotBlank())
        require((completedUnits == null) == (totalUnits == null))
        if (completedUnits != null && totalUnits != null) {
            require(totalUnits > 0 && completedUnits in 0..totalUnits)
        }
    }
    val progress: Float? get() = if (completedUnits != null && totalUnits != null)
        (completedUnits.toDouble() / totalUnits).toFloat() else null
}

data class ProfessionalWorkEntry(val title: String, val detail: String, val status: ProfessionalStatus)

enum class ProfessionalWorkspaceTask(val label: String, val route: ProfessionalToolRoute) {
    DEVICE_ANALYSIS("Device Analysis", ProfessionalToolRoute.INTELLIGENCE),
    FILE_EXPLORER("File Explorer", ProfessionalToolRoute.FILES),
    FIRMWARE("Firmware Operations", ProfessionalToolRoute.FIRMWARE),
    COMMAND_LEARNING("Command Learning", ProfessionalToolRoute.PROTOCOL),
    CONFIGURATION("Configuration & Tuning", ProfessionalToolRoute.COMMAND_CENTER)
}

enum class ProfessionalWorkspaceQuickControl(val label: String, val route: ProfessionalToolRoute) {
    SCAN("Scan", ProfessionalToolRoute.SCANNER), EXPLORE("Explore", ProfessionalToolRoute.FILES),
    BACKUP("Backup tools", ProfessionalToolRoute.FIRMWARE), FLASH("Flash tools", ProfessionalToolRoute.ADB_FASTBOOT),
    TERMINAL("Terminal", ProfessionalToolRoute.SERIAL), CONFIG("Config", ProfessionalToolRoute.COMMAND_CENTER)
}

@Composable
fun ProfessionalWorkspace(
    snapshot: CentralSessionSnapshot,
    bindings: ProfessionalToolBindings,
    project: ProfessionalProjectContext? = null,
    activeTask: ProfessionalTaskEvidence? = null,
    recentWork: List<ProfessionalWorkEntry>? = null,
    completedTasks: Set<ProfessionalWorkspaceTask> = emptySet(),
    onNewProject: (() -> Unit)? = null,
    onOpenProject: (() -> Unit)? = null,
    onViewHistory: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Workspace", style = MaterialTheme.typography.headlineMedium)
        Text("Engineering workspace for device operations, analysis and development.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfessionalAction("New Project", onNewProject != null, { onNewProject?.invoke() })
            OutlinedButton(onClick = { onOpenProject?.invoke() }, enabled = onOpenProject != null,
                modifier = Modifier.heightIn(min = 48.dp)) { Text("Open Project") }
        }
        ProfessionalPanel(project?.let { "Project: " + it.name } ?: "Project context unavailable", Modifier.fillMaxWidth()) {
            Text("Session: " + snapshot.sessionId.ifBlank { "None" })
            Text("Started: " + (project?.startedLabel ?: "Unavailable"))
            Text("Objective: " + (project?.objective ?: "Unavailable"))
            if (onNewProject == null || onOpenProject == null) Text("One or more project actions are currently unavailable; check the workspace status.")
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val devicePanel: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Device Context", m) {
                    Text("Connection: " + professionalConnectionLabel(snapshot.connectionState))
                    Text("Reported target: " + (snapshot.targetDeviceId ?: "None"))
                    Text("Interface: " + (snapshot.transportType ?: "Unavailable"))
                    Text("Authorization: " + professionalAuthorizationLabel(snapshot.authorizationState))
                    Text("Bridge identity does not establish downstream identity.", style = MaterialTheme.typography.bodySmall)
                }
            }
            val taskPanel: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Workspace Tasks", m) {
                    ProfessionalWorkspaceTask.values().forEach { task ->
                        OutlinedButton(onClick = { bindings.open(task.route) }, enabled = bindings.has(task.route),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(task.label + if (task in completedTasks) " · Complete" else "")
                        }
                    }
                }
            }
            val controlsPanel: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Quick Controls", m) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = if (maxWidth.value / fontScale >= 260f) 2 else 1
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ProfessionalWorkspaceQuickControl.values().toList().chunked(columns).forEach { group ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    group.forEach { control ->
                                        ProfessionalAction(control.label, bindings.has(control.route),
                                            { bindings.open(control.route) }, Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (maxWidth.value / fontScale >= 840f) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    devicePanel(Modifier.weight(1f))
                    taskPanel(Modifier.weight(1f))
                    controlsPanel(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    devicePanel(Modifier.fillMaxWidth())
                    taskPanel(Modifier.fillMaxWidth())
                    controlsPanel(Modifier.fillMaxWidth())
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val task: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Active Task", m) {
                    if (snapshot.uncertainInFlightOperationId != null)
                        ProfessionalStatusLabel("Uncertain write requires review", ProfessionalStatus.WARNING)
                    if (activeTask == null) {
                        Text(if (snapshot.isOperationInFlight) "Operation reported; details unavailable" else "No task evidence supplied")
                    } else {
                        Text(activeTask.title)
                        Text(activeTask.detail)
                        val progress = activeTask.progress
                        if (progress != null) {
                            LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                            Text("${activeTask.completedUnits} / ${activeTask.totalUnits} units")
                        } else Text("Measured progress unavailable")
                    }
                }
            }
            val history: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Recent Work", m) {
                    if (recentWork == null) Text("Work history unavailable")
                    else if (recentWork.isEmpty()) Text("No entries in supplied history")
                    else recentWork.forEach { entry ->
                        ProfessionalStatusLabel(entry.title, entry.status)
                        Text(entry.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    ProfessionalAction("View All", onViewHistory != null, { onViewHistory?.invoke() })
                }
            }
            if (maxWidth.value / fontScale >= 600f) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    task(Modifier.weight(1f))
                    history(Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    task(Modifier.fillMaxWidth())
                    history(Modifier.fillMaxWidth())
                }
            }
        }
    }
}
