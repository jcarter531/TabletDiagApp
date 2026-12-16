package com.tabletdiag

import androidx.compose.foundation.layout.*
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

@Composable
fun ProfessionalDevices(
    devices: List<ProfessionalDeviceRow>?,
    onScan: (() -> Unit)?,
    onInspect: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    var filter by remember { mutableStateOf("All devices") }
    val filters = listOf("All devices", "USB", "Bluetooth", "Ethernet", "Serial", "ADB/Fastboot")
    val visible = devices?.filter {
        filter == "All devices" || it.connection.equals(filter, ignoreCase = true)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Devices")
        Text("Discover and inspect connected hardware")
        ProfessionalAction("Scan hardware", onScan != null, { onScan?.invoke() })
        ProfessionalMetric("Discovered devices", devices?.size?.toString())
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            filters.forEach { option ->
                ProfessionalAction(option, option != filter, { filter = option }, Modifier.weight(1f))
            }
        }
        ProfessionalPanel("Device inventory") {
            Row {
                listOf("Device name", "Type", "Connection", "Status", "Signal / health", "Actions").forEach {
                    Text(it, Modifier.weight(1f))
                }
            }
            if (visible == null) Text("Inventory unavailable")
            else if (visible.isEmpty()) Text("No matching devices")
            else visible.forEach { device ->
                Row {
                    Text(device.name, Modifier.weight(1f))
                    Text(device.type, Modifier.weight(1f))
                    Text(device.connection, Modifier.weight(1f))
                    Text(device.status, Modifier.weight(1f))
                    Text(device.signalOrHealth ?: "Unavailable", Modifier.weight(1f))
                    ProfessionalAction("Inspect", onInspect != null, { onInspect?.invoke(device.id) }, Modifier.weight(1f))
                }
            }
        }
    }
}
