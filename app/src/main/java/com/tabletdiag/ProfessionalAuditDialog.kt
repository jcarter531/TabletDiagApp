package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal fun auditStatusLabel(status: FeatureWiringStatus): String = when (status) {
    FeatureWiringStatus.WIRED_OPERATIONAL -> "Ready"
    FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE -> "Gated"
    FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE -> "Needs review"
    FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN -> "Unverified"
}

@Composable
internal fun ProfessionalAuditDialog(input: ProfessionalAuditInputs, onClose: () -> Unit) {
    val report by produceState<FeatureAccountabilityReport?>(null, input) {
        value = null
        value = professionalFeatureAudit(input, System.currentTimeMillis())
    }
    var issuesOnly by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    LaunchedEffect(issuesOnly) { scroll.scrollTo(0) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Feature audit") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val audit = report
                if (audit == null) Text("Checking current evidence…") else {
                    val degraded = audit.entries.count { it.wiringStatus == FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE }
                    Text("${audit.totalAuditedCount} checks · ${audit.wiredCount} ready · ${audit.gatedCount} gated · $degraded need review · ${audit.stubViolationCount} unverified")
                    Text("Navigation checks cover screens opened in this Activity. Unverified items lack registered evidence. This audit sends no commands.")
                    FilterChip(selected = issuesOnly, onClick = { issuesOnly = !issuesOnly },
                        label = { Text("Show only items needing attention") })
                    audit.entries.filter { !issuesOnly || it.wiringStatus != FeatureWiringStatus.WIRED_OPERATIONAL }
                        .forEach { entry ->
                            Divider()
                            Text(entry.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(auditStatusLabel(entry.wiringStatus), color = MaterialTheme.colorScheme.primary)
                            Text(entry.evidenceSummary, style = MaterialTheme.typography.bodySmall)
                            if (entry.wiringStatus == FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE ||
                                entry.wiringStatus == FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE)
                                Text(entry.unavailabilityExplanation, style = MaterialTheme.typography.bodySmall)
                        }
                }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}
