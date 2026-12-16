package com.tabletdiag

import java.util.Collections

/** Planning and inspection records only; no model grants transport authorization. */
enum class WorkspaceDomain {
    FILE_EXPLORER, FIRMWARE_MANAGER, MEMORY_AND_PARTITIONS, USB_BULK_AND_CONTROL,
    OTG_STORAGE, SERIAL_HEX_TERMINAL, ADB_FASTBOOT_DIAGNOSTICS, ROOT_AND_ETHERNET_DIAGNOSTICS
}

private fun validDigest(value: String) = value.matches(Regex("[0-9a-f]{64}"))
private fun validIdentity(value: String) = value.isNotBlank() && value.none { it.isISOControl() }
private fun validPath(value: String): Boolean =
    value.startsWith("/") && value.none { it.isISOControl() || it == '\\' } &&
        value.split('/').drop(1).let { parts ->
            value == "/" || parts.all { it.isNotEmpty() && it != "." && it != ".." }
        }
private fun validRange(start: Long, size: Long) =
    start >= 0 && size > 0 && start <= Long.MAX_VALUE - size

data class FileEntryRecord(
    val path: String, val sizeBytes: Long, val isDirectory: Boolean,
    val sha256: String? = null
) {
    init {
        require(validPath(path) && sizeBytes >= 0)
        require(!isDirectory || (sizeBytes == 0L && sha256 == null))
        require(sha256 == null || validDigest(sha256))
    }
}

enum class FileTransferDirection { DEVICE_TO_HOST, HOST_TO_DEVICE }

data class FileTransferPlan(
    val targetDeviceId: String, val source: FileEntryRecord, val destinationPath: String,
    val direction: FileTransferDirection, val overwrite: Boolean = false,
    val riskTier: OperationRiskTier, val requiresExplicitConfirmation: Boolean
) {
    init {
        require(validIdentity(targetDeviceId) && validPath(destinationPath) && destinationPath != "/")
        require(!source.isDirectory)
        val minimum = if (direction == FileTransferDirection.HOST_TO_DEVICE)
            OperationRiskTier.NON_VOLATILE_WRITE else if (overwrite)
            OperationRiskTier.STATE_MUTATING else OperationRiskTier.READ_ONLY
        require(riskTier.ordinal >= minimum.ordinal)
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
    }
}

data class FirmwareImageInspection(
    val imageName: String, val sizeBytes: Long, val actualSha256: String,
    val expectedSha256: String?, val targetDeviceId: String?,
    val compatibilityVerified: Boolean, val compatibilityEvidence: String? = null
) {
    init {
        require(validIdentity(imageName) && sizeBytes > 0 && validDigest(actualSha256))
        require(expectedSha256 == null || validDigest(expectedSha256))
        require(targetDeviceId == null || validIdentity(targetDeviceId))
        require(!compatibilityVerified || (targetDeviceId != null &&
            compatibilityEvidence != null && validIdentity(compatibilityEvidence)))
    }
    val checksumVerified: Boolean get() = expectedSha256 != null && actualSha256 == expectedSha256
    /** Inspection eligibility only; live authorization and confirmation remain mandatory. */
    val flashEligible: Boolean get() = checksumVerified && compatibilityVerified
    val riskTier: OperationRiskTier get() = OperationRiskTier.NON_VOLATILE_WRITE
    val requiresExplicitConfirmation: Boolean get() = true
}

data class FirmwareDiffSummary(
    val baseline: FirmwareImageInspection, val candidate: FirmwareImageInspection,
    val changedBytes: Long, val comparedBytes: Long
) {
    init {
        require(comparedBytes >= 0 && comparedBytes <= minOf(baseline.sizeBytes, candidate.sizeBytes))
        require(changedBytes in 0..comparedBytes)
        require(baseline.actualSha256 != candidate.actualSha256 ||
            (baseline.sizeBytes == candidate.sizeBytes && changedBytes == 0L))
    }
    val flashEligible: Boolean get() = baseline.flashEligible && candidate.flashEligible &&
        baseline.targetDeviceId == candidate.targetDeviceId
}

