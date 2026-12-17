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
    val registeredEngines: Int? = null,
    val workspaceReads: Set<WorkspaceReadEvidence> = emptySet(),
    val support: LocalSupportEvidence = LocalSupportEvidence(),
    val guidanceSnapshotVerified: Boolean = false,
    val rxSample: PassiveRxSample? = null,
    val inventory: ControlInventory? = null,
    val foreground: ForegroundEvidence? = null,
    val usbHintStatus: ExtensionPackStatus? = null,
    val lastRecheck: RecoveryAttemptRecord? = null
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
    if (input.serialConnected && !input.writePending && !input.deliveryUncertain) {
        input.inventory?.let { inventory ->
            audit.registerBackendEvidence("dynamic-controls", FeatureBackendEvidence(true, false,
                "Last inventory. " + inventory.summary,
                "Saved controls require current registry access. This check never executes an operation."))
        }
        input.rxSample?.let { sample ->
            audit.registerBackendEvidence("protocol-intelligence", FeatureBackendEvidence(true, false,
                sample.label, "A received chunk may be partial. Device identity and protocol remain unverified."))
        }
    }
    input.lastRecheck?.takeIf { it.actionType == RecoveryActionType.REFRESH_DETECTION_AND_PERMISSIONS &&
        it.attemptNumber > 0 && it.outcome in setOf(RecoveryOutcome.DEFERRED_COOLDOWN,
            RecoveryOutcome.FAILED_ESCALATED_MANUAL, RecoveryOutcome.SUCCEEDED_VERIFIED) }?.let { attempt ->
        audit.registerBackendEvidence("safe-recovery", FeatureBackendEvidence(true, false,
            "Last service recheck. " + attempt.checkMessage(),
            "Passive checks only. Hardware recovery and command replay are unavailable."))
    }
    input.usbHintStatus?.let { status ->
        val enabled = status == ExtensionPackStatus.ENABLED_VERIFIED
        audit.registerBackendEvidence("extension-packs", FeatureBackendEvidence(true, enabled,
            when (status) {
                ExtensionPackStatus.ENABLED_VERIFIED -> "Bundled USB hint pack passed schema and checksum checks. No device identity verified."
                ExtensionPackStatus.DISABLED_BY_USER -> "Bundled USB hints disabled for this session."
                else -> "Bundled USB hint pack rejected. No matches displayed."
            }, if (status == ExtensionPackStatus.DISABLED_BY_USER) "Enable USB hints in Devices."
               else "Only the bundled metadata pack is supported. Hardware identity requires separate evidence."))
    }
    input.foreground?.let { evidence ->
        audit.registerBackendEvidence("crash-sentinel", FeatureBackendEvidence(true,
            evidence.persisted && evidence.prior != PriorForeground.UNKNOWN, evidence.message,
            "Session history or marker storage is unavailable. No recovery was attempted."))
    }
    if (input.guidanceSnapshotVerified) {
        audit.registerBackendEvidence("configuration-snapshots", FeatureBackendEvidence(true, false,
            "A local guidance snapshot passed checksum and scope verification.",
            "Only the app guidance preference was captured. Device configuration remains unverified."))
    }
    val support = input.support
    support.helpTopics?.let { count ->
        audit.registerBackendEvidence("offline-help", FeatureBackendEvidence(true, count > 0,
            "Offline help index returned $count topics.", "The help index is empty."))
    }
    support.toolsPresent?.let { count ->
        audit.registerBackendEvidence("dependency-manager", FeatureBackendEvidence(true, false,
            "$count of 2 bundled executables were present at the last check." +
                (support.toolsVerified?.let { " $it matched the packaged checksum manifest." } ?: ""),
            "Tool version, dependencies and device access remain unverified."))
    }
    support.usbNodes?.let { count ->
        audit.registerBackendEvidence("topology", FeatureBackendEvidence(true, count > 0,
            "USB map rendered with $count directly observed devices. No downstream identities certified.",
            "Only the host was observed. Reopen the USB map after attaching a device."))
    }
    support.mountedRemovable?.let { count ->
        audit.registerBackendEvidence("otg-storage", FeatureBackendEvidence(true, false,
            "Android reported $count mounted removable volumes. USB origin is unverified.",
            "Volume provenance and document access require separate verification."))
    }
    // Historical observations cannot establish current device access or full capability.
    for (read in input.workspaceReads) {
        audit.registerBackendEvidence(read.featureId, FeatureBackendEvidence(true, false,
            "Observed in this Activity. " + read.observation + if (input.serialConnected) "" else " " + read.remaining, read.remaining))
    }
    // Never supply write authority. No mutating feature is certified by this view.
    return audit.runAccountabilityAudit(input.serialConnected, false, now)
}

internal fun currentLearningCount(binding: String?, session: String?, count: Int?,
    snapshot: CentralSessionSnapshot, owner: TransportOwnerObservation): Int? =
    count?.takeIf { binding != null && binding == owner.bindingId && session == owner.sessionId &&
        matchingSerialOwner(snapshot, owner) }

