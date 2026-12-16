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

/** Presentation preference only; never changes authorization or enables an operation. */
fun professionalWorkspaceGuidance(page: String): String? = when (page) {
    "Dashboard" -> "Start by scanning for attached devices. Detection does not verify the downstream target."
    "USB" -> "Select your USB device and grant Android permission. A serial bridge is not the target device."
    "BLE" -> "Start a Bluetooth scan and select a device. Compatible services must be verified before communicating."
    "Intelligence" -> "Inspect device evidence and saved profiles. Restored information must be verified for this session."
    "Discovery", "Command Center", "W960T" -> "Use independently verified operations. Review the actual device response before continuing."
    "Memory Explorer" -> "Inspect available storage or partition information. Unknown access remains unavailable."
    "Files" -> "Use the Android document picker to choose a destination. Existing write checks still apply."
    "Tools", "Professional Tools" -> "Choose the tool that matches the device interface. Connecting does not authorize writes."
    "Devices" -> "Refresh USB inventory or open the Bluetooth scan. Detected descriptors and advertisements do not establish device identity."
    "Activity" -> "Review sanitized recorded events or open the existing session export workspace."
    "Root" -> "Root diagnostics require actual root access and do not establish target write access."
    "Reports" -> "Generate a sanitized report from available observations. Unknown outcomes remain unknown."
    "Session History", "Export" -> "Review recorded device sessions and choose a destination for sanitized exports."
    "Health Center" -> "Refresh available service observations. A service check is not physical hardware certification."
    "Settings" -> "Change display guidance or review authorization and saved profiles."
    "USB Control" -> "Review the selected target and transfer details. Existing authorization and confirmation are mandatory."
    "Workspace" -> "Use private local storage and the document pickers for imports and exports."
    else -> null
}

/** Display stored metadata only. It is never an identity or authorization proof. */
fun professionalSavedProfileLabel(snapshot: DeviceIntelligenceDatabase.Snapshot?): String {
    if (snapshot == null) return "No saved profile available"
    val record = snapshot.record
    val label = (record.runtimeIdentity?.targetModel ?: record.hardware.downstream?.model
        ?: record.hardware.directDevice?.model)?.filterNot { it.isISOControl() }?.trim()?.take(80)
    return if (label.isNullOrBlank()) "Saved profile • revalidation required"
        else "$label • saved metadata, revalidation required"
}

@Composable
fun ProfessionalSettings(
    state: ProfessionalSettingsState,
    onGuidedMode: ((Boolean) -> Unit)? = null,
    onDisarm: (() -> Unit)? = null,
    onOpenDiagnostics: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenProfiles: (() -> Unit)? = null,
    onOpenIntelligence: (() -> Unit)? = null
) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Text("Manage application preferences and inspect security and diagnostic status.")
        ProfessionalPanel("Application", Modifier.fillMaxWidth()) {
            Text("Build: " + (state.buildLabel ?: "Unavailable"))
            Text("Profile: " + (state.profileLabel ?: "Unavailable"))
            ProfessionalAction("View saved device profiles", onOpenProfiles != null, { onOpenProfiles?.invoke() })
            ProfessionalAction("Open device intelligence", onOpenIntelligence != null, { onOpenIntelligence?.invoke() })
            Text("Settings appearance: Professional dark theme")
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Guided mode")
                    Text(if (state.guidedMode == null) "Unavailable" else "Show Easy English tips in workspaces")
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
