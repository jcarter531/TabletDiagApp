package com.tabletdiag

import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Preflight only: no transport execution or confirmation consumption. */
class SpecializedWorkspaceEngine {
    enum class FileAction { METADATA, DOWNLOAD, UPLOAD, RENAME, DELETE }
    enum class FrameFormat { ASCII, UTF8, HEX }
    enum class Header { ANDROID_BOOT, ELF, GPT, UNKNOWN }
    enum class DiagnosticAction { READ, REBOOT, FLASH, PRIVILEGED }
    data class Preview(val domain: WorkspaceDomain, val target: String, val risk: OperationRiskTier,
        val eligible: Boolean, val requiresConfirmation: Boolean, val notice: String)
    data class Counters(val tx: Long = 0, val rx: Long = 0)
    private val mutex = Mutex()
    private val uncertain = mutableSetOf<String>()
    private val counters = mutableMapOf<String, Counters>()
    private fun identity(target: String) { require(target.isNotBlank() && target.none { it.isISOControl() }) }
    private fun path(p: String) { FileEntryRecord(p, 0, false) }
    private fun preview(domain: WorkspaceDomain, target: String, risk: OperationRiskTier,
        connected: Boolean, valid: Boolean = true, notice: String = "Preflight only"): Preview {
        identity(target)
        val confirm = risk != OperationRiskTier.READ_ONLY
        return Preview(domain, target, risk,
            connected && valid && (!confirm || WriteGate.allowed(target, true)),
            confirm, if (confirm) "$notice; live authorization and single-use confirmation required" else notice)
    }
    suspend fun filePreview(target: String, action: FileAction, source: String,
        destination: String? = null, connected: Boolean): Preview = mutex.withLock {
        path(source); destination?.let { path(it) }
        val read = action == FileAction.METADATA || action == FileAction.DOWNLOAD
        if (!read) require(source != "/")
        if (action == FileAction.UPLOAD || action == FileAction.RENAME)
            require(destination != null && destination != "/")
        preview(WorkspaceDomain.FILE_EXPLORER, target,
            if (read) OperationRiskTier.READ_ONLY else OperationRiskTier.NON_VOLATILE_WRITE, connected)
    }
    suspend fun transferPreview(plan: FileTransferPlan, connected: Boolean) = mutex.withLock {
        preview(WorkspaceDomain.FILE_EXPLORER, plan.targetDeviceId, plan.riskTier, connected)
    }
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    fun inspectHeader(bytes: ByteArray): Header {
        fun magic(offset: Int, value: ByteArray) = bytes.size >= offset + value.size &&
            value.indices.all { bytes[offset + it] == value[it] }
        return when {
            bytes.size >= 4096 && magic(0, "ANDROID!".toByteArray(Charsets.US_ASCII)) -> Header.ANDROID_BOOT
            bytes.size >= 64 && magic(0, byteArrayOf(127,69,76,70)) -> Header.ELF
            bytes.size >= 1024 && magic(512, "EFI PART".toByteArray(Charsets.US_ASCII)) -> Header.GPT
            else -> Header.UNKNOWN
        }
    }
    suspend fun inspectFirmware(name: String, bytes: ByteArray, expected: String?, target: String?,
        evidence: String?, verifyLayoutAndCompatibility: (ByteArray, String) -> Boolean): FirmwareImageInspection {
        val data = bytes.copyOf()
        val verified = target != null && !evidence.isNullOrBlank() && inspectHeader(data) != Header.UNKNOWN &&
            verifyLayoutAndCompatibility(data.copyOf(), target)
        return FirmwareImageInspection(name, data.size.toLong(), sha256(data), expected, target,
            verified, if (verified) evidence else null)
    }
    suspend fun compareFirmwareImages(baseline: FirmwareImageInspection, baselineBytes: ByteArray,
        candidate: FirmwareImageInspection, candidateBytes: ByteArray): FirmwareDiffSummary {
        val a = baselineBytes.copyOf(); val b = candidateBytes.copyOf()
        require(a.size.toLong() == baseline.sizeBytes && b.size.toLong() == candidate.sizeBytes)
        require(sha256(a) == baseline.actualSha256 && sha256(b) == candidate.actualSha256)
        val n = minOf(a.size,b.size)
        return FirmwareDiffSummary(baseline,candidate,(0 until n).count { a[it] != b[it] }.toLong(),n.toLong())
    }
    suspend fun flashPreview(image: FirmwareImageInspection, target: String, connected: Boolean,
        backupVerified: Boolean): Preview = mutex.withLock {
        preview(WorkspaceDomain.FIRMWARE_MANAGER,target,OperationRiskTier.NON_VOLATILE_WRITE,connected,
            image.flashEligible && image.targetDeviceId == target && backupVerified && target !in uncertain,
            "Verify backup, exact image digest and target; uncertain writes must be manually verified")
    }
    suspend fun markUncertainFlashPending(target: String) = mutex.withLock { identity(target); uncertain.add(target); Unit }
    suspend fun isUncertainFlashPending(target: String) = mutex.withLock { target in uncertain }
    // No automatic clearing or retry. Manual verification must be integrated by the recovery backend.
    suspend fun memoryPreview(request: MemoryRangeRequest, connected: Boolean) = mutex.withLock {
        preview(WorkspaceDomain.MEMORY_AND_PARTITIONS,request.targetDeviceId,request.riskTier,connected)
    }
    fun validatePartitions(entries: List<PartitionEntryRecord>) = PartitionEntryRecord.validatedTable(entries)
    suspend fun usbPreview(spec: UsbTransferSpec, connected: Boolean, interfaceId: Int,
        observedEndpoints: Set<Int>, controlSupported: Boolean) = mutex.withLock {
        require(interfaceId in 0..255)
        val valid = if (spec.kind == UsbTransferKind.BULK) spec.endpointAddress in observedEndpoints
            else controlSupported
        preview(WorkspaceDomain.USB_BULK_AND_CONTROL,spec.targetDeviceId,spec.riskTier,connected,valid)
    }
    suspend fun otgPreview(target: String, volumeRoot: String, entry: String, write: Boolean,
        connected: Boolean, resolvedBoundaryVerified: Boolean) = mutex.withLock {
        path(volumeRoot); path(entry)
        require(volumeRoot != "/" && (entry == volumeRoot || entry.startsWith("$volumeRoot/")))
        preview(WorkspaceDomain.OTG_STORAGE,target,
            if (write) OperationRiskTier.NON_VOLATILE_WRITE else OperationRiskTier.READ_ONLY,
            connected,resolvedBoundaryVerified,"Backend must verify canonical volume boundary")
    }
    fun formatFrame(bytes: ByteArray, format: FrameFormat): String = when(format) {
        FrameFormat.HEX -> bytes.joinToString("") { "%02X".format(it.toInt() and 255) }
        FrameFormat.ASCII -> { require(bytes.all { (it.toInt() and 255) <= 127 }); String(bytes,Charsets.US_ASCII) }
        FrameFormat.UTF8 -> Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
    fun parseFrame(text: String, format: FrameFormat): ByteArray = when(format) {
        FrameFormat.HEX -> {
            require(text.length in 2..131072 && text.length % 2 == 0 && text.matches(Regex("[0-9a-fA-F]+")))
            ByteArray(text.length / 2) { text.substring(it*2,it*2+2).toInt(16).toByte() }
        }
        FrameFormat.ASCII -> { require(text.all { it.code <= 127 }); text.toByteArray(Charsets.US_ASCII) }
        FrameFormat.UTF8 -> {
            val b = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text))
            ByteArray(b.remaining()).also { b.get(it) }
        }
    }
    suspend fun serialPreview(target: String, bytes: ByteArray, connected: Boolean): Preview = mutex.withLock {
        SerialHexFrameSummary(target,formatFrame(bytes,FrameFormat.HEX),true,OperationRiskTier.DESTRUCTIVE_RECOVERY,true)
        preview(WorkspaceDomain.SERIAL_HEX_TERMINAL,target,OperationRiskTier.DESTRUCTIVE_RECOVERY,connected)
    }
    /** Call only with actual completed transport byte counts, never preview lengths. */
    suspend fun recordTransportCounts(target: String, tx: Long, rx: Long): Counters = mutex.withLock {
        identity(target); require(tx >= 0 && rx >= 0)
        val old = counters[target] ?: Counters()
        require(tx <= Long.MAX_VALUE-old.tx && rx <= Long.MAX_VALUE-old.rx)
        Counters(old.tx+tx,old.rx+rx).also { counters[target]=it }
    }
    suspend fun transportCounts(target: String): Counters = mutex.withLock { counters[target] ?: Counters() }
    fun diagnosticCapability(domain: WorkspaceDomain, id: String, target: String?, action: DiagnosticAction,
        observedAvailable: Boolean, evidenceVerified: Boolean, reason: String): DiagnosticCapabilitySummary {
        require(domain == WorkspaceDomain.ADB_FASTBOOT_DIAGNOSTICS || domain == WorkspaceDomain.ROOT_AND_ETHERNET_DIAGNOSTICS)
        val risk = when(action) {
            DiagnosticAction.READ -> OperationRiskTier.READ_ONLY
            DiagnosticAction.REBOOT -> OperationRiskTier.STATE_MUTATING
            DiagnosticAction.FLASH -> OperationRiskTier.NON_VOLATILE_WRITE
            DiagnosticAction.PRIVILEGED -> OperationRiskTier.DESTRUCTIVE_RECOVERY
        }
        return DiagnosticCapabilitySummary(domain,id,target,observedAvailable && evidenceVerified && target != null,
            evidenceVerified,reason,risk,risk != OperationRiskTier.READ_ONLY)
    }
    suspend fun diagnosticPreview(capability: DiagnosticCapabilitySummary, connected: Boolean): Preview = mutex.withLock {
        require(capability.domain == WorkspaceDomain.ADB_FASTBOOT_DIAGNOSTICS ||
            capability.domain == WorkspaceDomain.ROOT_AND_ETHERNET_DIAGNOSTICS)
        val target = requireNotNull(capability.targetDeviceId)
        preview(capability.domain,target,capability.riskTier,connected,
            capability.available && capability.evidenceVerified &&
                (capability.riskTier == OperationRiskTier.READ_ONLY || target !in uncertain))
    }
}