/** Closed labels only. No files, output, hardware identifiers or grants are retained. */
internal enum class WorkspaceReadEvidence(val featureId: String, val observation: String, val remaining: String) {
    FOLDER("file-explorer", "A document provider returned a folder listing.",
        "Device file transfer and current provider permissions require separate verification."),
    IMAGE("firmware-manager", "A local firmware image was read and hashed.",
        "A checksum alone cannot prove target compatibility or safe installation."),
    PARTITIONS("memory-partitions", "A local partition table passed structural validation.",
        "Physical device memory access remains unverified."),
    USB_STATUS("usb-bulk-control", "A standard USB status request returned exactly two bytes.",
        "Bulk transfers and outbound control operations remain unverified."),
    FASTBOOT("adb-fastboot", "A Fastboot product query completed with a response.",
        "ADB and other Fastboot operations remain unverified."),
    ROOT_INVENTORY("root-ethernet", "A root session returned tablet kernel inventory.",
        "Ethernet and downstream device access remain unverified.")
}

internal fun localImageEvidence(bytes: Long, digest: String, validated: Boolean, entries: Int): Set<WorkspaceReadEvidence> {
    if (bytes <= 0 || !digest.matches(Regex("[0-9a-fA-F]{64}"))) return emptySet()
    return if (validated && entries > 0) setOf(WorkspaceReadEvidence.IMAGE, WorkspaceReadEvidence.PARTITIONS)
        else setOf(WorkspaceReadEvidence.IMAGE)
}

internal fun fastbootReadObserved(completed: Boolean, payload: String?): Boolean =
    completed && !payload.isNullOrBlank()

internal fun usbStatusObserved(received: Int): Boolean = received == 2

/** Last successful local observations. A null count means no observation. */
internal data class LocalSupportEvidence(val helpTopics: Int? = null, val toolsPresent: Int? = null,
    val usbNodes: Int? = null, val mountedRemovable: Int? = null, val toolsVerified: Int? = null) {
    init {
        require(listOfNotNull(helpTopics, usbNodes, mountedRemovable).all { it >= 0 })
        require(toolsPresent == null || toolsPresent in 0..2)
        require(toolsVerified == null || (toolsPresent != null && toolsVerified in 0..toolsPresent))
    }
}

internal suspend fun bundledToolInventory(engine: OperationsSupportEngine,
    available: (String) -> Boolean): List<ToolDependencyStatus> =
    listOf("adb", "fastboot").map { tool ->
        engine.evaluateDependency(tool, if (tool == "adb") "ADB" else "Fastboot",
            "Bundled executable", builtIn = true, builtInReady = available(tool))
    }

internal fun observedUsbCount(map: HardwareTopologySnapshot): Int =
    map.links.count { it.fromNodeId == "host-tablet" && it.transportLabel == "USB" &&
        it.evidenceBasis == EvidenceBasis.OBSERVED_HARDWARE }

internal fun mountedRemovableCount(volumes: List<Pair<Boolean,String>>): Int =
    volumes.count { (removable, state) -> removable && state in setOf("mounted", "mounted_ro") }

/** Passive file evidence only; no process launch, target discovery or authorization. */
internal enum class BundledToolIntegrity { NOT_PRESENT, MANIFEST_UNAVAILABLE, VERIFIED, MISMATCH, UNREADABLE }

internal fun parseBundledToolManifest(source: java.io.InputStream): Map<String, String>? =
    runCatching {
        val bytes = ByteArray(256)
        var length = 0
        while (length < bytes.size) {
            val count = source.read(bytes, length, bytes.size - length)
            if (count < 0) break
            if (count == 0) return@runCatching null
            length += count
        }
        if (length == bytes.size || bytes.take(length).any { it.toInt() !in 0..127 }) return@runCatching null
        val lines = String(bytes, 0, length, Charsets.US_ASCII).trimEnd('\n').split('\n')
        if (lines.size != 2) return@runCatching null
        val entries = linkedMapOf<String, String>()
        for (line in lines) {
            val parts = line.split(' ')
            if (parts.size != 2 || parts[0] !in setOf("adb", "fastboot") ||
                !parts[1].matches(Regex("[0-9a-f]{64}")) || entries.put(parts[0], parts[1]) != null) return@runCatching null
        }
        entries.takeIf { it.keys == setOf("adb", "fastboot") }
    }.getOrNull()

internal fun checkBundledToolIntegrity(present: Boolean, expected: String?,
    open: () -> java.io.InputStream): BundledToolIntegrity {
    if (!present) return BundledToolIntegrity.NOT_PRESENT
    if (expected == null || !expected.matches(Regex("[0-9a-f]{64}"))) return BundledToolIntegrity.MANIFEST_UNAVAILABLE
    return try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var total = 0L
        open().use { source ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                if (count == 0) return BundledToolIntegrity.UNREADABLE
                total += count
                if (total > 128L * 1024 * 1024) return BundledToolIntegrity.UNREADABLE
                digest.update(buffer, 0, count)
            }
        }
        if (total == 0L) BundledToolIntegrity.UNREADABLE
        else if (digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expected)
            BundledToolIntegrity.VERIFIED else BundledToolIntegrity.MISMATCH
    } catch (_: Exception) { BundledToolIntegrity.UNREADABLE }
}
