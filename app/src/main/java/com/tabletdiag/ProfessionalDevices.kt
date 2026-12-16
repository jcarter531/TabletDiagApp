package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class ProfessionalDeviceRow(
    val id: String,
    val name: String,
    val type: String,
    val connection: String,
    val status: String,
    val signalOrHealth: String? = null
)

fun professionalDeviceMatches(device: ProfessionalDeviceRow, filter: String): Boolean = when (filter) {
    "All devices" -> true
    "Serial" -> device.type.contains("serial", ignoreCase = true) || device.connection.equals("Serial", true)
    "ADB/Fastboot" -> device.type.contains("ADB", ignoreCase = true) || device.type.contains("Fastboot", ignoreCase = true)
    else -> device.connection.equals(filter, ignoreCase = true)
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
        Text("Devices")
        Text("Discover and inspect connected hardware")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfessionalAction("Refresh USB inventory", onScan != null, { onScan?.invoke() })
            ProfessionalAction("Open BLE scan", onBluetoothScan != null, { onBluetoothScan?.invoke() })
        }
        ProfessionalMetric("Observed inventory", devices?.size?.toString())
        Text("A BLE scan result is an advertisement, not a connected or verified target.")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            filters.forEach { option ->
                ProfessionalAction(option, option != filter, { filter = option })
            }
        }
        ProfessionalPanel("Device inventory", Modifier.fillMaxWidth()) {
            if (visible == null) Text("Inventory unavailable")
            else if (visible.isEmpty()) Text("No matching devices")
            else BoxWithConstraints(Modifier.fillMaxWidth()) {
                val table = maxWidth >= 720.dp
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
                            Text(device.signalOrHealth ?: "Unavailable", Modifier.weight(1f))
                            ProfessionalAction("Inspect", onInspect != null, { onInspect?.invoke(device.id) }, Modifier.weight(1f))
                        } else {
                            Text(device.name)
                            Text("${device.type} · ${device.connection} · ${device.status}")
                            Text("Signal / health: " + (device.signalOrHealth ?: "Unavailable"))
                            ProfessionalAction("Inspect", onInspect != null, { onInspect?.invoke(device.id) })
                        }
                    }
                }
            }
        }
    }
}
