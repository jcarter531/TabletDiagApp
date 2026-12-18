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
import androidx.compose.ui.platform.LocalDensity

@Composable
fun ProfessionalTopBar(query: String, onQueryChange: (String) -> Unit,
    bluetoothStatus: String, onBluetoothAction: (() -> Unit)?, onActivity: () -> Unit) {
    val t = StudioBoxProfessionalTokens
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().background(t.Sidebar)
        .padding(horizontal = 12.dp, vertical = 4.dp)) {
        val search: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(query, onQueryChange, modifier = modifier, singleLine = true,
                placeholder = { Text("Find a workspace") }, label = { Text("Navigation search") })
        }
        val status: @Composable (Modifier) -> Unit = { modifier ->
            if (onBluetoothAction != null) {
                TextButton(onClick = onBluetoothAction,
                    modifier = modifier.heightIn(min = t.MinimumTouchTarget)) {
                    Text(bluetoothStatus, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Text(bluetoothStatus, modifier = modifier, color = t.TextSecondary,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (maxWidth.value / fontScale >= 640f) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                search(Modifier.width(300.dp))
                Spacer(Modifier.weight(1f))
                status(Modifier.widthIn(max = 250.dp))
                TextButton(onClick = onActivity, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) {
                    Text("Activity")
                }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                search(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    status(Modifier.weight(1f))
                    TextButton(onClick = onActivity, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) {
                        Text("Activity")
                    }
                }
            }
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
                Text("Central session: " + professionalConnectionLabel(snapshot.connectionState), color = t.TextSecondary)
                Text("Profile: " + (profileLabel ?: "Unavailable"), color = t.TextSecondary)
                Text(buildLabel ?: "StudioBox 3.0 · Build unavailable", color = t.TextSecondary)
            }
        }
        TextButton(onClick = onDisarm, enabled = armed, modifier = Modifier.heightIn(min = t.MinimumTouchTarget)) { Text("Disarm") }
    }
}
