package com.tabletdiag

/** Only non-identifying facts captured by the mounted Activity. */
internal data class ProfessionalAuditInputs(
    val visited: Set<ProfessionalDestination>,
    val toolsBound: Boolean,
    val healthInitialized: Boolean,
    val freshComponents: Int,
    val reportsLoaded: Boolean,
    val reportGenerated: Boolean,
    val sessionObserved: Boolean,
    val serialConnected: Boolean,
    val serialVisited: Boolean,
    val writePending: Boolean,
    val deliveryUncertain: Boolean,
    val learningCount: Int? = null,
    val offlineCheck: OfflineArchiveCheck? = null,
    val registeredEngines: Int? = null
) {
    init {
        require(freshComponents >= 0)
        require(learningCount == null || learningCount >= 0)
        require(registeredEngines == null || registeredEngines in 0..EngineId.values().size)
    }
}

internal fun matchingSerialOwner(snapshot: CentralSessionSnapshot, owner: TransportOwnerObservation): Boolean =
    snapshot.connectionState == CentralConnectionState.CONNECTED && owner.transportReady &&
        snapshot.ownerBindingId != null && snapshot.ownerBindingId == owner.bindingId &&
        snapshot.sessionId == owner.sessionId && snapshot.transportType == owner.transportType &&
        snapshot.targetDeviceId == owner.targetDeviceId &&
        snapshot.transportType in setOf("USB_SERIAL", "BLE")

/** A fresh registry for every snapshot prevents old ownership evidence from leaking forward. */
internal suspend fun professionalFeatureAudit(input: ProfessionalAuditInputs, now: Long): FeatureAccountabilityReport {
    val audit = FeatureAccountabilityAuditEngine()
    for (id in listOf("WORKSPACE", "REPORTS")) {
        audit.registerCustomFeatureAudit(FeatureAuditEntry(id, "24", if (id == "WORKSPACE")
            "Workspace navigation" else "Reports navigation", "Professional shell",
            FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN, OperationRiskTier.READ_ONLY, false, false,
            "Open the destination to check its route.", "No screen observation yet."))
    }
    for (destination in input.visited) {
        val id = if (destination == ProfessionalDestination.DASHBOARD) "HOME" else destination.name
        val complete = destination != ProfessionalDestination.TOOLS || input.toolsBound
        audit.registerBackendEvidence(id, FeatureBackendEvidence(true, complete,
            "The host displayed this destination. This checks navigation only.",
            "One or more tool routes are missing."))
    }
    if (input.healthInitialized) {
        audit.registerBackendEvidence("health-monitor", FeatureBackendEvidence(true, input.freshComponents > 0,
            "Health monitor initialized. Fresh component observations: " + input.freshComponents,
            "Refresh Health Center to collect current observations."))
        audit.registerBackendEvidence("incident-detection", FeatureBackendEvidence(true, true,
            "The incident engine is bound to the health monitor and session controller.",
            "Incident monitoring requires an initialized health controller."))
    }
    if (input.reportsLoaded || input.reportGenerated) {
        audit.registerBackendEvidence("sanitized-reports", FeatureBackendEvidence(true,
            input.reportsLoaded && input.reportGenerated,
            if (input.reportGenerated) "A sanitized report was generated and saved in this Activity."
            else "The private report archive loaded.",
            if (input.reportsLoaded) "Generate a sanitized report to verify the save path."
            else "The local archive is unavailable."))
    }
    if (input.sessionObserved) audit.registerBackendEvidence("session-security",
        FeatureBackendEvidence(true, false, "The central session received an owner observation.",
            "End-to-end security validation still requires physical testing."))
    if (input.serialVisited) audit.registerBackendEvidence("serial-hex",
        FeatureBackendEvidence(true, input.serialConnected && !input.deliveryUncertain && !input.writePending,
            "The serial workspace was displayed. Connection checks use the current owner only.",
            when {
                input.deliveryUncertain -> "A prior write has uncertain delivery. Review it before continuing."
                input.writePending -> "A transport write is in progress."
                else -> "A matching USB serial or BLE transport is required."
            }))
    input.learningCount?.let { count ->
        audit.registerBackendEvidence("command-learning", FeatureBackendEvidence(true,
            count > 0 && input.serialConnected && !input.deliveryUncertain && !input.writePending,
            "Validated usage response for this attachment. Candidates found: $count. Candidates require independent verification.",
            when {
                input.deliveryUncertain -> "Review uncertain delivery before continuing."
                input.writePending -> "A write is in progress."
                else -> "The response yielded no command candidates."
            }))
    }
    input.offlineCheck?.let { result ->
        val note = when (result) {
            OfflineArchiveCheck.ABSENT -> "No offline v3 archive was found."
            OfflineArchiveCheck.EMPTY -> "The offline v3 archive contains no records."
            OfflineArchiveCheck.UNVERIFIED -> "The archive could not be verified. Its contents were left unchanged."
            OfflineArchiveCheck.VERIFIED -> "Stored v3 records passed integrity checks. Live revalidation is still required."
        }
        audit.registerBackendEvidence("offline-intelligence", FeatureBackendEvidence(true,
            result == OfflineArchiveCheck.VERIFIED, "Read-only local archive integrity check. " +
                if (result == OfflineArchiveCheck.VERIFIED) note else "No live permissions granted.", note))
    }
    input.registeredEngines?.let { count ->
        val expected = EngineId.values().size
        audit.registerBackendEvidence("service-registry", FeatureBackendEvidence(true,
            input.healthInitialized && count == expected,
            "$count of $expected engine IDs registered. Registration alone does not verify hardware.",
            if (!input.healthInitialized) "Health initialization is incomplete." else "Some engines have no registered adapter."))
    }
    // Never supply write authority. No mutating feature is certified by this view.
    return audit.runAccountabilityAudit(input.serialConnected, false, now)
}

internal fun currentLearningCount(binding: String?, session: String?, count: Int?,
    snapshot: CentralSessionSnapshot, owner: TransportOwnerObservation): Int? =
    count?.takeIf { binding != null && binding == owner.bindingId && session == owner.sessionId &&
        matchingSerialOwner(snapshot, owner) }
