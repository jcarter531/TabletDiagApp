package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
            val wide = maxWidth >= 760.dp
            val sidebarWidth = (maxWidth * t.SidebarFraction).coerceIn(t.SidebarMinimum, t.SidebarMaximum)
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (wide) ProfessionalSidebar(selected, onSelect, systemStatus,
                        Modifier.width(sidebarWidth).fillMaxHeight())
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        ProfessionalTopBar(query, { query = it }, bluetoothStatus, onBluetoothAction,
                            { onSelect(ProfessionalDestination.ACTIVITY) })
                        if (!wide || query.isNotBlank()) {
                            val destinations = ProfessionalDestination.values().filter { it.label.contains(query.trim(), true) }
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
                        Box(Modifier.weight(1f).fillMaxWidth().padding(t.PanelPadding)) { content(selected) }
                    }
                }
                ProfessionalSessionBar(snapshot, gateArmed, profileLabel, buildLabel, onDisarm)
            }
        }
    }
}
