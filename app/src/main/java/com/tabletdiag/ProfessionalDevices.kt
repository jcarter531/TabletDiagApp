package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

data class ProfessionalDeviceRow(
    val id: String,
    val name: String,
    val type: String,
    val connection: String,
    val status: String,
    val signalOrHealth: String? = null,
    val advertisementRssiDbm: Int? = null
)

/** Latest observed advertisement strength, not a GATT connection or distance measurement. */
internal fun professionalBleSignalBars(rssi: Int?): Int? = when {
    rssi == null || rssi !in -127..126 -> null
    rssi >= -55 -> 4
    rssi >= -70 -> 3
    rssi >= -85 -> 2
    else -> 1
}

internal fun professionalBleConnectAddress(address: String, observed: List<String>, manualEnabled: Boolean): String? {
    val candidate = address.trim().uppercase(java.util.Locale.ROOT)
    if (!candidate.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}"))) return null
    return candidate.takeIf { manualEnabled || observed.any { it.equals(candidate, ignoreCase = true) } }
}

@Composable
internal fun ProfessionalBleSignal(rssi: Int?, modifier: Modifier = Modifier) {
    val bars = professionalBleSignalBars(rssi)
    if (bars == null) {
        Text("Scan RSSI unavailable", modifier)
        return
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            (1..4).forEach { index ->
                Box(Modifier.width(5.dp).height((4 + index * 4).dp).background(
                    if (index <= bars) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
            }
        }
        Text("$rssi dBm · " + when (bars) { 4 -> "Strong"; 3 -> "Good"; 2 -> "Fair"; else -> "Weak" },
            style = MaterialTheme.typography.bodySmall)
    }
}

fun professionalDeviceMatches(device: ProfessionalDeviceRow, filter: String): Boolean = when (filter) {
    "All devices" -> true
    "Serial" -> device.type.contains("serial", ignoreCase = true) || device.connection.equals("Serial", true)
    "ADB/Fastboot" -> device.type.contains("ADB", ignoreCase = true) || device.type.contains("Fastboot", ignoreCase = true)
    else -> device.connection.equals(filter, ignoreCase = true)
}

/** Three slots fit ordinary compact landscape; two keep actions alongside each other. */
fun professionalDeviceSummaryColumns(contentWidthDp: Float, fontScale: Float): Int {
    val width = contentWidthDp / fontScale.coerceAtLeast(1f)
    return if (width >= 540f) 3 else if (width >= 340f) 2 else 1
}

@Composable
fun ProfessionalDevices(
    devices: List<ProfessionalDeviceRow>?,
    onScan: (() -> Unit)?,
    onInspect: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    onBluetoothScan: (() -> Unit)? = null
) {
    var filter by remember { mutableStateOf("All devices") }
    val filters = listOf("All devices", "USB", "Bluetooth", "Ethernet", "Serial", "ADB/Fastboot")
    val visible = devices?.filter { professionalDeviceMatches(it, filter) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val t = StudioBoxProfessionalTokens
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        Text("Devices", style = MaterialTheme.typography.headlineMedium, color = t.TextPrimary)
        Text("Discover and inspect connected hardware", style = MaterialTheme.typography.bodyMedium,
            color = t.TextSecondary)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val summaryColumns = professionalDeviceSummaryColumns(maxWidth.value, fontScale)
            val actions: @Composable (Modifier) -> Unit = { actionModifier ->
                Row(actionModifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfessionalAction("Refresh USB inventory", onScan != null, { onScan?.invoke() }, Modifier.weight(1f))
                    ProfessionalAction("Open BLE scan", onBluetoothScan != null, { onBluetoothScan?.invoke() }, Modifier.weight(1f))
                }
            }
            if (summaryColumns == 3) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    actions(Modifier.weight(2f))
                    ProfessionalMetric("Observed inventory", devices?.size?.toString(), Modifier.weight(1f))
                }
            } else if (summaryColumns == 2) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    actions(Modifier.fillMaxWidth())
                    ProfessionalMetric("Observed inventory", devices?.size?.toString(), Modifier.fillMaxWidth())
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfessionalAction("Refresh USB inventory", onScan != null, { onScan?.invoke() }, Modifier.fillMaxWidth())
                    ProfessionalAction("Open BLE scan", onBluetoothScan != null, { onBluetoothScan?.invoke() }, Modifier.fillMaxWidth())
                    ProfessionalMetric("Observed inventory", devices?.size?.toString(), Modifier.fillMaxWidth())
                }
            }
        }
        Text("BLE signal bars show the latest scan RSSI, not connection quality or verified target identity.")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            filters.forEach { option ->
                FilterChip(selected = option == filter, onClick = { filter = option },
                    label = { Text(option) }, modifier = Modifier.heightIn(min = t.MinimumTouchTarget))
            }
        }
        ProfessionalPanel("Device inventory", Modifier.fillMaxWidth()) {
            if (visible == null) Text("Inventory unavailable")
            else if (visible.isEmpty()) Text("No matching devices")
            else BoxWithConstraints(Modifier.fillMaxWidth()) {
                val table = maxWidth.value / fontScale >= 720f
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (table) Row {
                        listOf("Device name", "Type", "Connection", "Status", "Signal / health", "Actions").forEach {
                            Text(it, Modifier.weight(1f))
                        }
                    }
                    visible.forEach { device ->
                        if (table) Row {
                            Text(device.name, Modifier.weight(1f))
                            Text(device.type, Modifier.weight(1f))
                            Text(device.connection, Modifier.weight(1f))
                            Text(device.status, Modifier.weight(1f))
                            if (device.advertisementRssiDbm != null)
                                ProfessionalBleSignal(device.advertisementRssiDbm, Modifier.weight(1f))
                            else Text(device.signalOrHealth ?: "Unavailable", Modifier.weight(1f))
                            ProfessionalAction("Inspect", onInspect != null, { onInspect?.invoke(device.id) }, Modifier.weight(1f))
                        } else {
                            Text(device.name)
                            Text("${device.type} · ${device.connection} · ${device.status}")
                            if (device.advertisementRssiDbm != null)
                                ProfessionalBleSignal(device.advertisementRssiDbm)
                            else Text("Signal / health: " + (device.signalOrHealth ?: "Unavailable"))
                            ProfessionalAction("Inspect", onInspect != null, { onInspect?.invoke(device.id) })
                        }
                    }
                }
            }
        }
    }
}
