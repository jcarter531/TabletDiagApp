package com.tabletdiag

import androidx.compose.foundation.layout.*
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
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfessionalMetric("Total devices", totalDevices?.toString(), Modifier.weight(1f))
            ProfessionalMetric("Online", onlineDevices?.toString(), Modifier.weight(1f))
            ProfessionalMetric("Warnings", warningDevices?.toString(), Modifier.weight(1f))
            ProfessionalMetric("Offline", offlineDevices?.toString(), Modifier.weight(1f))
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
