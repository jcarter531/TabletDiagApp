package com.tabletdiag

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
                    ProfessionalDestinationIcon(destination, if (active) t.Accent else t.TextSecondary)
                    Text(destination.label, color = if (active) t.TextPrimary else t.TextSecondary)
                }
            }
        }
        ProfessionalPanel("System status", Modifier.fillMaxWidth()) {
            Text(professionalCapabilityLabel(systemStatus), color = t.TextSecondary)
        }
    }
}

/** Navigation icons are drawn from the destination, independent of font glyph support. */
@Composable
private fun ProfessionalDestinationIcon(destination: ProfessionalDestination, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val unit = size.minDimension / 24f
        val lineWidth = 1.8f * unit
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, point(x1, y1), point(x2, y2), lineWidth, StrokeCap.Round)
        fun rect(x: Float, y: Float, w: Float, h: Float) =
            drawRoundRect(color, point(x, y), Size(w * unit, h * unit),
                CornerRadius(2f * unit), style = Stroke(lineWidth))
        when (destination) {
            ProfessionalDestination.DASHBOARD -> {
                rect(3f, 3f, 7f, 7f); rect(14f, 3f, 7f, 7f)
                rect(3f, 14f, 7f, 7f); rect(14f, 14f, 7f, 7f)
            }
            ProfessionalDestination.DEVICES -> {
                rect(3f, 4f, 18f, 12f); line(12f, 16f, 12f, 21f); line(7f, 21f, 17f, 21f)
            }
            ProfessionalDestination.TOOLS -> {
                line(4f, 20f, 15f, 9f); line(14f, 3f, 10f, 7f); line(10f, 7f, 14f, 11f)
                line(14f, 11f, 19f, 10f); line(19f, 10f, 21f, 6f); line(21f, 6f, 17f, 7f)
                line(17f, 7f, 14f, 3f)
            }
            ProfessionalDestination.WORKSPACE -> {
                rect(3f, 7f, 18f, 14f); line(4f, 7f, 4f, 3f)
                line(4f, 3f, 10f, 3f); line(10f, 3f, 13f, 7f)
            }
            ProfessionalDestination.ACTIVITY -> {
                line(3f, 13f, 7f, 13f); line(7f, 13f, 10f, 5f)
                line(10f, 5f, 14f, 19f); line(14f, 19f, 17f, 11f); line(17f, 11f, 21f, 11f)
            }
            ProfessionalDestination.HEALTH -> {
                rect(3f, 3f, 18f, 18f); line(12f, 7f, 12f, 17f); line(7f, 12f, 17f, 12f)
            }
            ProfessionalDestination.REPORTS -> {
                rect(5f, 3f, 14f, 18f); line(8f, 8f, 16f, 8f)
                line(8f, 12f, 16f, 12f); line(8f, 16f, 13f, 16f)
            }
            ProfessionalDestination.SETTINGS -> {
                listOf(6f, 12f, 18f).forEachIndexed { i, y ->
                    line(3f, y, 21f, y)
                    val x = if (i == 1) 16f else 8f
                    drawCircle(StudioBoxProfessionalTokens.Sidebar, 2.8f * unit, point(x, y))
                    drawCircle(color, 2.8f * unit, point(x, y), style = Stroke(lineWidth))
                }
            }
        }
    }
}
