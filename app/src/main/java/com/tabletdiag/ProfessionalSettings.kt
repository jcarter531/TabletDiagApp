package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Values are supplied by the host; null means unavailable, never a guessed default. */
data class ProfessionalSettingsState(
    val buildLabel: String?,
    val profileLabel: String?,
    val gateArmed: Boolean?,
    val loggingEnabled: Boolean?,
    val guidedMode: Boolean?,
    val loggingHealthy: Boolean? = null
)

@Composable
fun ProfessionalSettings(
    state: ProfessionalSettingsState,
    onGuidedMode: ((Boolean) -> Unit)? = null,
    onDisarm: (() -> Unit)? = null,
    onOpenDiagnostics: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Text("Manage application preferences and inspect security and diagnostic status.")
        ProfessionalPanel("Application", Modifier.fillMaxWidth()) {
            Text("Build: " + (state.buildLabel ?: "Unavailable"))
            Text("Profile: " + (state.profileLabel ?: "Unavailable"))
            Text("Appearance: Professional dark theme")
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Guided mode")
                    Text(if (state.guidedMode == null) "Unavailable" else "Easy English guidance")
                }
                if (state.guidedMode != null) {
                    Switch(checked = state.guidedMode, onCheckedChange = { onGuidedMode?.invoke(it) },
                        enabled = onGuidedMode != null)
                }
            }
        }
        ProfessionalPanel("Security", Modifier.fillMaxWidth()) {
            Text("Write authorization: " + when (state.gateArmed) {
                true -> "Armed"
                false -> "Disarmed"
                null -> "Unavailable"
            })
            Text("Hardware writes require existing session authorization and confirmation.")
            ProfessionalAction("Disarm writes", state.gateArmed == true && onDisarm != null,
                { onDisarm?.invoke() })
        }
        ProfessionalPanel("Diagnostics and logging", Modifier.fillMaxWidth()) {
            Text("Logging: " + when (state.loggingEnabled) {
                true -> "Enabled"
                false -> "Disabled"
                null -> "Unavailable"
            })
            Text("Log storage health: " + when (state.loggingHealthy) {
                true -> "Healthy"
                false -> "Storage failure reported"
                null -> "Unavailable"
            })
            ProfessionalAction("Open Health Center", onOpenDiagnostics != null,
                { onOpenDiagnostics?.invoke() })
        }
    }
}
