package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Dashboard")
        Text("Hardware and session overview")
        Text("Inventory includes attached USB devices and the most recent BLE scan; detection is not verification.")
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfessionalMetric("Observed inventory", totalDevices?.toString(), Modifier.width(152.dp))
            ProfessionalMetric("Online", onlineDevices?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Warnings", warningDevices?.toString(), Modifier.width(136.dp))
            ProfessionalMetric("Offline", offlineDevices?.toString(), Modifier.width(136.dp))
        }
        ProfessionalPanel("Connected devices") {
            Text(snapshot.targetDeviceId ?: "No active target")
            Text(snapshot.transportType ?: "Transport unavailable")
            Text(snapshot.connectionState.name)
        }
        ProfessionalPanel("System health") {
            Text("Session: " + snapshot.connectionState.name)
            Text("Authorization: " + snapshot.authorizationState.name)
            if (snapshot.uncertainInFlightOperationId != null) {
                Text("Uncertain operation requires review")
            }
        }
        ProfessionalPanel("Quick tools") {
            ProfessionalAction("Scan hardware", onScan != null, { onScan?.invoke() })
            ProfessionalAction("More tools", onTools != null, { onTools?.invoke() })
        }
        ProfessionalPanel("Recent activity") {
            Text(snapshot.lastTransitionReason)
        }
    }
}
