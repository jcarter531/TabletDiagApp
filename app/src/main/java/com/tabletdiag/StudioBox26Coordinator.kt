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

    /** Historical templates are candidates only, never executable registrations. */
    @Synchronized internal fun restorationCandidates(): List<DeviceIntelligenceDatabase.StoredTemplate> {
        refresh()
        return saved?.templates.orEmpty().toList()
    }

    /** Trusted verifier entry point. The caller must supply fresh execution evidence
     * for the exact selection, observed firmware and live framing. This method
     * performs no probes and never promotes a usage listing or historical evidence. */
    @Synchronized internal fun acceptVerifiedProfile(
        expected: StudioBox25Coordinator.LiveBinding,
        verified: DeviceIntelligenceDatabase.Snapshot,
        liveTarget: CommandTargetBinding
    ) {
        val a = current()
        check(a.binding === expected && valid(a))
        val record = verified.record
        val digest = requireNotNull(record.firmwareSha256)
        require(record.deviceFolder == expected.scope.identity.folderName &&
            liveTarget.deviceFolder == record.deviceFolder &&
            liveTarget.connectionSession == expected.scope.sessionId)
        require(verified.templates.isNotEmpty())
        val manager = transport.serialManager(expected)
        val liveProfile = checkNotNull(manager.intelligenceProfile())
        require(record.hardware == liveProfile)
        val previous = saved
        if (previous?.record?.firmwareSha256 == digest) {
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

    /** Trusted backend registration only; never promote learned usage text.
     * The live authorization identity is supplied by the existing transport owner. */
    @Synchronized internal fun registerVerifiedOperation(
        selection: DynamicDeviceControlInterface.Selection,
        template: VerifiedOperationRegistry.Template,
        liveTarget: CommandTargetBinding
    ) {
        val a = current()
        require(liveTarget.deviceFolder == a.binding.scope.identity.folderName &&
            liveTarget.connectionSession == a.binding.scope.sessionId &&
            liveTarget.transport == template.command.transport)
        if (target != null && target != liveTarget) clearOperations()
        val profile = checkNotNull(saved)
        val next = profile.copy(templates = profile.templates.filterNot { it.selection == selection } +
            DeviceIntelligenceDatabase.StoredTemplate(selection,template))
        registry.register(selection, template)
        try {
            database.save(a.binding.scope.identity,next)
            check(valid(a))
            saved = next
            target = liveTarget
            pending = null
        } catch (e: Exception) {
            clearOperations()
            saved = if (valid(a)) runCatching { database.load(a.binding.scope.identity) }.getOrNull() else null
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
        return confirmedSerialRequest(grant.target.authorizationIdentity, grant.resolved.preview.bytes(),
            confirmationToken, cancelled = stop, observed = observed)
    }

    /** Invoke on attachment and before rendering controls. Reconnects reload metadata,
     * never authorization. Missing or corrupt records cannot enable an operation. */
    @Synchronized fun refresh(): DeviceIntelligenceDatabase.Snapshot? {
        val binding = transport.activeBinding()
        if (binding == null || !transport.currentBinding(binding)) {
            clearOperations()
            attachment?.cancelled?.set(true)
            attachment = null
            saved = null
            return null
        }
        if (attachment?.binding !== binding) {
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
        clearOperations()
        attachment?.cancelled?.set(true)
        attachment = null
        saved = null
        transport.reset()
    }
    override fun close() = cancel()
}
