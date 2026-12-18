package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Keep readable card widths as the viewport or Android font scale changes. */
fun professionalDashboardColumns(contentWidthDp: Float, fontScale: Float): Int {
    val readableWidth = contentWidthDp / fontScale.coerceAtLeast(1f)
    return when {
        readableWidth >= 640f -> 4
        readableWidth >= 320f -> 2
        else -> 1
    }
}

/** Null inventory metrics indicate unavailable measurements, not zero devices. */
@Composable
fun ProfessionalDashboard(
    snapshot: CentralSessionSnapshot,
    totalDevices: Int?,
    onlineDevices: Int?,
    warningDevices: Int?,
    offlineDevices: Int?,
    onScan: (() -> Unit)?,
    onTools: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val t = StudioBoxProfessionalTokens
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = professionalDashboardColumns(maxWidth.value, fontScale)
        val metrics = listOf(
            "Observed inventory" to totalDevices,
            "Online" to onlineDevices,
            "Warnings" to warningDevices,
            "Offline" to offlineDevices
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(t.PanelGap)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Dashboard", style = MaterialTheme.typography.headlineLarge, color = t.TextPrimary)
                Text("Hardware and session overview", style = MaterialTheme.typography.bodyMedium, color = t.TextSecondary)
                Text("Inventory includes attached USB devices and the most recent BLE scan; detection is not verification.",
                    style = MaterialTheme.typography.bodySmall, color = t.TextSecondary)
            }
            metrics.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(t.PanelGap)) {
                    group.forEach { (label, count) ->
                        ProfessionalMetric(label, count?.toString(), Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            val connected: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Connected devices", m) {
                    Text(snapshot.targetDeviceId ?: "No active target")
                    Text(snapshot.transportType ?: "Transport unavailable", color = t.TextSecondary)
                    Text(professionalConnectionLabel(snapshot.connectionState), color = t.TextSecondary)
                }
            }
            val health: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("System health", m) {
                    Text("Session: " + professionalConnectionLabel(snapshot.connectionState))
                    Text("Authorization: " + professionalAuthorizationLabel(snapshot.authorizationState))
                    if (snapshot.uncertainInFlightOperationId != null) {
                        Text("Uncertain operation requires review", color = t.Fault)
                    }
                }
            }
            val tools: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Quick tools", m) {
                    ProfessionalAction("Scan hardware", onScan != null, { onScan?.invoke() }, Modifier.fillMaxWidth())
                    ProfessionalAction("More tools", onTools != null, { onTools?.invoke() }, Modifier.fillMaxWidth())
                }
            }
            val activity: @Composable (Modifier) -> Unit = { m ->
                ProfessionalPanel("Recent activity", m) {
                    Text(snapshot.lastTransitionReason)
                }
            }
            if (columns == 4) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(t.PanelGap)) {
                    connected(Modifier.weight(1f).fillMaxHeight())
                    health(Modifier.weight(1f).fillMaxHeight())
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(t.PanelGap)) {
                    tools(Modifier.weight(1f).fillMaxHeight())
                    activity(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                connected(Modifier.fillMaxWidth())
                health(Modifier.fillMaxWidth())
                tools(Modifier.fillMaxWidth())
                activity(Modifier.fillMaxWidth())
            }
        }
    }
}
