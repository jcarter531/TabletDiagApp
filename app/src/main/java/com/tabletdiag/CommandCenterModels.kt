package com.tabletdiag

import java.time.Instant
import java.util.UUID
import java.util.Locale

enum class CommandInputState { EMPTY, INVALID, VALID, UNVERIFIED }
enum class CommandLockState { NO_TARGET, DISCONNECTED, PERMISSION_REQUIRED, LOCKED, ARMED, CONFIRMATION_REQUIRED, UNSUPPORTED }
enum class CommandLineEnding(val ascii:String) { NONE(""), LF("\n"), CR("\r"), CRLF("\r\n") }
enum class CommandResponseState { COMPLETED, FAILED, CANCELLED, TIMED_OUT, DISCONNECTED, AUTHORIZATION_DENIED }

/** Catalog metadata only: a search result never grants execution permission. */
data class CommandCatalogFilter(
    val query:String="",
    val transport:DiscoveryTransport?=null,
    val effect:CommandEffect?=null,
    val evidence:EvidenceTier?=null,
    val groupPath:List<String> = emptyList()
) {
    init { require(query.length<=256 && groupPath.size<=8) }
    fun matches(command:DiscoveredCommand):Boolean {
        val terms=query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val searchable=(listOf(command.syntax,command.easyEnglish)+command.groupPath+
            command.parameters.flatMap { listOf(it.name,it.type.name,it.originalSignature,it.easyEnglish) })
            .joinToString(" ").lowercase(Locale.ROOT)
        return terms.all { it in searchable } &&
            (transport==null || transport==command.transport) &&
            (effect==null || effect==command.effect) &&
            (evidence==null || command.evidence.any { it.tier==evidence }) &&
            command.groupPath.take(groupPath.size)==groupPath
    }
}

data class CommandParameterInput(
    val spec:CommandParameter,
    val value:String="",
    val state:CommandInputState=CommandInputState.EMPTY,
    val message:String=""
) {
    init { require(value.length<=4096 && message.length<=1024) }
}

/** Immutable preview of exact ASCII bytes; not an authorization or a send request. */
class CommandPayloadPreview private constructor(
    val ascii:String,
    val hex:String,
    val lineEnding:CommandLineEnding,
    private val payload:ByteArray
) {
    val byteCount:Int get()=payload.size
    fun bytes():ByteArray=payload.copyOf()
    companion object {
        fun fromAscii(command:String,lineEnding:CommandLineEnding=CommandLineEnding.NONE):CommandPayloadPreview {
            require(command.length in 1..4096 && command.all { it.code in 32..126 })
            val ascii=command+lineEnding.ascii
            val bytes=ascii.toByteArray(Charsets.US_ASCII)
            val hex=bytes.joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
            return CommandPayloadPreview(ascii,hex,lineEnding,bytes)
        }
    }
}

/** Storage identity is separate from the live authorization identity.
 * The executor must revalidate the connection and existing gates at I/O time. */
data class CommandTargetBinding(
    val deviceFolder:String,
    val authorizationIdentity:String,
    val connectionSession:UUID,
    val transport:DiscoveryTransport
) {
    init {
        require(deviceFolder.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(authorizationIdentity.isNotBlank() && authorizationIdentity.length<=1024 &&
            authorizationIdentity.none { it.isISOControl() })
        require(transport!=DiscoveryTransport.OFFLINE)
    }
}

/** UI snapshot only. Never use this state to replace WriteGate or Confirmation. */
data class CommandAuthorizationSnapshot(
    val target:CommandTargetBinding?,
    val state:CommandLockState=CommandLockState.NO_TARGET,
    val checkedAtUtc:Instant=Instant.now()
) {
    init { require(target!=null || state==CommandLockState.NO_TARGET) }
}

data class CommandCenterSelection(
    val command:DiscoveredCommand,
    val inputs:List<CommandParameterInput> = command.parameters.map { CommandParameterInput(it) },
    val target:CommandTargetBinding?=null,
    val lineEnding:CommandLineEnding=CommandLineEnding.NONE
) {
    init { require(inputs.map { it.spec }==command.parameters) }
}

/** Request carries no reusable confirmation token. The executor must obtain
 * authorization for the exact target and payload through the existing gates. */
data class CommandExecutionRequest(
    val target:CommandTargetBinding,
    val command:DiscoveredCommand,
    val preview:CommandPayloadPreview,
    val requestId:UUID=UUID.randomUUID(),
    val createdAtUtc:Instant=Instant.now()
) {
    init { require(command.transport==target.transport) }
}

/** Transport-produced record, not evidence of hardware success by itself.
 * Store only sanitized summaries and optional digests, never credentials or tokens. */
data class CommandDeviceResponse(
    val requestId:UUID,
    val target:CommandTargetBinding,
    val startedAtUtc:Instant,
    val endedAtUtc:Instant,
    val state:CommandResponseState,
    val receivedByteCount:Int,
    val responseDigest:String?=null,
    val sanitizedSummary:String="",
    val truncated:Boolean=false
) {
    init {
        require(!endedAtUtc.isBefore(startedAtUtc))
        require(receivedByteCount>=0)
        require(responseDigest==null || responseDigest.matches(Regex("[a-fA-F0-9]{64}")))
        require(sanitizedSummary.length<=4096)
    }
}
