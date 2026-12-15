package com.tabletdiag

import java.time.Instant
import java.util.UUID

enum class CommandEffect { READ, WRITE, UNKNOWN }
enum class EvidenceTier { DOCUMENTED, DETECTED, EXECUTION_VERIFIED }
enum class DiscoveryTransport { USB_SERIAL, BLE_UART, ADB, FASTBOOT, USB, OFFLINE }
enum class ParameterType { UINT8, UINT16, UINT32, INT8, INT16, INT32, STRING, BOOLEAN, HEX, ENUM, UNKNOWN }

data class CommandParameter(
    val name: String,
    val type: ParameterType,
    val required: Boolean = true,
    val minimum: Long? = null,
    val maximum: Long? = null,
    val choices: List<String> = emptyList(),
    val easyEnglish: String = "",
    val originalSignature: String = ""
) {
    init {
        require(name.isNotBlank() && name.length <= 128)
        require(minimum == null || maximum == null || minimum <= maximum)
        require(choices.size <= 128 && choices.all { it.length <= 256 })
        val bounds = when(type) {
            ParameterType.UINT8 -> 0L..255L
            ParameterType.UINT16 -> 0L..65535L
            ParameterType.UINT32 -> 0L..4294967295L
            ParameterType.INT8 -> -128L..127L
            ParameterType.INT16 -> -32768L..32767L
            ParameterType.INT32 -> -2147483648L..2147483647L
            else -> null
        }
        if(bounds != null) {
            require(minimum == null || minimum in bounds)
            require(maximum == null || maximum in bounds)
        }
    }
}

/** Evidence describes provenance, not permission or proof of harmlessness. */
data class CommandEvidence(
    val tier: EvidenceTier,
    val source: String,
    val observedAtUtc: Instant? = null,
    val sessionId: UUID? = null,
    val responseDigest: String? = null
) {
    init {
        require(source.isNotBlank() && source.length <= 2048)
        require(responseDigest == null || responseDigest.matches(Regex("[a-fA-F0-9]{64}")))
        if(tier != EvidenceTier.DOCUMENTED) require(observedAtUtc != null && sessionId != null)
        if(tier == EvidenceTier.EXECUTION_VERIFIED) require(responseDigest != null)
    }
}

data class DiscoveredCommand(
    val syntax: String,
    val groupPath: List<String> = emptyList(),
    val parameters: List<CommandParameter> = emptyList(),
    val easyEnglish: String = "",
    val effect: CommandEffect = CommandEffect.UNKNOWN,
    val evidence: List<CommandEvidence> = emptyList(),
    val transport: DiscoveryTransport = DiscoveryTransport.OFFLINE
) {
    init {
        require(syntax.isNotBlank() && syntax.length <= 1024 && syntax.none { it.isISOControl() })
        require(groupPath.size <= 8 && groupPath.all { it.isNotBlank() && it.length <= 128 && it.none { c -> c.isISOControl() } })
        require(parameters.size <= 32 && parameters.map { it.name }.distinct().size == parameters.size)
        require(evidence.size <= 64)
        require(easyEnglish.length <= 4096)
    }
}

data class CommandGroup(
    val name: String,
    val path: List<String>,
    val commands: List<DiscoveredCommand> = emptyList(),
    val subgroups: List<CommandGroup> = emptyList(),
    val easyEnglish: String = ""
) {
    init {
        require(name.isNotBlank() && name.length <= 128)
        require(path.size in 1..8 && path.last() == name)
        require(path.all { it.isNotBlank() && it.length <= 128 && it.none { c -> c.isISOControl() } })
        require(commands.size <= 512 && subgroups.size <= 128)
        require(commands.all { it.groupPath == path })
        require(subgroups.all { it.path == path + it.name })
        require(easyEnglish.length <= 4096)
    }
}

/** Hard ceilings for future orchestration; this model does not execute probes. */
data class DiscoveryLimits(
    val maxConcurrentProbes: Int = 1,
    val maxProbes: Int = 32,
    val maxResponseBytes: Int = 65536,
    val probeTimeoutMillis: Long = 5000,
    val sessionTimeoutMillis: Long = 120000
) {
    init {
        require(maxConcurrentProbes == 1)
        require(maxProbes in 1..32)
        require(maxResponseBytes in 1..65536)
        require(probeTimeoutMillis in 1L..5000L)
        require(sessionTimeoutMillis in probeTimeoutMillis..120000L)
    }
}

data class DiscoveredCommandProfile(
    val deviceFolder: String,
    val sessionId: UUID,
    val transport: DiscoveryTransport,
    val createdAtUtc: Instant,
    val updatedAtUtc: Instant = createdAtUtc,
    val groups: List<CommandGroup> = emptyList(),
    val ungroupedCommands: List<DiscoveredCommand> = emptyList(),
    val protocolPackIds: List<String> = emptyList(),
    val schemaVersion: Int = 1
) {
    init {
        require(deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(!updatedAtUtc.isBefore(createdAtUtc))
        require(groups.size <= 128 && ungroupedCommands.size <= 512)
        require(groups.all { it.path.size == 1 })
        require(ungroupedCommands.all { it.groupPath.isEmpty() })
        require(protocolPackIds.size <= 64 && protocolPackIds.all { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) })
        require(schemaVersion == 1)
    }
}
