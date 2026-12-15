package com.tabletdiag

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private fun Enum<*>.displayLabel(): String = name.replace('_', ' ')

@Composable
fun HealthStatusPill(state: EngineHealthState, labelOverride: String? = null) {
    val colors = LocalStudioBoxColors.current.healthBadge(state)
    val actual = state.displayLabel()
    val label = labelOverride?.takeIf { it.isNotBlank() && it != actual }
    Surface(color = colors.background, contentColor = colors.foreground,
        shape = RoundedCornerShape(12.dp)) {
        Text(if (label == null) actual else "$actual · $label",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun OperationRiskBanner(riskTier: OperationRiskTier, rationale: String) {
    val colors = LocalStudioBoxColors.current.riskBadge(riskTier)
    Surface(modifier = Modifier.fillMaxWidth(), color = colors.background,
        contentColor = colors.foreground, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Pre-flight risk: " + riskTier.displayLabel(), style = MaterialTheme.typography.titleMedium)
            Text(rationale.ifBlank { "Operation details unavailable; verify before proceeding." },
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Count each affected component once, using the monitor's snapshot-time alert criteria. */
private fun activeAlertCount(snapshot: SystemHealthSnapshot): Int =
    snapshot.records.values.count { record ->
        record.status in setOf(EngineHealthState.FAILED, EngineHealthState.NOT_RESPONDING,
            EngineHealthState.DEGRADED) ||
            (record.status in setOf(EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED) &&
                record.failureReason != null) ||
            (record.lastObservedEpochMs > 0 && record.isEvidenceStale(snapshot.generatedEpochMs))
    }

/** Mount above navigation content; display only observed session state, never arm writes. */
@Composable
fun SessionAndAuthStatusBar(
    sessionSnapshot: CentralSessionSnapshot,
    healthSnapshot: SystemHealthSnapshot,
    onOpenHealth: () -> Unit,
    onOpenConsole: () -> Unit
) {
    val colors = LocalStudioBoxColors.current
    val layout = LocalStudioBoxLayout.current
    val alerts = activeAlertCount(healthSnapshot)
    val authColor = colors.healthBadge(when (sessionSnapshot.authorizationState) {
        CentralAuthorizationState.ARMED -> EngineHealthState.DEGRADED
        CentralAuthorizationState.DISARMED -> EngineHealthState.LOCKED
        CentralAuthorizationState.REVOKED -> EngineHealthState.FAILED
    })
    Surface(modifier = Modifier.fillMaxWidth(), color = colors.graphite,
        contentColor = colors.platinum, border = BorderStroke(layout.cardBorder, colors.border)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connection: " + sessionSnapshot.connectionState.displayLabel(),
                style = MaterialTheme.typography.titleMedium)
            Text("Transport: " + (sessionSnapshot.transportType ?: "None reported"))
            Text("Target: " + (sessionSnapshot.targetDeviceId ?: "None reported"))
            Text("Session: " + sessionSnapshot.sessionId.ifBlank { "None" })
            Surface(color = authColor.background, contentColor = authColor.foreground,
                shape = RoundedCornerShape(8.dp)) {
                Text("Authorization: " + sessionSnapshot.authorizationState.name,
                    modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.labelLarge)
            }
            if (sessionSnapshot.isOperationInFlight) Text("Operation in progress")
            if (sessionSnapshot.uncertainInFlightOperationId != null) {
                OperationRiskBanner(OperationRiskTier.NON_VOLATILE_WRITE,
                    "Uncertain delivery pending manual review. Do not replay.")
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val healthAction: @Composable () -> Unit = {
                    OutlinedButton(onClick = onOpenHealth,
                        modifier = Modifier.fillMaxWidth().heightIn(min = layout.minimumTouchTarget)) {
                        val badge = colors.healthBadge(if (alerts > 0 || healthSnapshot.hasActiveAlert)
                            EngineHealthState.DEGRADED else EngineHealthState.STANDBY)
                        Surface(color = badge.background, contentColor = badge.foreground,
                            shape = RoundedCornerShape(8.dp)) {
                            Text("Health · $alerts alerts", Modifier.padding(6.dp))
                        }
                    }
                }
                val consoleAction: @Composable () -> Unit = {
                    OutlinedButton(onClick = onOpenConsole,
                        modifier = Modifier.fillMaxWidth().heightIn(min = layout.minimumTouchTarget)) {
                        Text("Console")
                    }
                }
                if (maxWidth >= 360.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { healthAction() }
                        Box(Modifier.weight(1f)) { consoleAction() }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        healthAction()
                        consoleAction()
                    }
                }
            }
        }
    }
}

@Composable
fun EngineeringCardPanel(
    title: String,
    subtitle: String? = null,
    trailingBadge: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalStudioBoxColors.current
    val layout = LocalStudioBoxLayout.current
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(layout.cardRadius),
        colors = CardDefaults.cardColors(containerColor = colors.slatePanel, contentColor = colors.platinum),
        border = BorderStroke(layout.cardBorder, colors.border),
        elevation = CardDefaults.cardElevation(defaultElevation = layout.cardElevation)) {
        Column(Modifier.padding(layout.panelPadding),
            verticalArrangement = Arrangement.spacedBy(layout.cardSpacing)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 420.dp && trailingBadge != null) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        Box(Modifier.widthIn(max = 180.dp)) { trailingBadge() }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        trailingBadge?.invoke()
                    }
                }
            }
            if (!subtitle.isNullOrBlank()) Text(subtitle, color = colors.secondaryText,
                style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

/** UI availability is not authorization. The callback must retain all backend gates. */
@Composable
fun TruthfulActionButton(
    label: String,
    riskTier: OperationRiskTier,
    enabled: Boolean,
    unavailableReason: String?,
    onClick: () -> Unit
) {
    val layout = LocalStudioBoxLayout.current
    val colors = LocalStudioBoxColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val rationale = when (riskTier) {
            OperationRiskTier.READ_ONLY -> "Declared observational operation."
            OperationRiskTier.STATE_MUTATING -> "May change current device or application state."
            OperationRiskTier.NON_VOLATILE_WRITE -> "May modify persistent storage or configuration."
            OperationRiskTier.DESTRUCTIVE_RECOVERY -> "May erase data or cause irreversible changes."
        }
        OperationRiskBanner(riskTier, rationale)
        Button(onClick = { if (enabled) onClick() }, enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = layout.minimumTouchTarget)) {
            Text(label)
        }
        if (!enabled) Text(unavailableReason?.takeIf { it.isNotBlank() }
            ?: "Unavailable: no reason supplied by the caller.",
            color = colors.healthBadge(EngineHealthState.DEGRADED).foreground,
            style = MaterialTheme.typography.bodyMedium)
    }
}

/** Host in a bounded screen region. Panes supply non-scrolling content. */
@Composable
fun AdaptiveTabletLayout(
    isLandscape: Boolean,
    primaryPane: @Composable () -> Unit,
    secondaryPane: @Composable () -> Unit
) {
    val layout = StudioBoxLayoutTokens(isLandscape)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (isLandscape && maxWidth >= 600.dp && constraints.hasBoundedHeight) {
            Row(Modifier.fillMaxSize().padding(layout.panelPadding),
                horizontalArrangement = Arrangement.spacedBy(layout.panelSpacing)) {
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    primaryPane()
                }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    secondaryPane()
                }
            }
        } else {
            val modifier = Modifier.fillMaxWidth().then(
                if (constraints.hasBoundedHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            Column(modifier.padding(layout.panelPadding),
                verticalArrangement = Arrangement.spacedBy(layout.panelSpacing)) {
                primaryPane()
                secondaryPane()
            }
        }
    }
}
