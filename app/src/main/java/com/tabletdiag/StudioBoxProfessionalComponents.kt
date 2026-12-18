package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
fun ProfessionalPanel(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val t = StudioBoxProfessionalTokens
    val shape = RoundedCornerShape(t.PanelRadius)
    Column(modifier.background(t.Panel, shape).border(t.BorderWidth, t.Border, shape).padding(t.PanelPadding),
        verticalArrangement = Arrangement.spacedBy(t.PanelGap)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = t.TextPrimary)
        CompositionLocalProvider(LocalContentColor provides t.TextPrimary) { content() }
    }
}

enum class ProfessionalStatus { OPERATIONAL, WARNING, FAULT, UNAVAILABLE }

fun professionalStatusColor(status: ProfessionalStatus): Color = with(StudioBoxProfessionalTokens) {
    when (status) {
        ProfessionalStatus.OPERATIONAL -> Operational
        ProfessionalStatus.WARNING -> Warning
        ProfessionalStatus.FAULT -> Fault
        ProfessionalStatus.UNAVAILABLE -> Unavailable
    }
}

@Composable
fun ProfessionalStatusLabel(label: String, status: ProfessionalStatus) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(8.dp).background(professionalStatusColor(status), RoundedCornerShape(50)))
        Text(label, color = StudioBoxProfessionalTokens.TextPrimary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun ProfessionalAction(label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = StudioBoxProfessionalTokens.MinimumTouchTarget),
        shape = RoundedCornerShape(StudioBoxProfessionalTokens.PanelRadius)) {
        Text(label)
    }
}

@Composable
fun ProfessionalMetric(label: String, measuredValue: String?, modifier: Modifier = Modifier) {
    ProfessionalPanel(label, modifier) {
        Text(measuredValue ?: "Unavailable",
            style = if (measuredValue == null) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.headlineMedium,
            color = if (measuredValue == null) StudioBoxProfessionalTokens.Unavailable else StudioBoxProfessionalTokens.TextPrimary)
    }
}

/** Plan balanced rows without forcing a narrow metric card at large font scales. */
fun professionalMetricRowSizes(metricCount: Int, contentWidthDp: Float, fontScale: Float): List<Int> {
    require(metricCount >= 0)
    if (metricCount == 0) return emptyList()
    val readableWidth = contentWidthDp / fontScale.coerceAtLeast(1f)
    val capacity = (readableWidth / 160f).toInt().coerceIn(1, metricCount)
    val rows = (metricCount - 1) / capacity + 1
    return List(rows) { index ->
        metricCount / rows + if (index < metricCount % rows) 1 else 0
    }
}

/** Full-width, balanced metric grid. Values stay nullable until actually measured. */
@Composable
fun ProfessionalMetricGrid(metrics: List<Pair<String, String?>>, modifier: Modifier = Modifier) {
    if (metrics.isEmpty()) return
    val gap = StudioBoxProfessionalTokens.PanelGap
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val sizes = professionalMetricRowSizes(metrics.size, maxWidth.value, fontScale)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            var offset = 0
            sizes.forEach { count ->
                val group = metrics.subList(offset, offset + count)
                offset += count
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    group.forEach { (label, value) ->
                        ProfessionalMetric(label, value, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

/** Display only: never infer a connection or change an authorization state. */
fun professionalCapabilityLabel(state: String): String = when (state) {
    "OFFLINE_ONLY" -> "Offline only"
    "USB_PERMISSION_MISSING" -> "USB permission required"
    "USB_CONNECTED_UNVERIFIED" -> "USB attached · unverified"
    "USB_SERIAL_READY" -> "USB serial ready"
    "BLE_CONNECTING" -> "Bluetooth connecting"
    "BLE_READY" -> "Bluetooth ready"
    "BLE_PERMISSION_MISSING" -> "Bluetooth permission required"
    else -> state
}

fun professionalConnectionLabel(state: CentralConnectionState): String = when (state) {
    CentralConnectionState.DISCONNECTED -> "Disconnected"
    CentralConnectionState.ATTACHING -> "Attaching"
    CentralConnectionState.CONNECTED -> "Connected"
    CentralConnectionState.DISCONNECTING -> "Disconnecting"
    CentralConnectionState.FAULTED -> "Fault detected"
}

fun professionalAuthorizationLabel(state: CentralAuthorizationState): String = when (state) {
    CentralAuthorizationState.DISARMED -> "Disarmed"
    CentralAuthorizationState.ARMED -> "Armed"
    CentralAuthorizationState.REVOKED -> "Revoked"
}