data class MemoryRangeRequest(
    val targetDeviceId: String, val startAddress: Long, val sizeBytes: Long,
    val addressSpaceSize: Long, val riskTier: OperationRiskTier = OperationRiskTier.READ_ONLY,
    val requiresExplicitConfirmation: Boolean = false
) {
    init {
        require(validIdentity(targetDeviceId) && validRange(startAddress, sizeBytes))
        require(addressSpaceSize > 0 && startAddress + sizeBytes <= addressSpaceSize)
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
    }
    val endExclusive: Long get() = startAddress + sizeBytes
}

data class PartitionEntryRecord(
    val name: String, val startAddress: Long, val sizeBytes: Long, val addressSpaceSize: Long
) {
    init {
        require(validIdentity(name) && validRange(startAddress, sizeBytes))
        require(addressSpaceSize > 0 && startAddress + sizeBytes <= addressSpaceSize)
    }
    val endExclusive: Long get() = startAddress + sizeBytes

    companion object {
        /** Validate the entire table, not merely individual partition bounds. */
        fun validatedTable(entries: List<PartitionEntryRecord>): List<PartitionEntryRecord> {
            val sorted = entries.toList().sortedBy { it.startAddress }
            require(sorted.map { it.name }.distinct().size == sorted.size)
            require(sorted.map { it.addressSpaceSize }.distinct().size <= 1)
            require(sorted.zipWithNext().all { (a, b) -> a.endExclusive <= b.startAddress })
            return Collections.unmodifiableList(ArrayList(sorted))
        }
    }
}

enum class UsbTransferKind { BULK, CONTROL }
enum class UsbTransferDirection { IN, OUT }

data class UsbTransferSpec(
    val targetDeviceId: String, val kind: UsbTransferKind, val direction: UsbTransferDirection,
    val endpointAddress: Int, val lengthBytes: Int, val timeoutMs: Long,
    val requestType: Int? = null, val request: Int? = null,
    val value: Int? = null, val index: Int? = null,
    val riskTier: OperationRiskTier, val requiresExplicitConfirmation: Boolean
) {
    init {
        require(validIdentity(targetDeviceId) && timeoutMs in 1L..120_000L)
        require(lengthBytes in 0..1_048_576)
        if (kind == UsbTransferKind.BULK) {
            require(endpointAddress in 1..15 || endpointAddress in 129..143)
            require((endpointAddress and 128 != 0) == (direction == UsbTransferDirection.IN))
            require(listOf(requestType, request, value, index).all { it == null })
        } else {
            require(endpointAddress == 0 && lengthBytes <= 65535)
            val type = requireNotNull(requestType)
            require(type in 0..255 && (type and 128 != 0) == (direction == UsbTransferDirection.IN))
            require(requireNotNull(request) in 0..255)
            require(requireNotNull(value) in 0..65535 && requireNotNull(index) in 0..65535)
        }
        // Raw transfers have no verified semantic classification, even for IN requests.
        require(riskTier.ordinal >= OperationRiskTier.DESTRUCTIVE_RECOVERY.ordinal)
        require(requiresExplicitConfirmation)
    }
}

data class SerialHexFrameSummary(
    val targetDeviceId: String, val hex: String, val transmitted: Boolean,
    val riskTier: OperationRiskTier, val requiresExplicitConfirmation: Boolean
) {
    init {
        require(validIdentity(targetDeviceId))
        require(hex.length in 2..131072 && hex.length % 2 == 0 && hex.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
        })
        require(!transmitted || riskTier == OperationRiskTier.DESTRUCTIVE_RECOVERY)
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
    }
    val byteCount: Int get() = hex.length / 2
}

data class DiagnosticCapabilitySummary(
    val domain: WorkspaceDomain, val capabilityId: String, val targetDeviceId: String?,
    val available: Boolean, val evidenceVerified: Boolean, val reason: String,
    val riskTier: OperationRiskTier, val requiresExplicitConfirmation: Boolean
) {
    init {
        require(validIdentity(capabilityId) && validIdentity(reason))
        require(targetDeviceId == null || validIdentity(targetDeviceId))
        require(!available || (targetDeviceId != null && evidenceVerified))
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
    }
}
