package com.tabletdiag

import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Layer over the existing transport owner; never creates an independent write authorization. */
class StudioBox26Coordinator(
    private val transport: StudioBox25Coordinator,
    storageRoot: File
): AutoCloseable {
    val hardwareDiscovery = AutomaticHardwareDiscoveryEngine()
    val firmwareIntelligence = FirmwareIntelligenceEngine()
    val commandLearning = AdaptiveCommandLearningEngine()
    val responseDecoder = AutomaticResponseDecoder()
    private val database = DeviceIntelligenceDatabase(storageRoot)
    private data class Attachment(val binding: StudioBox25Coordinator.LiveBinding,
        val cancelled: AtomicBoolean = AtomicBoolean(false))
    private var attachment: Attachment? = null
    private var saved: DeviceIntelligenceDatabase.Snapshot? = null

    private val registry = VerifiedOperationRegistry(transport) { saved?.record }
    private var target: CommandTargetBinding? = null
    private data class Pending(val resolved: VerifiedOperationRegistry.Resolved,
        val target: CommandTargetBinding, val token: String)
    private var pending: Pending? = null

    private fun clearOperations() {
        registry.clear()
        target = null
        pending = null
    }

    enum class HardwareVerificationResult { VERIFIED, REJECTED, HARDWARE_UNAVAILABLE }

    /** Device-specific semantic verifier, not a transport or response generator.
     * Implementations must independently establish firmware identity and validate
     * the actual response for the exact read-only request. */
    internal interface TrustedHardwareVerifier {
        fun supports(identity: DeviceIdentity, profile: HardwareIntelligenceProfile): Boolean
        fun verify(identity: DeviceIdentity, profile: HardwareIntelligenceProfile,
            payload: ByteArray, response: ByteArray): DeviceIntelligenceDatabase.Snapshot?
    }

    /** Concrete transport evidence validator. Only the coordinator can invoke it
     * with the result of its own guarded exchange. Transport evidence is not
     * device-specific semantic or firmware verification. */
    private inner class TransportEvidenceVerifier(
        private val binding: StudioBox25Coordinator.LiveBinding,
        private val manager: SerialConsoleManager,
        private val liveTarget: CommandTargetBinding
    ) {
        fun validate(profile: HardwareIntelligenceProfile, payload: ByteArray,
            result: SerialConsoleManager.ExchangeResult): String {
            check(transport.currentBinding(binding) &&
                transport.serialManager(binding) === manager &&
                liveTarget.connectionSession == binding.scope.sessionId &&
                liveTarget.deviceFolder == binding.scope.identity.folderName &&
                manager.intelligenceProfile() == profile)
            when (binding.transport) {
                StudioBox25Coordinator.Transport.USB_SERIAL -> {
                    check(liveTarget.transport == DiscoveryTransport.USB_SERIAL &&
                        IntelligenceTransport.USB_SERIAL in profile.transportCandidates)
                    profile.framing.framing?.validate()
                }
                StudioBox25Coordinator.Transport.BLE -> check(
                    liveTarget.transport == DiscoveryTransport.BLE_UART &&
                        IntelligenceTransport.BLE in profile.transportCandidates)
                else -> error("Unsupported verification transport")
            }
            check(result.txSucceeded && !result.deliveryUncertain &&
                result.txBytes == payload.size && result.rx.size in 1..65536 &&
                result.end in setOf(SerialConsoleManager.ResponseEnd.IDLE,
                    SerialConsoleManager.ResponseEnd.DELIMITER))
            return java.security.MessageDigest.getInstance("SHA-256").digest(result.rx)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }

    private val protocolValidator = ProtocolResponseValidator()
    private fun validateRuntimeResponse(query: String, rx: ByteArray, protocol: DiscoveryTransport) =
        protocolValidator.validate(query,rx,protocol)
    private data class IdentityCapture(val binding: StudioBox25Coordinator.LiveBinding,
        val target: CommandTargetBinding, val version: String, val serialFingerprint: String? = null,
        val framingCandidate: SerialFramingCandidate? = null,
        val appliedFraming: SerialBleConnectionEngine.Framing? = null,
        val verifiedFraming: IntelligenceFraming? = null)
    private var identityCapture: IdentityCapture? = null

    /** Each call consumes its own exact-payload confirmation. No automatic follow-up TX. */
    @Synchronized fun verifyRuntimeCommand(liveTarget: CommandTargetBinding, query: String,
        lineEnding: CommandLineEnding, confirmationToken: String,
        cancelled: () -> Boolean = { false }): HardwareVerificationResult {
        val binding = transport.activeBinding() ?: return HardwareVerificationResult.HARDWARE_UNAVAILABLE
        val descriptions = mapOf("Custom CheckVersion" to "Read firmware version",
            "Custom readSN" to "Read serial number", "Custom usbConfigGet" to "Read USB configuration")
        val description = descriptions[query] ?: return HardwareVerificationResult.REJECTED
        return try {
            refresh()
            check(transport.currentBinding(binding) && liveTarget.connectionSession == binding.scope.sessionId &&
                liveTarget.deviceFolder == binding.scope.identity.folderName &&
                transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED)
            val manager = transport.serialManager(binding)
            val profile = checkNotNull(manager.intelligenceProfile())
            val candidate = manager.serialFramingCandidate()
            val applied = manager.activeSerialFraming()
            if (binding.transport == StudioBox25Coordinator.Transport.USB_SERIAL) {
                checkNotNull(applied).validate()
                if (candidate != null) {
                    check(candidate.status == SerialFramingCandidate.Status.CANDIDATE &&
                        candidate.vendorId == profile.vendorId && candidate.productId == profile.productId &&
                        candidate.baudRate == applied.baud && candidate.dataBits == applied.bits &&
                        candidate.stopBits == applied.stops &&
                        candidate.parity == when (applied.parity) {
                            SerialBleConnectionEngine.Parity.NONE -> "N"
                            SerialBleConnectionEngine.Parity.EVEN -> "E"
                            SerialBleConnectionEngine.Parity.ODD -> "O"
                        })
                } else check(profile.framing.confidence == IntelligenceConfidence.Verified &&
                    profile.framing.framing == applied)
            }
            check(liveTarget.transport == when(binding.transport) {
                StudioBox25Coordinator.Transport.USB_SERIAL -> DiscoveryTransport.USB_SERIAL
                StudioBox25Coordinator.Transport.BLE -> DiscoveryTransport.BLE_UART
                else -> error("Unsupported transport")
            })
            if (query == "Custom CheckVersion") {
                clearOperations()
                identityCapture = null
            } else check(identityCapture?.let {
                it.binding === binding && it.target == liveTarget &&
                    it.framingCandidate == candidate && it.appliedFraming == applied
            } == true)
            val payload = CommandPayloadPreview.fromAscii(query,lineEnding).bytes()
            val stop = { cancelled() || !transport.currentBinding(binding) }
            var observation: SerialConsoleManager.IntelligenceObservation? = null
            val exchange = confirmedSerialRequest(liveTarget.authorizationIdentity,payload,
                confirmationToken,cancelled=stop) { observation = it }
            checkNotNull(observation) // Existing manager decoder, no synthetic response.
            val digest = TransportEvidenceVerifier(binding,manager,liveTarget).validate(profile,payload,exchange)
            val match = checkNotNull(validateRuntimeResponse(query,exchange.rx,liveTarget.transport))
            check(match.responseSha256 == digest && !stop() &&
                manager.serialFramingCandidate() == candidate &&
                manager.activeSerialFraming() == applied)
            // Session-local promotion of the applied settings, not the bridge
            // descriptor. Structural evidence is not proof of firmware integrity.
            val verifiedFraming = if (applied != null) {
                identityCapture?.verifiedFraming ?: IntelligenceFraming(applied,
                    IntelligenceConfidence.Verified,
                    listOf(IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,
                        "Live guarded protocol response at applied framing", Instant.now(),
                        binding.scope.sessionId, responseSha256=digest)),
                    listOf("Session-local structural response evidence; firmware integrity not established."))
            } else profile.framing
            val verifiedProfile = profile.copy(framing=verifiedFraming)
            if (query == "Custom CheckVersion") {
                identityCapture = IdentityCapture(binding,liveTarget,checkNotNull(match.value),
                    framingCandidate=candidate, appliedFraming=applied, verifiedFraming=verifiedFraming)
                return HardwareVerificationResult.VERIFIED
            }
            val capture = checkNotNull(identityCapture)
            if (query == "Custom readSN") {
                val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(checkNotNull(match.value).toByteArray(Charsets.US_ASCII))
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                identityCapture = capture.copy(serialFingerprint=fingerprint)
            }
            val identified = checkNotNull(identityCapture)
            val runtime = VerifiedRuntimeIdentity("W960T",identified.version,
                checkNotNull(identified.serialFingerprint),Instant.now(),binding.scope.sessionId)
            val evidence = IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,
                "Guarded W960T structural response",Instant.now(),binding.scope.sessionId,responseSha256=digest)
            val command = DiscoveredCommand(query,listOf("Custom"),emptyList(),description,CommandEffect.READ,
                listOf(CommandEvidence(EvidenceTier.EXECUTION_VERIFIED,"Guarded W960T response",
                    Instant.now(),binding.scope.sessionId,digest)),liveTarget.transport)
            val id = "w960_" + query.substringAfter("Custom ")
            val op = IntelligenceOperation(IntelligenceControlSpec(id,description,description,
                IntelligenceControlKind.BUTTON,IntelligenceEffect.READ_ONLY),
                if(binding.transport == StudioBox25Coordinator.Transport.BLE) IntelligenceTransport.BLE
                else IntelligenceTransport.USB_SERIAL,listOf(evidence),needsRevalidation=false)
            val item = DeviceIntelligenceDatabase.StoredTemplate(DynamicDeviceControlInterface.Selection(id),
                VerifiedOperationRegistry.Template(command,emptyMap(),lineEnding,verifiedProfile.framing.framing,evidence))
            val prior = saved
            val priorRuntime = prior?.record?.runtimeIdentity
            val sameIdentity = priorRuntime != null &&
                priorRuntime.sessionId == runtime.sessionId &&
                priorRuntime.targetModel == runtime.targetModel &&
                priorRuntime.firmwareVersion == runtime.firmwareVersion &&
                priorRuntime.serialOrNodeFingerprint == runtime.serialOrNodeFingerprint &&
                prior?.record?.hardware == verifiedProfile && target == liveTarget
            val retained = if (sameIdentity) prior?.templates.orEmpty().filter {
                it.selection.operationId != id &&
                    it.template.evidence.sessionId == binding.scope.sessionId &&
                    it.template.evidence.firmwareSha256 == null &&
                    it.template.command.effect == CommandEffect.READ
            } else emptyList()
            val retainedIds = retained.map { it.selection.operationId }.toSet()
            val operations = prior?.record?.operations.orEmpty().filter {
                it.control.operationId in retainedIds && it.hasExecutionEvidence
            } + op
            val record = DeviceIntelligenceRecord(binding.scope.identity.folderName,null,verifiedProfile,operations,
                Instant.now(),runtimeIdentity=if(sameIdentity) priorRuntime else runtime)
            check(!stop())
            acceptVerifiedProfile(binding,DeviceIntelligenceDatabase.Snapshot(record,runtime.firmwareVersion,retained + item),liveTarget)
            HardwareVerificationResult.VERIFIED
        } catch (_: Exception) {
            identityCapture = null
            clearOperations()
            HardwareVerificationResult.REJECTED
        }
    }

    /** Passive USB descriptors alone cannot verify command execution. */
    fun hardwareVerificationAvailability(hardware: UsbHardwareManager,
        device: android.hardware.usb.UsbDevice): HardwareVerificationResult {
        val binding = transport.activeBinding() ?: return HardwareVerificationResult.HARDWARE_UNAVAILABLE
        if (!transport.currentBinding(binding) || !hardware.usb.hasPermission(device))
            return HardwareVerificationResult.HARDWARE_UNAVAILABLE
        return HardwareVerificationResult.HARDWARE_UNAVAILABLE
    }

    /** Worker-thread verification through the actual serial manager. Only an
     * individually confirmed, known read-only usage query is permitted here.
     * A semantic verifier cannot substitute its own bytes for the observed RX. */
    internal fun verifyHardwareOperation(verifier: TrustedHardwareVerifier?,
        liveTarget: CommandTargetBinding, selection: DynamicDeviceControlInterface.Selection,
        command: DiscoveredCommand, lineEnding: CommandLineEnding, confirmationToken: String,
        cancelled: () -> Boolean = { false }): HardwareVerificationResult {
        val binding = transport.activeBinding() ?: return HardwareVerificationResult.HARDWARE_UNAVAILABLE
        if (verifier == null || binding.transport !in setOf(
                StudioBox25Coordinator.Transport.USB_SERIAL, StudioBox25Coordinator.Transport.BLE))
            return HardwareVerificationResult.HARDWARE_UNAVAILABLE
        return try {
            val profile = transport.serialManager(binding).intelligenceProfile()
                ?: return HardwareVerificationResult.HARDWARE_UNAVAILABLE
            if (!verifier.supports(binding.scope.identity,profile))
                return HardwareVerificationResult.HARDWARE_UNAVAILABLE
            check(liveTarget.deviceFolder == binding.scope.identity.folderName &&
                liveTarget.connectionSession == binding.scope.sessionId &&
                liveTarget.transport == command.transport &&
                command.transport == if (binding.transport == StudioBox25Coordinator.Transport.BLE)
                    DiscoveryTransport.BLE_UART else DiscoveryTransport.USB_SERIAL)
            check(command.effect == CommandEffect.READ && command.parameters.isEmpty() &&
                command.syntax in setOf("help","?","custom ?"))
            check(transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED)
            val payload = CommandCenterEngine().preview(CommandCenterSelection(command,emptyList(),
                lineEnding=lineEnding)).bytes()
            val stop = { cancelled() || !transport.currentBinding(binding) }
            val result = confirmedSerialRequest(liveTarget.authorizationIdentity,payload,confirmationToken,
                cancelled=stop) {}
            check(!stop() && result.txSucceeded && !result.deliveryUncertain &&
                result.txBytes == payload.size && result.rx.isNotEmpty() &&
                result.end in setOf(SerialConsoleManager.ResponseEnd.IDLE,SerialConsoleManager.ResponseEnd.DELIMITER))
            val digest = TransportEvidenceVerifier(binding,transport.serialManager(binding),liveTarget)
                .validate(profile,payload,result)
            if (binding.transport == StudioBox25Coordinator.Transport.USB_SERIAL)
                check(profile.framing.confidence == IntelligenceConfidence.Verified &&
                    profile.framing.framing != null)
            checkNotNull(validateRuntimeResponse(command.syntax,result.rx,liveTarget.transport))
            val verified = checkNotNull(verifier.verify(binding.scope.identity,profile,payload.copyOf(),result.rx.copyOf()))
            val item = verified.templates.single()
            check(item.selection == selection && item.template.command.copy(evidence=emptyList()) ==
                command.copy(evidence=emptyList()) && item.template.parameters.isEmpty() &&
                item.template.lineEnding == lineEnding && item.template.evidence.responseSha256 == digest)
            check(!stop())
            acceptVerifiedProfile(binding,verified,liveTarget)
            HardwareVerificationResult.VERIFIED
        } catch (_: Exception) {
            if (!transport.currentBinding(binding)) HardwareVerificationResult.HARDWARE_UNAVAILABLE
            else HardwareVerificationResult.REJECTED
        }
    }

    /** Explicitly approved usage probe. A usage listing is evidence of discovery,
     * not proof that any listed operation is safe or executable. No fabricated
     * firmware checksum or execution evidence is produced here. */
    data class LearningResult(
        val outcome: HardwareVerificationResult,
        val observation: SerialConsoleManager.IntelligenceObservation? = null,
        val notice: String
    )

    fun learnCommands(liveTarget: CommandTargetBinding, query: String,
        lineEnding: CommandLineEnding, confirmationToken: String,
        cancelled: () -> Boolean = { false }): LearningResult {
        val binding = transport.activeBinding()
            ?: return LearningResult(HardwareVerificationResult.HARDWARE_UNAVAILABLE,
                notice = "Connect a supported serial device first.")
        val protocol = when (binding.transport) {
            StudioBox25Coordinator.Transport.USB_SERIAL -> DiscoveryTransport.USB_SERIAL
            StudioBox25Coordinator.Transport.BLE -> DiscoveryTransport.BLE_UART
            else -> return LearningResult(HardwareVerificationResult.HARDWARE_UNAVAILABLE,
                notice = "Usage discovery requires a supported serial transport.")
        }
        val stop = { cancelled() || !transport.currentBinding(binding) }
        return try {
            check(!stop() && liveTarget.connectionSession == binding.scope.sessionId &&
                liveTarget.deviceFolder == binding.scope.identity.folderName &&
                liveTarget.transport == protocol)
            check(query in setOf("help", "?", "custom ?"))
            check(transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED)
            val payload = CommandPayloadPreview.fromAscii(query,lineEnding).bytes()
            val manager = transport.serialManager(binding)
            val profile = checkNotNull(manager.intelligenceProfile())
            var observation: SerialConsoleManager.IntelligenceObservation? = null
            val exchange = confirmedSerialRequest(liveTarget.authorizationIdentity,payload,
                confirmationToken,usageQuery=true,sensitivePayload=false,cancelled=stop) {
                observation = it
            }
            check(!stop() && exchange.txSucceeded && !exchange.deliveryUncertain &&
                exchange.txBytes == payload.size && exchange.rx.isNotEmpty() &&
                exchange.end in setOf(SerialConsoleManager.ResponseEnd.IDLE,SerialConsoleManager.ResponseEnd.DELIMITER))
            val digest = TransportEvidenceVerifier(binding,manager,liveTarget).validate(profile,payload,exchange)
            val actual = checkNotNull(observation)
            check(actual.learned.all { it.evidence.sessionId == binding.scope.sessionId &&
                it.evidence.responseSha256 == digest && !it.automaticallyExecutable })
            check(!stop())
            LearningResult(HardwareVerificationResult.VERIFIED,actual,
                "Usage response received. Listed commands remain unverified until independently validated.")
        } catch (_: Exception) {
            LearningResult(if (stop()) HardwareVerificationResult.HARDWARE_UNAVAILABLE
                else HardwareVerificationResult.REJECTED,
                notice = "Discovery did not complete with an authorized, bounded response.")
        }
    }

    /** Historical templates are candidates only, never executable registrations. */
    @Synchronized internal fun restorationCandidates(): List<DeviceIntelligenceDatabase.StoredTemplate> {
        refresh()
        return saved?.templates.orEmpty().toList()
    }

    /** Trusted verifier entry point. The caller must supply fresh execution evidence
     * for the exact selection, observed firmware and live framing. This method
     * performs no probes and never promotes a usage listing or historical evidence. */
    @Synchronized private fun acceptVerifiedProfile(
        expected: StudioBox25Coordinator.LiveBinding,
        verified: DeviceIntelligenceDatabase.Snapshot,
        liveTarget: CommandTargetBinding
    ) {
        val a = current()
        check(a.binding === expected && valid(a))
        val record = verified.record
        val digest = record.firmwareSha256
        require(digest != null || record.runtimeIdentity?.sessionId == expected.scope.sessionId)
        require(record.deviceFolder == expected.scope.identity.folderName &&
            liveTarget.deviceFolder == record.deviceFolder &&
            liveTarget.connectionSession == expected.scope.sessionId)
        require(verified.templates.isNotEmpty())
        val manager = transport.serialManager(expected)
        val liveProfile = checkNotNull(manager.intelligenceProfile())
        if (record.hardware != liveProfile) {
            val capture = checkNotNull(identityCapture)
            require(digest == null && capture.binding === expected && capture.target == liveTarget &&
                capture.framingCandidate == manager.serialFramingCandidate() &&
                capture.appliedFraming != null && capture.appliedFraming == manager.activeSerialFraming() &&
                capture.verifiedFraming == record.hardware.framing &&
                record.hardware == liveProfile.copy(framing=record.hardware.framing))
        }
        val previous = saved
        if (digest != null && previous?.record?.firmwareSha256 == digest) {
            for (candidate in verified.templates) {
                val old = previous.templates.firstOrNull { it.selection == candidate.selection } ?: continue
                val x = old.template
                val y = candidate.template
                require(x.command.copy(evidence=emptyList()) == y.command.copy(evidence=emptyList()) &&
                    x.parameters == y.parameters && x.lineEnding == y.lineEnding && x.framing == y.framing)
            }
        }
        require(verified.templates.all { item ->
            val t = item.template
            t.command.effect != CommandEffect.UNKNOWN &&
                t.evidence.sessionId == expected.scope.sessionId &&
                t.evidence.firmwareSha256 == digest &&
                t.evidence.tier == IntelligenceEvidenceTier.ExecutionVerified &&
                t.command.transport == liveTarget.transport
        })
        clearOperations()
        saved = verified
        try {
            for (item in verified.templates) {
                registry.register(item.selection,item.template)
            }
            check(valid(a))
            database.save(expected.scope.identity,verified)
            check(valid(a))
            target = liveTarget
        } catch (e: Exception) {
            clearOperations()
            saved = if (valid(a)) runCatching { database.load(expected.scope.identity) }.getOrNull() else null
            throw e
        }
    }

    @Synchronized fun executableOperationIds(): Set<String> {
        refresh()
        if (target == null || transport.state().authorization !=
            StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED) return emptySet()
        return registry.executableIds()
    }

    /** Call only after explicit user approval of the exact selection.
     * Parameters are opaque choice IDs, never arbitrary wire bytes. */
    @Synchronized fun prepareOperationConfirmation(operationId: String, parameters: String? = null): String {
        pending = null
        val a = current()
        val resolved = checkNotNull(registry.resolve(
            DynamicDeviceControlInterface.Selection(operationId, parameters)))
        val t = checkNotNull(target)
        check(resolved.binding === a.binding && t.connectionSession == a.binding.scope.sessionId)
        check(transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED)
        check(valid(a))
        val token = Confirmation.issue(t.authorizationIdentity, PayloadAction.serial(resolved.preview.bytes()))
        pending = Pending(resolved, t, token)
        return token
    }

    /** Worker-thread execution. The existing manager consumes the actual grant;
     * this layer additionally binds it to the original registry entry and session. */
    fun requestOperationExecution(operationId: String, parameters: String? = null,
        confirmationToken: String, cancelled: () -> Boolean = { false },
        observed: (SerialConsoleManager.IntelligenceObservation) -> Unit
    ): SerialConsoleManager.ExchangeResult {
        val grant = synchronized(this) {
            val p = checkNotNull(pending)
            pending = null
            val a = current()
            val resolved = registry.resolve(DynamicDeviceControlInterface.Selection(operationId, parameters))
            check(p.token == confirmationToken && resolved === p.resolved &&
                p.target == target && p.resolved.binding === a.binding && valid(a))
            check(transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED)
            p
        }
        val stop = {
            cancelled() || synchronized(this) {
                refresh()
                target != grant.target || registry.resolve(grant.resolved.selection) !== grant.resolved ||
                    !transport.currentBinding(grant.resolved.binding)
            }
        }
        check(!stop())
        if (grant.resolved.binding.transport == StudioBox25Coordinator.Transport.USB_SERIAL)
            check(transport.serialManager(grant.resolved.binding).activeSerialFraming() == grant.resolved.framing)
        return confirmedSerialRequest(grant.target.authorizationIdentity, grant.resolved.preview.bytes(),
            confirmationToken, cancelled = stop, observed = observed)
    }

    /** Invoke on attachment and before rendering controls. Reconnects reload metadata,
     * never authorization. Missing or corrupt records cannot enable an operation. */
    @Synchronized fun refresh(): DeviceIntelligenceDatabase.Snapshot? {
        val binding = transport.activeBinding()
        if (binding == null || !transport.currentBinding(binding)) {
            identityCapture = null
            clearOperations()
            attachment?.cancelled?.set(true)
            attachment = null
            saved = null
            return null
        }
        if (attachment?.binding !== binding) {
            identityCapture = null
            clearOperations()
            attachment?.cancelled?.set(true)
            attachment = Attachment(binding)
            saved = try { database.load(binding.scope.identity) }
            catch (_: Exception) { null }
        }
        return saved
    }

    @Synchronized private fun current(): Attachment {
        refresh()
        return checkNotNull(attachment).also {
            check(!it.cancelled.get() && transport.currentBinding(it.binding))
        }
    }
    private fun valid(a: Attachment): Boolean =
        !a.cancelled.get() && transport.currentBinding(a.binding)

    /** Descriptor metadata and verified profile selection remain passive. */
    fun inspectUsb(hardware: UsbHardwareManager, device: android.hardware.usb.UsbDevice): HardwareIntelligenceProfile {
        val a = current()
        val profile = hardware.passiveIntelligence(device)
        check(valid(a))
        return profile
    }

    /** Local firmware analysis is independent of hardware writes. */
    fun analyzeFirmware(file: File, cancelled: () -> Boolean = { false }): FirmwareIntelligenceEngine.Report =
        firmwareIntelligence.analyze(file,cancelled=cancelled)

    /** Fresh firmware metadata must be supplied by a trusted observation, not guessed from a string. */
    @Synchronized fun reconcileFirmware(version: String?, sha256: String?): DeviceIntelligenceDatabase.Snapshot? {
        val a = current()
        clearOperations()
        val next = database.reconcile(a.binding.scope.identity,version,sha256)
        check(valid(a))
        saved = next
        return next
    }

    @Synchronized fun persist(snapshot: DeviceIntelligenceDatabase.Snapshot) {
        val a = current()
        require(snapshot.record.deviceFolder == a.binding.scope.identity.folderName)
        check(valid(a))
        clearOperations()
        database.save(a.binding.scope.identity,snapshot)
        check(valid(a))
        saved = database.load(a.binding.scope.identity)
    }

    /** Passive interpretation of a captured response; no learned command becomes executable. */
    fun interpret(response: ByteArray, protocol: DiscoveryTransport,
        usageResponse: Boolean = false, sensitivePayload: Boolean = true,
        truncated: Boolean = false): SerialConsoleManager.IntelligenceObservation {
        val a = current()
        val decoded = responseDecoder.decode(response,truncated=truncated,sensitivePayload=sensitivePayload)
        val learned = if (usageResponse && !truncated && !decoded.rawViewSuppressed)
            commandLearning.learn(response,a.binding.scope.sessionId,protocol) else emptyList()
        check(valid(a))
        return SerialConsoleManager.IntelligenceObservation(decoded,learned)
    }

    /** Existing manager consumes the payload-specific confirmation and enforces all guards. */
    fun confirmedSerialRequest(expectedIdentity: String, payload: ByteArray, token: String,
        usageQuery: Boolean = false, sensitivePayload: Boolean = true,
        cancelled: () -> Boolean = { false },
        observed: (SerialConsoleManager.IntelligenceObservation) -> Unit): SerialConsoleManager.ExchangeResult {
        val a = current()
        val manager = transport.serialManager(a.binding)
        val stop = { cancelled() || !valid(a) }
        try {
            check(!stop())
            return manager.executeIntelligenceRequest(expectedIdentity,payload,token,
                usageQuery=usageQuery,sensitivePayload=sensitivePayload,cancelled=stop) {
                if (!stop()) observed(it)
            }
        } finally {
            if (stop()) cancelAttachment(a)
        }
    }

    @Synchronized private fun cancelAttachment(a: Attachment) {
        a.cancelled.set(true)
        if (attachment === a) {
            identityCapture = null
            clearOperations()
            attachment = null
            saved = null
            if (transport.currentBinding(a.binding)) transport.reset()
        }
    }
    /** Cancellation revokes the owned transport rather than merely hiding its controls. */
    @Synchronized fun cancel() {
        val a = attachment
        if (a != null) cancelAttachment(a)
        else { clearOperations(); saved = null; transport.reset() }
    }
    @Synchronized fun onDisconnected() {
        identityCapture = null
        clearOperations()
        attachment?.cancelled?.set(true)
        attachment = null
        saved = null
        transport.reset()
    }
    override fun close() = cancel()
}
