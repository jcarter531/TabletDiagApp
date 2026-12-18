package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Explicit routing for the mounted shell. Legacy workspaces remain reachable inside the
 * same host; choosing a destination does not create, arm, close or reconnect a transport.
 */
fun professionalPageForDestination(destination: ProfessionalDestination): String = when (destination) {
    ProfessionalDestination.DASHBOARD -> "Dashboard"
    ProfessionalDestination.DEVICES -> "Devices"
    ProfessionalDestination.TOOLS -> "Professional Tools"
    ProfessionalDestination.WORKSPACE -> "Workspace"
    ProfessionalDestination.ACTIVITY -> "Activity"
    ProfessionalDestination.HEALTH -> "Health Center"
    ProfessionalDestination.REPORTS -> "Reports"
    ProfessionalDestination.SETTINGS -> "Settings"
}

fun professionalDestinationForPage(page: String): ProfessionalDestination? =
    ProfessionalDestination.values().firstOrNull { professionalPageForDestination(it) == page }
        ?: when (page) {
            "USB", "BLE" -> ProfessionalDestination.DEVICES
            "Tools", "Root", "USB Control" -> ProfessionalDestination.TOOLS
            "Intelligence", "Files", "Discovery", "Command Center", "W960T", "Memory Explorer" ->
                ProfessionalDestination.WORKSPACE
            "Session History" -> ProfessionalDestination.ACTIVITY
            "Export" -> ProfessionalDestination.REPORTS
            else -> null
        }

fun professionalToolPage(route: ProfessionalToolRoute): String? = when (route) {
    ProfessionalToolRoute.SCANNER -> "Devices"
    ProfessionalToolRoute.RECOVERY -> "Health Center" // Review evidence, not a hardware repair.
    else -> route.existingPage
}

fun professionalHostToolBindings(navigate: (String) -> Unit, scanUsb: () -> Unit): ProfessionalToolBindings {
    val routes = mutableMapOf<ProfessionalToolRoute, () -> Unit>()
    for (route in ProfessionalToolRoute.values()) {
        val page = professionalToolPage(route) ?: continue
        if (professionalDestinationForPage(page) == null) continue
        routes[route] = {
            if (route == ProfessionalToolRoute.SCANNER) scanUsb()
            navigate(page)
        }
    }
    return ProfessionalToolBindings(routes)
}

/** Compact navigation preserves vertical workspace space on narrow windows. */
fun professionalUsesCompactNavigation(widthDp: Float): Boolean = widthDp < 760f

/** Host owns all backend state and guarded callbacks. This shell never grants authorization. */
@Composable
fun StudioBoxProfessionalShell(
    selected: ProfessionalDestination,
    onSelect: (ProfessionalDestination) -> Unit,
    snapshot: CentralSessionSnapshot,
    gateArmed: Boolean,
    systemStatus: String,
    bluetoothStatus: String,
    onBluetoothAction: (() -> Unit)?,
    onDisarm: () -> Unit,
    profileLabel: String? = null,
    buildLabel: String? = null,
    content: @Composable (ProfessionalDestination) -> Unit
) {
    var query by remember { mutableStateOf("") }
    StudioBoxProfessionalTheme {
        val t = StudioBoxProfessionalTokens
        BoxWithConstraints(Modifier.fillMaxSize().background(t.Background)) {
            val wide = !professionalUsesCompactNavigation(maxWidth.value)
            val sidebarWidth = (maxWidth * t.SidebarFraction).coerceIn(t.SidebarMinimum, t.SidebarMaximum)
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (wide) ProfessionalSidebar(selected, onSelect, systemStatus,
                        Modifier.width(sidebarWidth).fillMaxHeight())
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (wide) {
                            ProfessionalTopBar(query, { query = it }, bluetoothStatus, onBluetoothAction,
                                { onSelect(ProfessionalDestination.ACTIVITY) })
                            if (query.isNotBlank()) {
                                val destinations = professionalMatchingDestinations(query)
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (destinations.isEmpty()) Text("No matching destinations", color = t.TextSecondary)
                                    destinations.forEach { destination ->
                                        FilterChip(selected = selected == destination,
                                            onClick = { onSelect(destination); query = "" },
                                            label = { Text(destination.label) },
                                            modifier = Modifier.heightIn(min = t.MinimumTouchTarget))
                                    }
                                }
                            }
                        } else {
                            ProfessionalCompactNavigationBar(selected, onSelect, query, { query = it },
                                bluetoothStatus, onBluetoothAction)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth().padding(t.PanelPadding)) { content(selected) }
                    }
                }
                ProfessionalSessionBar(snapshot, gateArmed, profileLabel, buildLabel, onDisarm)
            }
        }
    }
}
