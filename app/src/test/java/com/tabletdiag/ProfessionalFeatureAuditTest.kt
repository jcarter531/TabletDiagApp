package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ProfessionalFeatureAuditTest {
    private val empty = ProfessionalAuditInputs(emptySet(), false, false, 0, false, false,
        false, false, false, false, false)
    private fun audit(input: ProfessionalAuditInputs) = runBlocking { professionalFeatureAudit(input, 100L) }
    private fun status(input: ProfessionalAuditInputs, id: String) =
        audit(input).entries.single { it.featureId == id }.wiringStatus
    private val ready = FeatureWiringStatus.WIRED_OPERATIONAL
    private val missing = FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN
    private val degraded = FeatureWiringStatus.DEGRADED_MISSING_PREREQUISITE
    private val serial = empty.copy(serialVisited = true, serialConnected = true)
    private val owner = TransportOwnerObservation(1, "b", "s", "BLE", "target", true)
    private val connected = CentralSessionSnapshot(sessionId = "s", ownerBindingId = "b",
        transportType = "BLE", targetDeviceId = "target", connectionState = CentralConnectionState.CONNECTED)

    @Test fun noEvidenceLeavesAllChecksUnverified() {
        val report = audit(empty)
        assertEquals(35, report.totalAuditedCount)
        assertEquals(35, report.stubViolationCount)
        assertFalse(report.isReleaseReady)
    }
    @Test fun allDestinationsCoverOnlyNavigation() {
        val report = audit(empty.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true))
        assertEquals(8, report.wiredCount)
        assertEquals(27, report.stubViolationCount)
    }
    @Test fun workspaceAndReportsAreIndependent() {
        val input = empty.copy(visited = setOf(ProfessionalDestination.WORKSPACE))
        assertEquals(ready, status(input, "WORKSPACE"))
        assertEquals(missing, status(input, "REPORTS"))
    }
    @Test fun toolScreenAloneCannotVerifyBindings() {
        assertEquals(degraded, status(empty.copy(visited = setOf(ProfessionalDestination.TOOLS)), "TOOLS"))
    }
    @Test fun staleHealthIsDegraded() {
        assertEquals(degraded, status(empty.copy(healthInitialized = true), "health-monitor"))
        assertEquals(ready, status(empty.copy(healthInitialized = true, freshComponents = 1), "health-monitor"))
    }
    @Test fun incidentBindingDoesNotClaimRecovery() {
        val input = empty.copy(healthInitialized = true)
        assertEquals(ready, status(input, "incident-detection"))
        assertEquals(missing, status(input, "safe-recovery"))
    }
    @Test fun reportArchiveRequiresGenerationEvidence() {
        val input = empty.copy(reportsLoaded = true)
        assertEquals(degraded, status(input, "sanitized-reports"))
        assertEquals(ready, status(input.copy(reportGenerated = true), "sanitized-reports"))
    }
    @Test fun missingSessionGatesObservedTerminal() {
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE,
            status(empty.copy(serialVisited = true), "serial-hex"))
    }
    @Test fun matchingOwnerRequiredForSerialReadiness() {
        assertTrue(matchingSerialOwner(connected, owner))
        assertFalse(matchingSerialOwner(connected, owner.copy(bindingId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(sessionId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(targetDeviceId = "other")))
        assertFalse(matchingSerialOwner(connected, owner.copy(transportReady = false)))
    }
    @Test fun busyAndUncertainWritesPreventReadyLabel() {
        assertEquals(ready, status(serial, "serial-hex"))
        assertEquals(degraded, status(serial.copy(writePending = true), "serial-hex"))
        assertEquals(degraded, status(serial.copy(deliveryUncertain = true), "serial-hex"))
    }
    @Test fun previousEvidenceCannotLeakToLaterAudit() {
        assertEquals(ready, status(serial, "serial-hex"))
        assertEquals(missing, status(empty, "serial-hex"))
    }
    @Test fun sessionPresenceCannotCertifySecurityOrMutation() {
        val input = serial.copy(sessionObserved = true)
        assertEquals(degraded, status(input, "session-security"))
        assertTrue(audit(input).entries.filter { it.requiresWriteGateArm }.all { it.wiringStatus == missing })
    }
    @Test fun everyClassificationHasDistinctLabel() {
        assertEquals(4, FeatureWiringStatus.values().map(::auditStatusLabel).toSet().size)
    }
    @Test fun auditDoesNotDisarmAnExistingGate() {
        WriteGate.arm("audit-fixture")
        try {
            audit(serial)
            assertTrue(WriteGate.allowed("audit-fixture", true))
        } finally { WriteGate.disarm() }
    }
    @Test fun activeOwnerDoesNotCertifyUnopenedTerminal() {
        assertEquals(missing, status(empty.copy(serialConnected = true), "serial-hex"))
    }

    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private val now = 100000L
    private val archive get() = java.io.File(folder.root, "Offline_Intelligence_v3.json")
    private fun record(id:String="private-id",schema:Int=3,revalidate:Boolean=true,
        commands:Set<String> = linkedSetOf("a","b"), checksum:String?=null,
        adapter:String?="private-adapter",family:String?="family",
        errors:List<String> = listOf("private error")):DeviceFingerprintRecord {
        fun build(h:String)=DeviceFingerprintRecord(id,schema,"10C4:EA60",adapter,family,"v1","ASCII",
            "115200 8N1","115200 8N1",commands,setOf("private capability"),errors,
            listOf("private recovery"),"private provenance",listOf("private limitation"),h,now,revalidate)
        return build(checksum ?: build("").computeCanonicalSha256())
    }

    @Test fun absentArchiveDoesNotCreateStorage() = runBlocking {
        val root = java.io.File(folder.root, "absent")
        assertEquals(OfflineArchiveCheck.ABSENT, DeviceIntelligenceDatabase(root).inspectOfflineArchive())
        assertFalse(root.exists())
    }

    @Test fun emptyArchiveDoesNotProvePersistence() = runBlocking {
        archive.writeText("""{"schemaVersion":3,"records":[]}""")
        assertEquals(OfflineArchiveCheck.EMPTY, DeviceIntelligenceDatabase(folder.root).inspectOfflineArchive())
    }

    @Test fun validArchiveRemainsByteIdenticalAndDoesNotActivateProfile() = runBlocking {
        DeviceIntelligenceDatabase(folder.root).saveFingerprint(record())
        val bytes = archive.readBytes()
        val db = DeviceIntelligenceDatabase(folder.root)
        assertEquals(OfflineArchiveCheck.VERIFIED, db.inspectOfflineArchive())
        assertArrayEquals(bytes, archive.readBytes())
        assertTrue(db.intelligenceSnapshot.value.records.isEmpty())
        assertNull(db.intelligenceSnapshot.value.activeRevalidatedProfile)
    }

    @Test fun corruptedFingerprintRemainsUntouched() = runBlocking {
        DeviceIntelligenceDatabase(folder.root).saveFingerprint(record())
        archive.writeText(archive.readText().replace("private-id","changed-id"))
        val bytes = archive.readBytes()
        assertEquals(OfflineArchiveCheck.UNVERIFIED, DeviceIntelligenceDatabase(folder.root).inspectOfflineArchive())
        assertArrayEquals(bytes, archive.readBytes())
    }

    @Test fun legacyArchiveNeverMigratesDuringAudit() = runBlocking {
        val legacy = """{"schemaVersion":2,"records":[]}"""
        archive.writeText(legacy)
        assertEquals(OfflineArchiveCheck.UNVERIFIED, DeviceIntelligenceDatabase(folder.root).inspectOfflineArchive())
        assertEquals(legacy, archive.readText())
    }

    @Test fun quarantinedArchiveIsNotReady() = runBlocking {
        archive.writeText("""{"schemaVersion":3,"records":[],"quarantinedCount":1}""")
        assertEquals(OfflineArchiveCheck.UNVERIFIED, DeviceIntelligenceDatabase(folder.root).inspectOfflineArchive())
    }

    @Test fun offlineEvidenceRequiresVerifiedRecords() {
        for (result in OfflineArchiveCheck.values()) {
            assertEquals(if (result == OfflineArchiveCheck.VERIFIED) ready else degraded,
                status(empty.copy(offlineCheck = result), "offline-intelligence"))
        }
    }

    @Test fun learningRejectsReplacementSessions() {
        assertNull(currentLearningCount("b", "other", 1, connected, owner))
        assertNull(currentLearningCount("other", "s", 1, connected, owner))
        assertEquals(2, currentLearningCount("b", "s", 2, connected, owner))
    }

    @Test fun learningDropsDisconnectedEvidence() {
        assertNull(currentLearningCount("b","s",1,connected,owner.copy(transportReady = false)))
    }

    @Test fun emptyResponseDoesNotCertifyLearning() {
        assertEquals(degraded, status(serial.copy(learningCount = 0), "command-learning"))
    }

    @Test fun candidatesDoNotGrantDynamicExecution() {
        val input = serial.copy(learningCount = 2)
        assertEquals(ready, status(input, "command-learning"))
        assertEquals(missing, status(input, "dynamic-control-write"))
        assertEquals(missing, status(input, "dynamic-controls"))
    }

    @Test fun uncertaintySuppressesLearningReadiness() {
        val input = serial.copy(learningCount = 2)
        assertEquals(degraded, status(input.copy(deliveryUncertain = true), "command-learning"))
        assertEquals(degraded, status(input.copy(writePending = true), "command-learning"))
    }

    @Test fun partialRegistryReportsMissingAdapters() {
        assertEquals(degraded, status(empty.copy(healthInitialized = true, registeredEngines = 6), "service-registry"))
    }

    @Test fun completeRegistryRequiresInitialization() {
        val input = empty.copy(registeredEngines = EngineId.values().size)
        assertEquals(degraded, status(input, "service-registry"))
        assertEquals(ready, status(input.copy(healthInitialized = true), "service-registry"))
    }

    @Test fun threeAdditionalEvidenceSourcesLeaveNineteenUnverified() {
        val input = serial.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true,
            healthInitialized = true, freshComponents = 1, reportsLoaded = true, reportGenerated = true,
            sessionObserved = true, learningCount = 1, offlineCheck = OfflineArchiveCheck.EMPTY, registeredEngines = 6)
        assertEquals(19, audit(input).stubViolationCount)
        assertFalse(audit(input).isReleaseReady)
    }

    private val allReads = WorkspaceReadEvidence.values().toSet()
    private val digest = "a".repeat(64)

    @Test fun workspaceEvidenceIsLimitedToSixUniqueDomains() {
        assertEquals(6, allReads.map { it.featureId }.distinct().size)
    }
    @Test fun noWorkspaceReadIsInferredFromNavigation() {
        val input = serial.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true)
        for (read in allReads) assertEquals(missing, status(input,read.featureId))
    }
    @Test fun folderListingNeverVerifiesOtgOrEditing() {
        val input = serial.copy(workspaceReads = setOf(WorkspaceReadEvidence.FOLDER))
        assertEquals(degraded, status(input,"file-explorer"))
        assertEquals(missing, status(input,"otg-storage"))
        assertEquals(missing, status(input,"workspace-write"))
    }
    @Test fun firmwareHashIsEvidenceOnlyForNonemptyImage() {
        assertTrue(localImageEvidence(0,digest,true,1).isEmpty())
        assertEquals(setOf(WorkspaceReadEvidence.IMAGE), localImageEvidence(100,digest,false,0))
    }
    @Test fun invalidDigestCannotRegisterImageOrTable() {
        for (bad in listOf("",digest.drop(1),"z".repeat(64)))
            assertTrue(localImageEvidence(4096,bad,true,3).isEmpty())
    }
    @Test fun partitionEvidenceRequiresNonemptyValidatedTable() {
        assertFalse(WorkspaceReadEvidence.PARTITIONS in localImageEvidence(4096,digest,false,2))
        assertFalse(WorkspaceReadEvidence.PARTITIONS in localImageEvidence(4096,digest,true,0))
        assertTrue(WorkspaceReadEvidence.PARTITIONS in localImageEvidence(4096,digest,true,2))
    }
    @Test fun usbStatusRequiresBothBytes() {
        for (n in listOf(-1,0,1,3)) assertFalse(usbStatusObserved(n))
        assertTrue(usbStatusObserved(2))
    }
    @Test fun fastbootReadRequiresSuccessfulNonblankResponse() {
        assertFalse(fastbootReadObserved(false,"error"))
        assertFalse(fastbootReadObserved(true,null))
        assertFalse(fastbootReadObserved(true,"  "))
        assertTrue(fastbootReadObserved(true,"product"))
    }
    @Test fun fastbootProductDoesNotCertifyAdb() {
        val input = serial.copy(workspaceReads = setOf(WorkspaceReadEvidence.FASTBOOT))
        assertEquals(degraded,status(input,"adb-fastboot"))
        assertEquals(missing,status(input,"usb-bulk-control"))
    }
    @Test fun hostInventoryCannotCertifyEthernetOrDeviceMemory() {
        val input = serial.copy(workspaceReads = setOf(WorkspaceReadEvidence.ROOT_INVENTORY))
        assertEquals(degraded,status(input,"root-ethernet"))
        assertEquals(missing,status(input,"memory-partitions"))
    }
    @Test fun previousReadsNeverGrantLiveAccess() {
        val input = empty.copy(workspaceReads = allReads)
        for (read in allReads) assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE,
            status(input,read.featureId))
    }
    @Test fun evenActiveSessionsCannotPromoteHistoricalReads() {
        val input = serial.copy(workspaceReads = allReads)
        for (read in allReads) assertEquals(degraded, status(input,read.featureId))
    }
    @Test fun workspaceEvidenceNeverClaimsWriteAuthority() {
        val report = audit(serial.copy(workspaceReads = allReads))
        assertTrue(report.entries.filter { it.requiresWriteGateArm }.all { it.wiringStatus == missing })
    }
    @Test fun workspaceObservationsDoNotLeakAcrossActivitySnapshots() {
        audit(serial.copy(workspaceReads = allReads))
        for (read in allReads) assertEquals(missing,status(empty,read.featureId))
    }
    @Test fun independentReadEvidenceDoesNotCrossDomains() {
        for (read in allReads) {
            val input = serial.copy(workspaceReads = setOf(read))
            for (other in allReads - read) assertEquals(missing,status(input,other.featureId))
        }
    }
    @Test fun completeEvidenceFixtureLeavesThirteenWithoutSources() {
        val input = serial.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true,
            healthInitialized = true, freshComponents = 1, reportsLoaded = true, reportGenerated = true,
            sessionObserved = true, learningCount = 1, offlineCheck = OfflineArchiveCheck.EMPTY,
            registeredEngines = 6, workspaceReads = allReads)
        val report = audit(input)
        assertEquals(13, report.stubViolationCount)
        assertFalse(report.isReleaseReady)
    }

    private fun local(evidence: LocalSupportEvidence) = empty.copy(support=evidence)
    private fun topology(vararg usb: UsbDeviceObservation) = runBlocking {
        HardwareTopologyEngine().update(usb.toList(), emptyList(), CentralSessionSnapshot(),
            SystemHealthSnapshot(emptyMap(),0,0,0,0,0,0,0,0,false,null,now))
    }
    @Test fun unknownSupportEvidenceLeavesAllFourUnverified() {
        for (id in listOf("offline-help","dependency-manager","topology","otg-storage"))
            assertEquals(missing,status(empty,id))
    }
    @Test fun rejectImpossibleSupportCounts() {
        assertTrue(runCatching { LocalSupportEvidence(toolsPresent=3) }.isFailure)
        assertTrue(runCatching { LocalSupportEvidence(usbNodes=-1) }.isFailure)
        assertTrue(runCatching { LocalSupportEvidence(mountedRemovable=-1) }.isFailure)
        assertTrue(runCatching { LocalSupportEvidence(helpTopics=-1) }.isFailure)
    }
    @Test fun helpIndexReportsAvailableTopics() {
        val topics = OperationsSupportEngine().searchHelpTopics("")
        assertTrue(topics.isNotEmpty())
        assertEquals(ready,status(local(LocalSupportEvidence(helpTopics=topics.size)),"offline-help"))
    }
    @Test fun helpSearchIncludesSafetyWarningsAndBridgeLimitations() {
        val topics = OperationsSupportEngine().searchHelpTopics("CP210x")
        assertTrue(topics.any { it.topicId=="cp210x" && it.safetyWarning.isNotBlank() })
        assertTrue(OperationsSupportEngine().searchHelpTopics("no-such-topic-4921").isEmpty())
    }
    @Test fun emptyHelpIndexDoesNotClaimReadiness() {
        assertEquals(degraded,status(local(LocalSupportEvidence(helpTopics=0)),"offline-help"))
    }
    @Test fun onlyBundledToolNamesAreChecked() = runBlocking {
        val calls = mutableListOf<String>()
        val result = bundledToolInventory(OperationsSupportEngine()) { calls.add(it); it=="adb" }
        assertEquals(listOf("adb","fastboot"),calls)
        assertEquals(DependencyAvailability.BUILTIN_READY,result.first().availability)
        assertEquals(DependencyAvailability.MISSING_OPTIONAL,result.last().availability)
    }
    @Test fun toolPresenceIsNotChecksumVerification() = runBlocking {
        val result = bundledToolInventory(OperationsSupportEngine()) { true }
        assertFalse(result.any { it.availability == DependencyAvailability.AVAILABLE_VERIFIED })
        assertEquals(degraded,status(local(LocalSupportEvidence(toolsPresent=2)),"dependency-manager"))
    }
    @Test fun missingToolsReplacePreviousInventory() = runBlocking {
        val engine = OperationsSupportEngine()
        bundledToolInventory(engine) { true }
        bundledToolInventory(engine) { false }
        assertEquals(2,engine.dependencyStatuses.value.size)
        assertTrue(engine.dependencyStatuses.value.all { it.availability==DependencyAvailability.MISSING_OPTIONAL })
    }
    @Test fun hostAloneDoesNotCountAsUsbHardware() {
        assertEquals(0,observedUsbCount(topology()))
        assertEquals(degraded,status(local(LocalSupportEvidence(usbNodes=0)),"topology"))
    }
    @Test fun bridgeCannotInflatePhysicalInventory() {
        val map = topology(UsbDeviceObservation("bridge",0x10c4,0xea60))
        assertEquals(1,observedUsbCount(map))
        assertEquals(0,map.verifiedTargetCount)
        assertTrue(map.nodes.any { it.role==TopologyNodeRole.USB_UART_BRIDGE })
    }
    @Test fun identicalProductIdsCanBeDistinctAttachments() {
        val map = topology(UsbDeviceObservation("left",1,2),UsbDeviceObservation("right",1,2))
        assertEquals(2,observedUsbCount(map))
    }
    @Test fun usbMapDoesNotVerifyDataTransfer() {
        val input = local(LocalSupportEvidence(usbNodes=1))
        assertEquals(ready,status(input,"topology"))
        assertEquals(missing,status(input,"usb-bulk-control"))
    }
    @Test fun volumeCountExcludesInternalAndUnmountedStorage() {
        assertEquals(2,mountedRemovableCount(listOf(false to "mounted",true to "mounted",
            true to "mounted_ro",true to "unmounted", true to "removed")))
    }
    @Test fun removableVolumesDoNotGrantStorageAccess() {
        val input = serial.copy(support=LocalSupportEvidence(mountedRemovable=1))
        assertEquals(degraded,status(input,"otg-storage"))
        assertEquals(missing,status(input,"workspace-write"))
    }
    @Test fun localSupportDoesNotClaimHardwareReadiness() {
        val input = local(LocalSupportEvidence(5,2,1,1))
        val report = audit(input)
        assertEquals(31,report.stubViolationCount)
        assertEquals(2,report.wiredCount)
        assertFalse(report.isReleaseReady)
    }
    @Test fun supportInventoryRetainsNineMissingEvidenceSources() {
        val input = serial.copy(visited = ProfessionalDestination.values().toSet(), toolsBound = true,
            healthInitialized = true, freshComponents = 1, reportsLoaded = true, reportGenerated = true,
            sessionObserved = true, learningCount = 1, offlineCheck = OfflineArchiveCheck.EMPTY,
            registeredEngines = 6, workspaceReads = allReads, support=LocalSupportEvidence(5,2,1,1))
        assertEquals(9,audit(input).stubViolationCount)
    }

    private val host = GuidanceSnapshot("3.0")
    private val saved = host.capture(false, 10L)
    private fun variant(scope: SnapshotScope = saved.scope, version: String = saved.firmwareVersion,
        target: String = saved.targetIdentity, generation: Long = 0L,
        entries: Map<String,String> = saved.entries) =
        ConfigurationSnapshotRecord.create(saved.snapshotId, scope, target, version, saved.sessionId,
            generation, saved.capturedEpochMs, entries, saved.limitations)

    @Test fun guidanceCaptureIsMinimal() {
        assertEquals(SnapshotScope.WORKSPACE_PREFERENCES,saved.scope)
        assertEquals(mapOf("guided-mode" to "false"),saved.entries)
        assertTrue(saved.verifyChecksum())
    }
    @Test fun guidanceRetainsExplicitOff() { assertEquals(false,host.read(saved)) }
    @Test fun guidanceDetectsChange() { assertEquals(true,host.changed(saved,true)) }
    @Test fun guidanceMatchesLiveValue() { assertEquals(false,host.changed(saved,false)) }
    @Test fun guidanceRejectsAnotherHost() { assertNull(GuidanceSnapshot("3.0").read(saved)) }
    @Test fun guidanceRejectsDeviceScope() { assertNull(host.read(variant(scope=SnapshotScope.DEVICE_CONFIGURATION))) }
    @Test fun guidanceRejectsDifferentBuild() { assertNull(host.read(variant(version="2.6"))) }
    @Test fun guidanceRejectsForeignTarget() { assertNull(host.read(variant(target="usb"))) }
    @Test fun guidanceRejectsUnexpectedGeneration() { assertNull(host.read(variant(generation=1L))) }
    @Test fun guidanceRejectsExtraSettings() {
        assertNull(host.read(variant(entries=saved.entries + ("other" to "true"))))
    }
    @Test fun guidanceRejectsMalformedValue() {
        assertNull(host.read(variant(entries=mapOf("guided-mode" to "1"))))
    }
    @Test fun guidanceRejectsTampering() {
        val corrupt = ConfigurationSnapshotRecord(saved.snapshotId,saved.scope,saved.targetIdentity,
            saved.firmwareVersion,saved.sessionId,0L,10L,mapOf("guided-mode" to "true"),
            saved.canonicalSha256,saved.limitations)
        assertNull(host.changed(corrupt,false))
        assertNull(host.restoreValue(corrupt,false,false))
    }
    @Test fun guidanceBlocksBusyOrUnavailableRestore() {
        assertNull(host.restoreValue(saved,true,true))
        assertNull(host.restoreValue(saved,null,false))
    }
    @Test fun guidanceOnlyRestoresDifferences() {
        assertNull(host.restoreValue(saved,false,false))
        assertEquals(false,host.restoreValue(saved,true,false))
        assertEquals(true,host.restoreValue(host.capture(true,11L),false,false))
    }
    @Test fun guidanceDoesNotCertifyHardwareRollback() {
        val input = serial.copy(guidanceSnapshotVerified=true)
        assertEquals(degraded,status(input,"configuration-snapshots"))
        assertEquals(missing,status(input,"rollback"))
        assertEquals(missing,status(input,"workspace-write"))
    }
    @Test fun guidanceSnapshotPreservesSessionGate() {
        assertEquals(missing,status(empty,"configuration-snapshots"))
        assertEquals(FeatureWiringStatus.WIRED_GATED_BY_SESSION_OR_WRITEGATE,
            status(empty.copy(guidanceSnapshotVerified=true),"configuration-snapshots"))
    }

    private fun sample(bytes: ByteArray = "OK\r\n".toByteArray(), source: String? = "s",
        state: CentralSessionSnapshot = connected, link: TransportOwnerObservation = owner) =
        runBlocking { PassiveRxSample.analyze(source,state,link,bytes) }
    @Test fun passiveBlePatternIsOnlyACandidate() {
        val rx = checkNotNull(sample())
        assertEquals(FrameEncodingFormat.AT_COMMAND_SET,rx.format)
        assertEquals(ProtocolVerificationStatus.CANDIDATE_PATTERN_MATCHED,rx.status)
        assertEquals(4,rx.size)
        assertTrue(rx.current(connected,owner))
    }
    @Test fun passiveUsbSerialSupported() {
        val rx = sample(state=connected.copy(transportType="USB_SERIAL"),link=owner.copy(transportType="USB_SERIAL"))
        assertEquals("USB_SERIAL",rx?.transport)
    }
    @Test fun passiveLabelWithholdsPayload() {
        val bytes = "private_identifier=12345678".toByteArray()
        val original = bytes.copyOf()
        val rx = checkNotNull(sample(bytes))
        assertFalse(rx.label.contains("private_identifier"))
        assertFalse(rx.label.contains("12345678"))
        assertArrayEquals(original,bytes)
    }
    @Test fun passiveNoSourceRejected() { assertNull(sample(source=null)) }
    @Test fun passiveOldCallbackRejected() { assertNull(sample(source="old")) }
    @Test fun passiveEmptyRejected() { assertNull(sample(ByteArray(0))) }
    @Test fun passiveOversizeRejected() { assertNull(sample(ByteArray(16385))) }
    @Test fun passiveBinaryAtLimitAccepted() { assertEquals(16384,sample(ByteArray(16384))?.size) }
    @Test fun passiveRequiresReadyTransport() { assertNull(sample(link=owner.copy(transportReady=false))) }
    @Test fun passiveNoSamplingDuringWrite() { assertNull(sample(link=owner.copy(activeWriteId="tx"))) }
    @Test fun passiveNoSamplingAfterUncertainWrite() { assertNull(sample(link=owner.copy(uncertainWriteId="tx"))) }
    @Test fun passiveInvalidatedOnRevision() { assertFalse(checkNotNull(sample()).current(connected,owner.copy(revision=2L))) }
    @Test fun passiveInvalidatedOnGeneration() { assertFalse(checkNotNull(sample()).current(connected.copy(generation=1L),owner)) }
    @Test fun passiveInvalidatedOnReplacement() {
        assertFalse(checkNotNull(sample()).current(connected.copy(ownerBindingId="new"),owner.copy(bindingId="new")))
    }
    @Test fun passiveSampleCannotCertifyProtocol() {
        val input = serial.copy(rxSample=checkNotNull(sample()))
        assertEquals(degraded,status(input,"protocol-intelligence"))
        assertEquals(missing,status(input,"workspace-write"))
    }
    @Test fun passiveAuditSuppressesUnsafeEvidence() {
        val input = serial.copy(rxSample=checkNotNull(sample()))
        for (blocked in listOf(input.copy(deliveryUncertain=true),input.copy(writePending=true),
            input.copy(serialConnected=false))) assertEquals(missing,status(blocked,"protocol-intelligence"))
    }

    private val sid = java.util.UUID(1L,2L)
    private val link = owner.copy(sessionId=sid.toString())
    private val state = connected.copy(sessionId=sid.toString())
    private val operation = IntelligenceOperation(
        IntelligenceControlSpec("read","Private label","Read data",IntelligenceControlKind.BUTTON,
            IntelligenceEffect.READ_ONLY),IntelligenceTransport.BLE,
        listOf(IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,"test response",
            java.time.Instant.EPOCH,sid,responseSha256=digest)),needsRevalidation=false)
    private val savedControls = DeviceIntelligenceRecord("unit",null,
        HardwareIntelligenceProfile(null,null,IntelligenceTarget("unit",null,null,IntelligenceConfidence.Unknown),
            null,null),listOf(operation),java.time.Instant.EPOCH)
    private fun inventory(data: DeviceIntelligenceRecord? = savedControls,
        ids: Set<String> = setOf("read"), live: TransportOwnerObservation = link,
        binding: String = "b", session: String = sid.toString()) = runBlocking {
        ControlInventory.inspect(binding,session,state,live,data,ids)
    }
    @Test fun inventoryReportsMatchedOperation() {
        val result = checkNotNull(inventory())
        assertEquals(1,result.total)
        assertEquals(1,result.verifiedHere)
        assertEquals(1,result.listed)
        assertTrue(result.current(state,link))
    }
    @Test fun inventoryWithoutRecordIsUnknown() { assertNull(inventory(null)) }
    @Test fun inventoryEmptyProfileIsUnknown() { assertNull(inventory(savedControls.copy(operations=emptyList()))) }
    @Test fun inventoryRejectsOtherAttachment() { assertNull(inventory(binding="new")) }
    @Test fun inventoryRejectsOtherSession() { assertNull(inventory(session="new")) }
    @Test fun inventoryRejectsPendingWrite() { assertNull(inventory(live=link.copy(activeWriteId="writing"))) }
    @Test fun inventoryRejectsUncertainWrite() { assertNull(inventory(live=link.copy(uncertainWriteId="lost"))) }
    @Test fun inventoryIgnoresUnrelatedRegistryIds() {
        val result=checkNotNull(inventory(ids=setOf("other")))
        assertEquals(1,result.verifiedHere)
        assertEquals(0,result.listed)
    }
    @Test fun inventoryRequiresRevalidation() {
        val op=operation.copy(needsRevalidation=true)
        val result=checkNotNull(inventory(savedControls.copy(operations=listOf(op))))
        assertEquals(0,result.verifiedHere)
        assertEquals(0,result.listed)
    }
    @Test fun inventoryRejectsOtherTransportEvidence() {
        val op=operation.copy(transport=IntelligenceTransport.USB_SERIAL)
        assertEquals(0,inventory(savedControls.copy(operations=listOf(op)))?.listed)
    }
    @Test fun inventoryRejectsOtherSessionEvidence() {
        val op=operation.copy(evidence=listOf(operation.evidence.single().copy(sessionId=java.util.UUID(1L,3L))))
        assertEquals(0,inventory(savedControls.copy(operations=listOf(op)))?.verifiedHere)
    }
    @Test fun inventoryRejectsDifferentFirmware() {
        assertEquals(0,inventory(savedControls.copy(firmwareSha256=digest))?.listed)
    }
    @Test fun inventoryRejectsStaleRuntimeIdentity() {
        val old=VerifiedRuntimeIdentity("unit","v1",digest,java.time.Instant.EPOCH,java.util.UUID(1L,3L))
        assertEquals(0,inventory(savedControls.copy(runtimeIdentity=old))?.verifiedHere)
    }
    @Test fun inventoryExpiresWithSessionOrOwnerChange() {
        val result=checkNotNull(inventory())
        assertFalse(result.current(state.copy(generation=1L),link))
        assertFalse(result.current(state,link.copy(revision=2L)))
    }
    @Test fun inventorySummaryOmitsIdentifyingDetails() {
        val summary=checkNotNull(inventory()).summary
        for(value in listOf("Private label",sid.toString(),digest,"target")) assertFalse(summary.contains(value))
    }
    @Test fun inventoryNeverCertifiesWriteAccess() {
        val input=serial.copy(inventory=checkNotNull(inventory()))
        assertEquals(degraded,status(input,"dynamic-controls"))
        assertEquals(missing,status(input,"dynamic-control-write"))
        assertEquals(missing,status(input.copy(writePending=true),"dynamic-controls"))
    }

    private fun markerFile() = java.io.File(folder.root,"foreground.bin")
    @Test fun foregroundFirstLaunchHasNoHistory() {
        val result=ForegroundTracker().start(Any(),markerFile())
        assertEquals(PriorForeground.ABSENT,result.prior)
        assertTrue(result.persisted)
    }
    @Test fun foregroundNormalStopRecorded() {
        val tracker=ForegroundTracker()
        tracker.start(this,markerFile())
        assertTrue(tracker.stop(this))
        assertEquals(PriorForeground.ENDED,ForegroundTracker().start(Any(),markerFile()).prior)
    }
    @Test fun foregroundInterruptionHasUnknownCause() {
        ForegroundTracker().start(Any(),markerFile())
        val result=ForegroundTracker().start(Any(),markerFile())
        assertEquals(PriorForeground.INTERRUPTED,result.prior)
        assertTrue(result.message.contains("Cause unknown"))
    }
    @Test fun foregroundRepeatedStartKeepsMarker() {
        val tracker=ForegroundTracker()
        tracker.start(this,markerFile())
        val bytes=markerFile().readBytes()
        tracker.start(this,markerFile())
        assertArrayEquals(bytes,markerFile().readBytes())
        assertTrue(tracker.stop(this))
    }
    @Test fun foregroundOverlappingActivitiesKeepSessionOpen() {
        val tracker=ForegroundTracker()
        tracker.start(this,markerFile())
        tracker.start(Any(),markerFile())
        assertFalse(tracker.stop(this))
        assertEquals(PriorForeground.INTERRUPTED,ForegroundTracker().start(Any(),markerFile()).prior)
    }
    @Test fun foregroundFinalOwnerClosesMarker() {
        val tracker=ForegroundTracker()
        val other=Any()
        tracker.start(this,markerFile())
        tracker.start(other,markerFile())
        tracker.stop(other)
        assertTrue(tracker.stop(this))
        assertFalse(tracker.stop(this))
        assertEquals(PriorForeground.ENDED,ForegroundTracker().start(Any(),markerFile()).prior)
    }
    @Test fun foregroundUnknownOwnerCannotCloseSession() {
        val tracker=ForegroundTracker()
        tracker.start(this,markerFile())
        assertFalse(tracker.stop(Any()))
        assertEquals(PriorForeground.INTERRUPTED,ForegroundTracker().start(Any(),markerFile()).prior)
    }
    @Test fun foregroundRecreationRetainsInitialWarning() {
        ForegroundTracker().start(Any(),markerFile())
        val tracker=ForegroundTracker()
        tracker.start(this,markerFile())
        tracker.stop(this)
        assertEquals(PriorForeground.INTERRUPTED,tracker.start(Any(),markerFile()).prior)
    }
    @Test fun foregroundCorruptionDoesNotExposeContent() {
        markerFile().writeText("sensitive-marker")
        val result=ForegroundTracker().start(this,markerFile())
        assertEquals(PriorForeground.UNKNOWN,result.prior)
        assertFalse(result.message.contains("sensitive-marker"))
    }
    @Test fun foregroundOversizeIsUnknown() {
        markerFile().writeBytes(ByteArray(4097))
        assertEquals(PriorForeground.UNKNOWN,ForegroundTracker().start(this,markerFile()).prior)
    }
    @Test fun foregroundMissingPathIsUnavailable() {
        val tracker=ForegroundTracker()
        assertFalse(tracker.start(this,null).persisted)
        assertTrue(tracker.stop(this))
    }
    @Test fun foregroundBlockedDirectoryIsUnavailable() {
        val blocked=java.io.File(folder.newFile(),"marker")
        assertFalse(ForegroundTracker().start(this,blocked).persisted)
    }
    @Test fun foregroundRecoveredStorageKeepsHistoryUnknown() {
        val tracker=ForegroundTracker()
        tracker.start(this,null)
        tracker.stop(this)
        val result=tracker.start(this,markerFile())
        assertTrue(result.persisted)
        assertEquals(PriorForeground.UNKNOWN,result.prior)
    }
    @Test fun foregroundAuditRequiresActualObservation() {
        assertEquals(missing,status(empty,"crash-sentinel"))
        val input=empty.copy(foreground=ForegroundTracker().start(this,markerFile()))
        assertEquals(ready,status(input,"crash-sentinel"))
        assertEquals(missing,status(input,"safe-recovery"))
    }
    @Test fun foregroundStorageFailureDegradesAudit() {
        val input=empty.copy(foreground=ForegroundTracker().start(this,null))
        assertEquals(degraded,status(input,"crash-sentinel"))
    }
    @Test fun foregroundUnreadableHistoryDegradesAudit() {
        markerFile().writeBytes(byteArrayOf(1))
        val input=empty.copy(foreground=ForegroundTracker().start(this,markerFile()))
        assertEquals(degraded,status(input,"crash-sentinel"))
    }

    private fun hints(vararg ids:String) = runBlocking { UsbHintPack.inspect(ids.toList(),true) }
    @Test fun usbHintChecksumPinned() {
        assertTrue(UsbHintPack.manifest().verifyChecksum())
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED,hints().status)
    }
    @Test fun usbHintsContainNoActions() {
        val pack=UsbHintPack.manifest()
        assertFalse(pack.grantsSecurityBypass)
        assertTrue(pack.controlBlueprints.isEmpty() && pack.protocolRules.isEmpty())
        assertTrue(pack.deviceProfiles.all { it.capabilities.isEmpty() && it.candidateBaudRates.isEmpty() &&
            it.defaultCandidateFraming==null })
    }
    @Test fun usbHintsRejectChangedContents() {
        val pack=UsbHintPack.manifest()
        val changed=ExtensionPackManifest(pack.packId,pack.displayName,pack.version,pack.schemaVersion,
            pack.deviceProfiles.drop(1),emptyList(),emptyList(),pack.canonicalSha256)
        val engine=HardwareCompatibilityExtensionEngine()
        assertEquals(ExtensionPackStatus.REJECTED_CHECKSUM_INVALID,runBlocking{engine.registerExtensionPack(changed)})
        assertTrue(engine.snapshot.value.candidateProfiles.isEmpty())
    }
    @Test fun usbHintsDoNotInventAttachedDevices() {
        val report=hints()
        assertEquals(3,report.profiles)
        assertTrue(report.rows.isEmpty())
    }
    @Test fun usbBridgeNeverInfersThermostat() {
        assertEquals("CP210x USB-to-UART bridge",hints("10C4:EA60").rows.single().family)
    }
    @Test fun usbHintFelCandidate() { assertEquals("Allwinner FEL",hints("1f3a:efe8").rows.single().family) }
    @Test fun usbHintAmlogicCandidate() { assertEquals("Amlogic USB",hints("1B8E:C003").rows.single().family) }
    @Test fun usbHintRequiresExactPair() {
        assertTrue(hints("10C4:EA61","10C5:EA60").rows.all{it.family==null})
    }
    @Test fun usbHintKeepsIdenticalAdaptersSeparate() {
        assertEquals(2,hints("10c4:ea60","10C4:EA60").rows.size)
    }
    @Test fun usbHintKeysPreservePadding() { assertEquals("000A:00F1",UsbHintPack.key(10,241)) }
    @Test fun usbHintRejectsInvalidNumbers() {
        assertTrue(runCatching{UsbHintPack.key(-1,0)}.isFailure)
        assertTrue(runCatching{UsbHintPack.key(0,65536)}.isFailure)
    }
    @Test fun usbHintRejectsExtraText() { assertTrue(runCatching{hints("10C4:EA60 extra")}.isFailure) }
    @Test fun usbHintDisabledWithholdsMatches() {
        val report=runBlocking{UsbHintPack.inspect(listOf("10C4:EA60"),false)}
        assertEquals(ExtensionPackStatus.DISABLED_BY_USER,report.status)
        assertTrue(report.rows.isEmpty())
        assertEquals(0,report.profiles)
    }
    @Test fun usbPackAuditRequiresObservation() {
        assertEquals(missing,status(empty,"extension-packs"))
        val input=empty.copy(usbHintStatus=hints().status)
        assertEquals(ready,status(input,"extension-packs"))
        assertEquals(missing,status(input,"dynamic-control-write"))
        assertEquals(missing,status(input,"protocol-intelligence"))
    }
    @Test fun usbPackDisabledAuditIsDegraded() {
        assertEquals(degraded,status(empty.copy(usbHintStatus=ExtensionPackStatus.DISABLED_BY_USER),"extension-packs"))
    }
    @Test fun usbPackRejectedAuditIsDegraded() {
        for(reason in ExtensionPackStatus.values().filter{it.name.startsWith("REJECTED")})
            assertEquals(degraded,status(empty.copy(usbHintStatus=reason),"extension-packs"))
    }

    private val fault = HardwareIncident("case","key",IncidentCategory.USB_DETECTION_OR_PERMISSION_FAILURE,
        MonitoredComponentId.USB_DETECTION,"s",1L,1L,1,IncidentSeverity.WARNING,"USB",null,
        emptyList(),"Open",IncidentResolutionState.OPEN,"Inspect",listOf(1L))
    private fun blocked(item:HardwareIncident=fault, history:RecoverySnapshot=RecoverySnapshot()) =
        recheckBlock(item,connected,owner,history,100L)
    private val deferred = RecoveryAttemptRecord("private-id",RecoveryActionType.REFRESH_DETECTION_AND_PERMISSIONS,
        RecoveryOutcome.DEFERRED_COOLDOWN,1,1L,2L,100L,false,"private details")
    @Test fun recheckAcceptsCurrentOpenIncident() { assertNull(blocked()) }
    @Test fun recheckRejectsForeignSession() { assertNotNull(blocked(fault.copy(sessionId="old"))) }
    @Test fun recheckLeavesResolvedClosed() { assertNotNull(blocked(fault.copy(resolutionState=IncidentResolutionState.RESOLVED))) }
    @Test fun recheckHonorsManualEscalation() {
        assertNotNull(blocked(fault.copy(resolutionState=IncidentResolutionState.ESCALATED_MANUAL)))
        assertNotNull(blocked(history=RecoverySnapshot(manualEscalationIncidentIds=setOf("case"))))
    }
    @Test fun recheckEnforcesCooldownBoundary() {
        assertNotNull(blocked(history=RecoverySnapshot(nextEligibleEpochMs=mapOf("case" to 101L))))
        assertNull(blocked(history=RecoverySnapshot(nextEligibleEpochMs=mapOf("case" to 100L))))
    }
    @Test fun recheckBlocksArmedOwner() { assertFalse(recheckSafe(connected,owner.copy(gateArmed=true))) }
    @Test fun recheckBlocksActiveOwnerWrite() { assertFalse(recheckSafe(connected,owner.copy(activeWriteId="tx"))) }
    @Test fun recheckBlocksUncertainOwnerWrite() { assertFalse(recheckSafe(connected,owner.copy(uncertainWriteId="tx"))) }
    @Test fun recheckBlocksArmedController() {
        assertFalse(recheckSafe(connected.copy(authorizationState=CentralAuthorizationState.ARMED),owner))
    }
    @Test fun recheckBlocksActiveControllerOperation() {
        assertFalse(recheckSafe(connected.copy(isOperationInFlight=true),owner))
    }
    @Test fun recheckBlocksUncertainControllerDelivery() {
        assertFalse(recheckSafe(connected.copy(uncertainInFlightOperationId="tx"),owner))
    }
    @Test fun recheckSummaryExcludesPrivateFields() {
        assertFalse(deferred.checkMessage().contains("private"))
        assertTrue(deferred.checkMessage().contains("unverified"))
    }
    @Test fun recheckAuditIgnoresBlockedAttempts() {
        assertEquals(missing,status(empty.copy(lastRecheck=deferred.copy(attemptNumber=0)),"safe-recovery"))
        assertEquals(missing,status(empty.copy(lastRecheck=deferred.copy(outcome=RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE)),"safe-recovery"))
    }
    @Test fun recheckAuditIsPartialOnly() {
        val input=empty.copy(lastRecheck=deferred)
        assertEquals(degraded,status(input,"safe-recovery"))
        assertEquals(missing,status(input,"rollback"))
    }
    @Test fun recheckDoesNotReopenManualOrResolvedIncidents() = runBlocking {
        val engine=IncidentDetectionEngine()
        try {
            engine.reportIncident(fault.category,fault.componentId,fault.severity,"USB")
            val id=engine.snapshot.value.incidents.single().incidentId
            engine.escalateManual(id,"Manual review")
            engine.finishUnverifiedCheck(id)
            assertEquals(IncidentResolutionState.ESCALATED_MANUAL,engine.snapshot.value.incidents.single().resolutionState)
            engine.resolveIncident(id,"Fresh evidence")
            engine.finishUnverifiedCheck(id)
            assertEquals(IncidentResolutionState.RESOLVED,engine.snapshot.value.incidents.single().resolutionState)
        } finally { engine.shutdown() }
    }
    @Test fun unverifiedRefreshReturnsToOpenWithoutRetrying() = runBlocking {
        val engine=IncidentDetectionEngine()
        val action=RecoveryActionType.REFRESH_DETECTION_AND_PERMISSIONS
        var checks=0
        val adapter=object:SafeRecoveryAdapter {
            override suspend fun performInternalMaintenance(action:RecoveryActionType):Boolean { checks++; return true }
            override suspend fun verifyFreshHealth()=false
        }
        val supervisor=RecoverySupervisor(engine,{null},mapOf(action to adapter),clock={100L})
        try {
            engine.reportIncident(fault.category,fault.componentId,fault.severity,"USB")
            val id=engine.snapshot.value.incidents.single().incidentId
            assertEquals(RecoveryOutcome.DEFERRED_COOLDOWN,supervisor.recover(id,action).outcome)
            engine.finishUnverifiedCheck(id)
            assertEquals(IncidentResolutionState.OPEN,engine.snapshot.value.incidents.single().resolutionState)
            assertEquals(RecoveryOutcome.DEFERRED_COOLDOWN,supervisor.recover(id,action).outcome)
            assertEquals(1,checks)
        } finally { supervisor.shutdown(); engine.shutdown() }
    }

    private val fixtureToolBytes = "bundled binary fixture".toByteArray(Charsets.UTF_8)
    private val fixtureDigest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(fixtureToolBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun manifest(text: String) = parseBundledToolManifest(text.byteInputStream(Charsets.US_ASCII))

    @Test fun bundledManifestAcceptsOnlyTwoKnownEntries() {
        val result = manifest("adb $fixtureDigest\nfastboot $fixtureDigest\n")
        assertEquals(mapOf("adb" to fixtureDigest, "fastboot" to fixtureDigest), result)
    }
    @Test fun bundledManifestRejectsDuplicateTool() {
        assertNull(manifest("adb $fixtureDigest\nadb $fixtureDigest\n"))
    }
    @Test fun bundledManifestRejectsUnexpectedToolOrInvalidDigest() {
        assertNull(manifest("adb $fixtureDigest\nother $fixtureDigest\n"))
        assertNull(manifest("adb bad\nfastboot $fixtureDigest\n"))
    }
    @Test fun bundledManifestRejectsMissingAndOversizedContents() {
        assertNull(manifest("adb $fixtureDigest\n"))
        assertNull(manifest("x".repeat(257)))
    }
    @Test fun bundledToolMatchingBytesAreVerified() {
        assertEquals(BundledToolIntegrity.VERIFIED,
            checkBundledToolIntegrity(true,fixtureDigest){fixtureToolBytes.inputStream()})
    }
    @Test fun bundledToolChangedBytesReportMismatch() {
        assertEquals(BundledToolIntegrity.MISMATCH,
            checkBundledToolIntegrity(true,fixtureDigest){"different".byteInputStream()})
    }
    @Test fun missingToolNeverOpensFile() {
        assertEquals(BundledToolIntegrity.NOT_PRESENT,
            checkBundledToolIntegrity(false,fixtureDigest){throw AssertionError("unexpected read")})
    }
    @Test fun missingManifestNeverOpensFile() {
        assertEquals(BundledToolIntegrity.MANIFEST_UNAVAILABLE,
            checkBundledToolIntegrity(true,null){throw AssertionError("unexpected read")})
    }
    @Test fun unreadableAndEmptyToolRemainUnverified() {
        assertEquals(BundledToolIntegrity.UNREADABLE,
            checkBundledToolIntegrity(true,fixtureDigest){throw java.io.IOException("fixture")})
        assertEquals(BundledToolIntegrity.UNREADABLE,
            checkBundledToolIntegrity(true,fixtureDigest){byteArrayOf().inputStream()})
    }
    @Test fun verifiedToolCountsCannotExceedPresence() {
        assertTrue(runCatching { LocalSupportEvidence(toolsPresent=1,toolsVerified=2) }.isFailure)
        assertTrue(runCatching { LocalSupportEvidence(toolsVerified=1) }.isFailure)
    }
    @Test fun matchingToolBytesDoNotCertifyDeviceAccess() {
        val report = audit(local(LocalSupportEvidence(toolsPresent=2,toolsVerified=2)))
        val entry = report.entries.single { it.featureId=="dependency-manager" }
        assertEquals(degraded, entry.wiringStatus)
        assertTrue(entry.evidenceSummary.contains("2 matched the packaged checksum manifest"))
        assertEquals(missing, report.entries.single { it.featureId=="adb-fastboot" }.wiringStatus)
    }
}
