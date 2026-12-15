package com.tabletdiag

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

private fun Enum<*>.workspaceLabel() = name.replace('_', ' ')

private data class WorkspaceTool(val id: String, val category: String, val title: String, val risk: OperationRiskTier)
private val workspaceTools = listOf(
    WorkspaceTool("files","Storage","File Explorer",OperationRiskTier.READ_ONLY),
    WorkspaceTool("firmware-inspect","Firmware","Firmware Inspection",OperationRiskTier.READ_ONLY),
    WorkspaceTool("firmware-flash","Firmware","Firmware Flash",OperationRiskTier.NON_VOLATILE_WRITE),
    WorkspaceTool("firmware-compare","Firmware","Firmware Compare",OperationRiskTier.READ_ONLY),
    WorkspaceTool("memory","Storage","Memory Explorer",OperationRiskTier.READ_ONLY),
    WorkspaceTool("partitions","Storage","Partition Explorer",OperationRiskTier.READ_ONLY),
    WorkspaceTool("bulk","Transport","USB Bulk",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("control","Transport","USB Control",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("serial","Transport","Serial / HEX Terminal",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("adb","Transport","ADB",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("fastboot","Transport","Fastboot",OperationRiskTier.NON_VOLATILE_WRITE),
    WorkspaceTool("root","Diagnostics","Root Diagnostics",OperationRiskTier.READ_ONLY),
    WorkspaceTool("commands","Diagnostics","Command Center",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("learning","Diagnostics","Command Learning",OperationRiskTier.STATE_MUTATING),
    WorkspaceTool("snapshots","Recovery","Snapshots",OperationRiskTier.READ_ONLY),
    WorkspaceTool("recovery","Recovery","Recovery",OperationRiskTier.DESTRUCTIVE_RECOVERY)
)

/** Host owns sessions and all authorization. Callbacks must use existing guarded backends.
 * Optional telemetry is absent unless explicitly supplied by a real producer.
 */
@Composable
fun StudioBoxSixTabWorkspace(
    navigationState: StudioBoxNavigationState,
    onNavigationChange: (StudioBoxNavigationState) -> Unit,
    sessionSnapshot: CentralSessionSnapshot,
    healthSnapshot: SystemHealthSnapshot,
    incidentSnapshot: IncidentSnapshot,
    liveConsoleText: String,
    liveConsoleHex: String,
    onDisarmRequested: () -> Unit,
    onDisconnectRequested: () -> Unit,
    onClearConsole: () -> Unit,
    onTriggerSafeRecovery: () -> Unit,
    onLaunchLegacyWorkspace: () -> Unit,
    liveConsoleAscii: String? = null,
    liveConsoleDecoded: String? = null,
    txCount: Long? = null,
    rxCount: Long? = null,
    sessionCount: Long? = null,
    onSanitizedExport: (() -> Unit)? = null
) {
    StudioBoxTheme(mode = navigationState.themeMode, accentPreset = navigationState.accentPreset) {
        Surface(Modifier.fillMaxSize()) {
            BoxWithConstraints {
                val wide = maxWidth >= 600.dp && maxWidth > maxHeight
                val touch = LocalStudioBoxLayout.current.minimumTouchTarget
                val body: @Composable () -> Unit = {
                    Column(Modifier.fillMaxSize()) {
                        // Bound header height so large fonts and long identifiers cannot hide navigation.
                        Box(Modifier.fillMaxWidth().weight(0.38f).verticalScroll(rememberScrollState())) {
                            SessionAndAuthStatusBar(sessionSnapshot, healthSnapshot,
                                { onNavigationChange(navigationState.selectTab(StudioBoxTab.HEALTH)) },
                                { onNavigationChange(navigationState.toggleLiveConsole()) })
                        }
                        TextButton(onClick = { onNavigationChange(navigationState.toggleLiveConsole()) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = touch)) {
                            Text(if (navigationState.isLiveConsoleExpanded) "Collapse live communication console" else "Expand live communication console")
                        }
                        if (navigationState.isLiveConsoleExpanded) {
                            Column(Modifier.fillMaxWidth().weight(0.30f).verticalScroll(rememberScrollState()).padding(8.dp)) {
                                WorkspaceConsole(navigationState,onNavigationChange,liveConsoleText,liveConsoleHex,liveConsoleAscii,liveConsoleDecoded,onClearConsole)
                            }
                        }
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (navigationState.selectedTab) {
                                StudioBoxTab.HOME -> WorkspaceHome(navigationState,onNavigationChange,sessionSnapshot,healthSnapshot,onDisarmRequested,onDisconnectRequested)
                                StudioBoxTab.DEVICES -> WorkspaceDevices(sessionSnapshot,healthSnapshot)
                                StudioBoxTab.TOOLS -> WorkspaceTools(navigationState,onNavigationChange,onLaunchLegacyWorkspace)
                                StudioBoxTab.ACTIVITY -> {
                                    EngineeringCardPanel("Communication activity") {
                                        WorkspaceConsole(navigationState,onNavigationChange,liveConsoleText,liveConsoleHex,liveConsoleAscii,liveConsoleDecoded,onClearConsole)
                                        Text("TX count: " + (txCount?.toString() ?: "Unavailable"))
                                        Text("RX count: " + (rxCount?.toString() ?: "Unavailable"))
                                        Text("Session count: " + (sessionCount?.toString() ?: "Unavailable"))
                                        Text("Latest session transition: " + sessionSnapshot.lastTransitionReason)
                                        Text("Authorization: " + sessionSnapshot.authorizationState.name)
                                        Text("Authorization history not supplied; current snapshot only.")
                                        TruthfulActionButton("Sanitized export",OperationRiskTier.STATE_MUTATING,onSanitizedExport != null,
                                            "Sanitized export backend not connected to this workspace.") { onSanitizedExport?.invoke() }
                                    }
                                    WorkspaceIncidents(incidentSnapshot)
                                }
                                StudioBoxTab.HEALTH -> WorkspaceHealth(navigationState,onNavigationChange,healthSnapshot,incidentSnapshot,sessionSnapshot,onTriggerSafeRecovery)
                                StudioBoxTab.SETTINGS -> WorkspaceSettings(navigationState,onNavigationChange)
                            }
                        }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        NavigationRail {
                            StudioBoxTab.values().forEach { tab ->
                                NavigationRailItem(selected = navigationState.selectedTab == tab,
                                    onClick = { onNavigationChange(navigationState.selectTab(tab)) },
                                    icon = { Text(tab.title.take(1)) }, label = { Text(tab.title) },
                                    modifier = Modifier.heightIn(min = touch).semantics { contentDescription = tab.contentDescription })
                            }
                        }
                        Box(Modifier.weight(1f)) { body() }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) { body() }
                        NavigationBar {
                            StudioBoxTab.values().forEach { tab ->
                                NavigationBarItem(selected = navigationState.selectedTab == tab,
                                    onClick = { onNavigationChange(navigationState.selectTab(tab)) },
                                    icon = { Text(tab.title.take(1)) }, label = { Text(tab.title, style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.heightIn(min = touch).semantics { contentDescription = tab.contentDescription })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceConsole(n: StudioBoxNavigationState, change: (StudioBoxNavigationState)->Unit,
    text: String, hex: String, ascii: String?, decoded: String?, clear: ()->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ConsoleEncodingMode.values().forEach { mode ->
            FilterChip(selected = n.activeConsoleEncoding == mode, onClick = { change(n.setConsoleEncoding(mode)) },
                label = { Text(mode.name) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    val output = when(n.activeConsoleEncoding) {
        ConsoleEncodingMode.ASCII -> ascii ?: "ASCII stream not supplied; select UTF8 for supplied text."
        ConsoleEncodingMode.UTF8 -> text
        ConsoleEncodingMode.HEX -> hex
        ConsoleEncodingMode.DECODED -> decoded ?: "Verified decoded output unavailable."
    }
    Text(output.ifEmpty { "No console data supplied." }, fontFamily = FontFamily.Monospace)
    OutlinedButton(onClick = clear, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear console view") }
}

@Composable
private fun WorkspaceHome(n: StudioBoxNavigationState, change: (StudioBoxNavigationState)->Unit,
    s: CentralSessionSnapshot,h: SystemHealthSnapshot,disarm: ()->Unit,disconnect: ()->Unit) {
    EngineeringCardPanel("Current session") {
        Text("Connection: " + s.connectionState.workspaceLabel())
        Text("Target identifier: " + (s.targetDeviceId ?: "Not supplied"))
        Text("Authorization: " + s.authorizationState.name)
        TruthfulActionButton("Disarm",OperationRiskTier.STATE_MUTATING,s.authorizationState == CentralAuthorizationState.ARMED,"Session is not armed.",disarm)
        TruthfulActionButton("Disconnect",OperationRiskTier.STATE_MUTATING,
            s.connectionState == CentralConnectionState.CONNECTED && !s.isOperationInFlight,
            "No connected idle session; use guarded recovery for faults.",disconnect)
    }
    EngineeringCardPanel("Health alerts") {
        Text(h.primaryAlertSummary ?: if(h.hasActiveAlert) "Alert details unavailable" else "No active alert reported")
        OutlinedButton(onClick = { change(n.selectTab(StudioBoxTab.HEALTH)) },modifier = Modifier.heightIn(min = 48.dp)) { Text("Open health") }
    }
    EngineeringCardPanel("Favorite tools") {
        val favorites = workspaceTools.filter { it.id in n.favoriteToolIds }
        if(favorites.isEmpty()) Text("No favorites selected.")
        favorites.forEach { tool ->
            OutlinedButton(onClick = { change(n.copy(toolsCategoryFilter = tool.category).selectTab(StudioBoxTab.TOOLS)) },
                modifier = Modifier.heightIn(min = 48.dp)) { Text(tool.title) }
        }
    }
}

@Composable
private fun WorkspaceDevices(s: CentralSessionSnapshot,h: SystemHealthSnapshot) {
    EngineeringCardPanel("Device and transport evidence") {
        Text("Reported transport: " + (s.transportType ?: "None"))
        Text("Reported identifier: " + (s.targetDeviceId ?: "None"))
        Text("A bridge identifier is not proof of a downstream target. USB VID/PID inventory and verified downstream identity are not supplied here.")
    }
    val entries = listOf(
        "USB / OTG" to listOf(MonitoredComponentId.USB_DETECTION,MonitoredComponentId.OTG_STORAGE),
        "BLE" to listOf(MonitoredComponentId.BLE_TRANSPORT),
        "Bluetooth Classic" to emptyList<MonitoredComponentId>(),
        "Serial UART" to listOf(MonitoredComponentId.USB_SERIAL,MonitoredComponentId.UART_TRANSPORT),
        "ADB" to listOf(MonitoredComponentId.ADB_BRIDGE),
        "Fastboot" to listOf(MonitoredComponentId.FASTBOOT_BRIDGE),
        "Ethernet" to listOf(MonitoredComponentId.ETHERNET_BRIDGE))
    entries.forEach { (title,ids) ->
        EngineeringCardPanel(title) {
            if(ids.isEmpty()) Text("No dedicated inventory evidence supplied.")
            ids.forEach { id ->
                val record = h.records[id]
                Text(record?.displayName ?: id.workspaceLabel())
                HealthStatusPill(record?.status ?: EngineHealthState.UNKNOWN)
                Text("Verification: " + (record?.verificationLevel?.name ?: "UNVERIFIED"))
            }
        }
    }
}

@Composable
private fun WorkspaceTools(n: StudioBoxNavigationState,change: (StudioBoxNavigationState)->Unit,legacy: ()->Unit) {
    EngineeringCardPanel("Engineering tools","Existing guarded tools remain accessible through the legacy workspace.") {
        TruthfulActionButton("Open existing workspace",OperationRiskTier.STATE_MUTATING,true,null,legacy)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            (listOf("ALL")+workspaceTools.map { it.category }.distinct()).forEach { category ->
                FilterChip(selected = n.toolsCategoryFilter == category,onClick = { change(n.copy(toolsCategoryFilter = category)) },
                    label = { Text(category) },modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
    workspaceTools.filter { n.toolsCategoryFilter == "ALL" || it.category == n.toolsCategoryFilter }.forEach { tool ->
        EngineeringCardPanel(tool.title,tool.category) {
            OutlinedButton(onClick = { change(n.toggleFavoriteTool(tool.id)) },modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if(tool.id in n.favoriteToolIds) "Remove favorite" else "Add favorite")
            }
            TruthfulActionButton(tool.title,tool.risk,false,"Direct guarded tool callback not supplied; use existing workspace.") {}
        }
    }
}

@Composable
private fun WorkspaceIncidents(snapshot: IncidentSnapshot) {
    EngineeringCardPanel("Incident timeline","Open: ${snapshot.openCount} · Critical: ${snapshot.criticalCount}") {
        if(snapshot.incidents.isEmpty()) Text("No incidents in supplied snapshot.")
        snapshot.incidents.sortedByDescending { it.lastSeenEpochMs }.forEach { incident ->
            key(incident.incidentId) {
                var expanded by remember { mutableStateOf(false) }
                OutlinedButton(onClick = { expanded = !expanded },modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(incident.category.workspaceLabel() + " · " + incident.severity.name + " · " + incident.resolutionState.name)
                }
                if(expanded) {
                    Text("Last observed epoch ms: ${incident.lastSeenEpochMs}")
                    Text("Occurrences: ${incident.occurrenceCount}")
                    Text(incident.evidenceSummary)
                    Text("Known reason: " + (incident.knownReason ?: "Unknown"))
                    Text("Possible causes (unconfirmed): " + incident.possibleCauses.joinToString())
                    Text("Recovery: " + incident.recoveryStatus)
                    Text(incident.recommendedNextAction)
                }
            }
        }
    }
}

@Composable
private fun WorkspaceHealth(n: StudioBoxNavigationState,change: (StudioBoxNavigationState)->Unit,h: SystemHealthSnapshot,
    incidents: IncidentSnapshot,s: CentralSessionSnapshot,recover: ()->Unit) {
    EngineeringCardPanel("System health","${h.records.size} / ${MonitoredComponentId.values().size} component records supplied") {
        OutlinedTextField(value = n.healthSearchQuery,onValueChange = { change(n.updateHealthFilter(n.healthFilterState,it)) },
            label = { Text("Search components") },modifier = Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            (listOf<EngineHealthState?>(null)+EngineHealthState.values().toList()).forEach { state ->
                FilterChip(selected = n.healthFilterState == state,onClick = { change(n.updateHealthFilter(state,n.healthSearchQuery)) },
                    label = { Text(state?.workspaceLabel() ?: "ALL") },modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        val records = h.records.values.filter { (n.healthFilterState == null || it.status == n.healthFilterState) &&
            (it.displayName.contains(n.healthSearchQuery,true) || it.componentId.name.contains(n.healthSearchQuery,true)) }.sortedBy { it.displayName }
        if(records.isEmpty()) Text("No matching component records.")
        records.forEach { record ->
            Text(record.displayName,style = MaterialTheme.typography.titleMedium)
            HealthStatusPill(record.status)
            Text("Verification: " + record.verificationLevel.name)
            if(record.isEvidenceStale(h.generatedEpochMs)) Text("Evidence stale")
            record.failureReason?.let { Text(it) }
            Text(record.recommendedNextAction)
            HorizontalDivider()
        }
        TruthfulActionButton("Request non-destructive recovery",OperationRiskTier.STATE_MUTATING,
            incidents.openCount > 0 && !s.isOperationInFlight && s.uncertainInFlightOperationId == null &&
                s.authorizationState != CentralAuthorizationState.ARMED,
            "Requires open incident, disarmed idle session and no uncertain write.",recover)
    }
    WorkspaceIncidents(incidents)
}

@Composable
private fun WorkspaceSettings(n: StudioBoxNavigationState,change: (StudioBoxNavigationState)->Unit) {
    EngineeringCardPanel("Appearance") {
        StudioBoxThemeMode.values().forEach { mode ->
            FilterChip(selected = n.themeMode == mode,onClick = { change(n.copy(themeMode = mode)) },
                label = { Text(mode.workspaceLabel()) },modifier = Modifier.heightIn(min = 48.dp))
        }
        StudioBoxAccentPreset.values().forEach { preset ->
            FilterChip(selected = n.accentPreset == preset,onClick = { change(n.copy(accentPreset = preset)) },
                label = { Text(preset.workspaceLabel()) },modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    EngineeringCardPanel("Experience mode","Guided and Expert use identical backend security enforcement.") {
        WorkspaceExperienceMode.values().forEach { mode ->
            FilterChip(selected = n.experienceMode == mode,onClick = { change(n.setExperienceMode(mode)) },
                label = { Text(mode.name) },modifier = Modifier.heightIn(min = 48.dp))
        }
    }
    EngineeringCardPanel("StudioBox 3.0 — Professional Edition") {
        Text("Development workspace · Stage 09")
        Text("Exact runtime build metadata not supplied.")
    }
}
