package com.tabletdiag

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ProfessionalTopBar(query: String, onQueryChange: (String) -> Unit,
    bluetoothStatus: String, onBluetoothAction: (() -> Unit)?, onActivity: () -> Unit) {
    val t = StudioBoxProfessionalTokens
    Row(Modifier.fillMaxWidth().background(t.Sidebar).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, onQueryChange, modifier = Modifier.weight(1f),
            singleLine = true, placeholder = { Text("Find a workspace") }, label = { Text("Navigation search") })
        Column(Modifier.widthIn(max = 140.dp), horizontalAlignment = Alignment.End) {
            TextButton(onClick = onActivity, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text("Activity") }
            if (onBluetoothAction != null) {
                TextButton(onClick = onBluetoothAction, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text(bluetoothStatus) }
            } else Text(bluetoothStatus, color = t.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun ProfessionalSessionBar(snapshot: CentralSessionSnapshot, gateArmed: Boolean,
    profileLabel: String?, buildLabel: String?, onDisarm: () -> Unit) {
    val t = StudioBoxProfessionalTokens
    Row(Modifier.fillMaxWidth().background(t.Sidebar)
        .heightIn(min = t.MinimumTouchTarget).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val armed = gateArmed || snapshot.authorizationState == CentralAuthorizationState.ARMED
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ProfessionalStatusLabel(
                if (armed) "Write mode: authorization reported" else "Write mode: LOCKED",
                if (armed) ProfessionalStatus.WARNING else ProfessionalStatus.OPERATIONAL)
            if (snapshot.uncertainInFlightOperationId != null) Text("Uncertain write — do not retry", color = t.Fault)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Central session: " + snapshot.connectionState.name, color = t.TextSecondary)
                Text("Profile: " + (profileLabel ?: "Unavailable"), color = t.TextSecondary)
                Text(buildLabel ?: "StudioBox 3.0 · Build unavailable", color = t.TextSecondary)
            }
        }
        TextButton(onClick = onDisarm, enabled = armed, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text("Disarm") }
    }
}
