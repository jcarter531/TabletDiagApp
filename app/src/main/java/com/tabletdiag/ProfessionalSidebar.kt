package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

enum class ProfessionalDestination(val label: String, val symbol: String) {
    DASHBOARD("Dashboard", "▦"), DEVICES("Devices", "▣"), TOOLS("Tools", "◇"),
    WORKSPACE("Workspace", "▤"), ACTIVITY("Activity", "≋"), HEALTH("Health Center", "♡"),
    REPORTS("Reports", "▧"), SETTINGS("Settings", "⚙")
}

@Composable
fun ProfessionalSidebar(selected: ProfessionalDestination, onSelect: (ProfessionalDestination) -> Unit,
    systemStatus: String, modifier: Modifier = Modifier) {
    val t = StudioBoxProfessionalTokens
    Column(modifier.background(t.Sidebar).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StudioBoxProfessionalLogo()
            Column {
                Text("StudioBox 3.0", color = t.TextPrimary, style = MaterialTheme.typography.titleMedium)
                Text("Professional Engineering Edition", color = t.TextSecondary, style = MaterialTheme.typography.labelSmall)
            }
        }
        Spacer(Modifier.height(24.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ProfessionalDestination.values().forEach { destination ->
                val active = selected == destination
                Row(Modifier.fillMaxWidth().heightIn(min = t.MinimumTouchTarget)
                    .background(if (active) t.Selected else t.Sidebar, RoundedCornerShape(8.dp))
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(destination) })
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(destination.symbol, color = if (active) t.Accent else t.TextSecondary)
                    Text(destination.label, color = if (active) t.TextPrimary else t.TextSecondary)
                }
            }
        }
        ProfessionalPanel("System status") { Text(systemStatus, color = t.TextSecondary) }
    }
}
