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

    /** Invoke on attachment and before rendering controls. Reconnects reload metadata,
     * never authorization. Missing or corrupt records cannot enable an operation. */
    @Synchronized fun refresh(): DeviceIntelligenceDatabase.Snapshot? {
        val binding = transport.activeBinding()
        if (binding == null || !transport.currentBinding(binding)) {
            attachment?.cancelled?.set(true)
            attachment = null
            saved = null
            return null
        }
        if (attachment?.binding !== binding) {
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
        val next = database.reconcile(a.binding.scope.identity,version,sha256)
        check(valid(a))
        saved = next
        return next
    }

    @Synchronized fun persist(snapshot: DeviceIntelligenceDatabase.Snapshot) {
        val a = current()
        require(snapshot.record.deviceFolder == a.binding.scope.identity.folderName)
        check(valid(a))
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
            attachment = null
            saved = null
            if (transport.currentBinding(a.binding)) transport.reset()
        }
    }
    /** Cancellation revokes the owned transport rather than merely hiding its controls. */
    @Synchronized fun cancel() {
        val a = attachment
        if (a != null) cancelAttachment(a)
        else { saved = null; transport.reset() }
    }
    @Synchronized fun onDisconnected() {
        attachment?.cancelled?.set(true)
        attachment = null
        saved = null
        transport.reset()
    }
    override fun close() = cancel()
}
