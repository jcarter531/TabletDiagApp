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
    Row(Modifier.fillMaxWidth().background(t.Sidebar).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, onQueryChange, modifier = Modifier.weight(1f),
            singleLine = true, placeholder = { Text("Find a workspace") }, label = { Text("Navigation search") })
        TextButton(onClick = onActivity, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text("Activity") }
        if (onBluetoothAction != null) {
            TextButton(onClick = onBluetoothAction, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text(bluetoothStatus) }
        } else Text(bluetoothStatus, color = t.TextSecondary, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun ProfessionalSessionBar(snapshot: CentralSessionSnapshot, gateArmed: Boolean,
    profileLabel: String?, buildLabel: String?, onDisarm: () -> Unit) {
    val t = StudioBoxProfessionalTokens
    Row(Modifier.fillMaxWidth().background(t.Sidebar).horizontalScroll(rememberScrollState())
        .heightIn(min = t.MinimumTouchTarget).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val armed = gateArmed || snapshot.authorizationState == CentralAuthorizationState.ARMED
        ProfessionalStatusLabel(
            if (armed) "Write mode: authorization reported" else "Write mode: LOCKED",
            if (armed) ProfessionalStatus.WARNING else ProfessionalStatus.OPERATIONAL)
        Text("Session: " + snapshot.connectionState.name, color = t.TextSecondary)
        Text("Profile: " + (profileLabel ?: "Unavailable"), color = t.TextSecondary)
        Text(buildLabel ?: "StudioBox 3.0 · Build unavailable", color = t.TextSecondary)
        if (snapshot.uncertainInFlightOperationId != null) Text("Uncertain write — do not retry", color = t.Fault)
        TextButton(onClick = onDisarm, enabled = armed, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text("Disarm") }
    }
}
