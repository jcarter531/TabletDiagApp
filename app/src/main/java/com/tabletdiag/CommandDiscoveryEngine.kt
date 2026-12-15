package com.tabletdiag

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class CommandDiscoveryEngine {
    data class Pack(val id:String,val commands:List<DiscoveredCommand>)
    data class ProbeResult(val response:ByteArray,val completed:Boolean)
    /** Adapter must enforce deadline, byte ceiling, target binding and existing authorization
     * at the actual I/O boundary. No raw serial or BLE transmission is exposed here. */
    interface ReadOnlyTransport {
        val transport:DiscoveryTransport
        fun connected():Boolean
        fun authorized():Boolean
        fun query(command:String,deadlineNanos:Long,maxBytes:Int,cancelled:()->Boolean):ProbeResult
    }
    private val running=AtomicBoolean(false)
    fun load(context:Context):List<Pack> = context.assets.open("studiobox/DiscoveryKnowledge.json").use {
        val out=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(4096)
        while(true) { val n=it.read(buffer); if(n<0) break; require(out.size()+n<=262144); out.write(buffer,0,n) }
        val bytes=out.toByteArray()
        require(bytes.size<=262144)
        parseKnowledge(bytes.toString(Charsets.UTF_8))
    }
    fun parseKnowledge(json:String):List<Pack> {
        require(json.length<=262144)
        val array=JSONArray(json)
        require(array.length()<=64)
        return (0 until array.length()).map { i ->
            val p=array.getJSONObject(i)
            val id=p.getString("id")
            require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")))
            val entries=p.getJSONArray("commands")
            require(entries.length()<=512)
            Pack(id,(0 until entries.length()).map { j ->
                val c=entries.getJSONObject(j)
                val syntax=c.getString("syntax")
                val effect=when(c.optString("effect")) {
                    "read" -> CommandEffect.READ
                    "write" -> CommandEffect.WRITE
                    else -> CommandEffect.UNKNOWN
                }
                command(syntax,effect,c.optString("easyEnglish"),
                    CommandEvidence(EvidenceTier.DOCUMENTED,p.getString("source")),
                    when(id) {
                        "adb" -> DiscoveryTransport.ADB
                        "fastboot" -> DiscoveryTransport.FASTBOOT
                        else -> DiscoveryTransport.OFFLINE
                    })
            })
        }.also { require(it.map { p -> p.id }.distinct().size==it.size) }
    }
    private fun parameter(signature:String,index:Int):CommandParameter {
        val type=when(signature.lowercase(Locale.ROOT)) {
            "uint8_t","uint8" -> ParameterType.UINT8
            "uint16_t","uint16" -> ParameterType.UINT16
            "uint32_t","uint32" -> ParameterType.UINT32
            "int8_t","int8" -> ParameterType.INT8
            "int16_t","int16" -> ParameterType.INT16
            "int32_t","int32" -> ParameterType.INT32
            "string" -> ParameterType.STRING
            "bool","boolean" -> ParameterType.BOOLEAN
            "hex" -> ParameterType.HEX
            else -> ParameterType.UNKNOWN
        }
        val bounds=when(type) {
            ParameterType.UINT8 -> 0L..255L
            ParameterType.UINT16 -> 0L..65535L
            ParameterType.UINT32 -> 0L..4294967295L
            ParameterType.INT8 -> -128L..127L
            ParameterType.INT16 -> -32768L..32767L
            ParameterType.INT32 -> -2147483648L..2147483647L
            else -> null
        }
        return CommandParameter("arg"+(index+1),type,minimum=bounds?.first,maximum=bounds?.last,
            easyEnglish=if(bounds!=null) "Integer from "+bounds.first+" to "+bounds.last+"; device-specific limits unknown." else "Argument type: "+type.name,
            originalSignature=signature)
    }
    private fun command(syntax:String,effect:CommandEffect,description:String,evidence:CommandEvidence,transport:DiscoveryTransport):DiscoveredCommand {
        val args=Regex("<([^<>]{1,128})>").findAll(syntax).mapIndexed { i,m -> parameter(m.groupValues[1],i) }.toList()
        val words=syntax.substringBefore('<').trim().split(Regex("\\s+"))
        val groups=words.dropLast(1).takeIf { it.size<=8 && it.all { w -> w.matches(Regex("[A-Za-z0-9_-]{1,128}")) } }.orEmpty()
        return DiscoveredCommand(syntax,groups,args,description.ifBlank { "Purpose not verified; consult device documentation." },effect,listOf(evidence),transport)
    }
    /** Only explicit usage lines are recognized; arbitrary output is not a command listing. */
    fun parseUsage(response:String,session:UUID,transport:DiscoveryTransport,now:Instant=Instant.now()):List<DiscoveredCommand> {
        require(response.toByteArray(Charsets.UTF_8).size<=65536)
        val evidence=CommandEvidence(EvidenceTier.DETECTED,"Device usage listing",now,session)
        return response.lineSequence().map { it.trim() }.filter { it.startsWith("Usage: ",true) }
            .map { it.substring(7).trim() }
            .filter { it.length in 1..1024 && it.matches(Regex("[A-Za-z0-9_ <>.-]+")) }
            .distinct().take(512).map { command(it,CommandEffect.UNKNOWN,"Detected syntax; effects not verified.",evidence,transport) }.toList()
    }
    fun asciiToHex(text:String):String {
        require(text.length<=65536 && text.all { it.code<=127 })
        return text.toByteArray(Charsets.US_ASCII).joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
    }
    fun hexToAscii(hex:String):String {
        require(hex.length<=196608)
        val clean=hex.filterNot { it.isWhitespace() }
        require(clean.length%2==0 && clean.matches(Regex("[0-9a-fA-F]*")))
        val bytes=ByteArray(clean.length/2){clean.substring(it*2,it*2+2).toInt(16).toByte()}
        require(bytes.all { (it.toInt() and 255)<=127 })
        return bytes.toString(Charsets.US_ASCII)
    }
    fun explain(c:DiscoveredCommand):String = c.easyEnglish+" "+when(c.effect) {
        CommandEffect.READ -> "Catalogued as read-only; execution still requires policy approval."
        CommandEffect.WRITE -> "May modify the device; not eligible for automatic discovery."
        CommandEffect.UNKNOWN -> "Effects unknown; automatic execution blocked."
    }
    fun probe(adapter:ReadOnlyTransport,commands:List<DiscoveredCommand>,limits:DiscoveryLimits=DiscoveryLimits(),
              cancelled:()->Boolean={false}):List<ProbeResult> {
        check(running.compareAndSet(false,true)){"Discovery already running"}
        try {
            val end=System.nanoTime()+limits.sessionTimeoutMillis*1000000L
            val results=mutableListOf<ProbeResult>()
            for(c in commands.take(limits.maxProbes)) {
                if(cancelled() || !adapter.connected() || !adapter.authorized() || System.nanoTime()>=end) break
                if(c.effect!=CommandEffect.READ || c.transport!=adapter.transport) continue
                val wire=if(adapter.transport==DiscoveryTransport.FASTBOOT && c.syntax=="getvar product") "getvar:product" else c.syntax
                val allowed=when(adapter.transport) {
                    DiscoveryTransport.ADB -> SecurityPolicy.adbAllowed(wire)
                    DiscoveryTransport.FASTBOOT -> SecurityPolicy.fastbootAllowed(wire)
                    else -> false
                }
                if(!allowed) continue
                val deadline=minOf(end,System.nanoTime()+limits.probeTimeoutMillis*1000000L)
                val stop={cancelled() || !adapter.connected() || !adapter.authorized() || System.nanoTime()>=deadline}
                if(stop()) break
                val result=adapter.query(wire,deadline,limits.maxResponseBytes,stop)
                if(stop() || !result.completed || result.response.size>limits.maxResponseBytes) break
                results.add(result)
            }
            return results
        } finally { running.set(false) }
    }
    data class SerialProbe(val command: DiscoveredCommand, val confirmationToken: String)
    data class SerialDiscoveryResult(val exchange: SerialConsoleManager.ExchangeResult,
        val commands: List<DiscoveredCommand>)
    /** Only explicit, individually confirmed usage queries. Never execute discovered syntax
     * automatically or infer permission from a catalog's READ label. The manager consumes
     * the payload-specific token and enforces the existing USB/BLE authorization guards. */
    fun probeSerial(manager: SerialConsoleManager, target: CommandTargetBinding,
        currentBinding: () -> CommandTargetBinding?, probes: List<SerialProbe>,
        lineEnding: CommandLineEnding, limits: DiscoveryLimits = DiscoveryLimits(),
        cancelled: () -> Boolean = { false }): List<SerialDiscoveryResult> {
        require(target.transport in setOf(DiscoveryTransport.USB_SERIAL, DiscoveryTransport.BLE_UART))
        check(running.compareAndSet(false,true)) { "Discovery already running" }
        try {
            val end = System.nanoTime() + limits.sessionTimeoutMillis * 1000000L
            val results = mutableListOf<SerialDiscoveryResult>()
            val stop = { cancelled() || currentBinding() != target || System.nanoTime() >= end }
            for (probe in probes.take(limits.maxProbes)) {
                if (stop()) break
                val c = probe.command
                if (c.transport != target.transport || c.effect != CommandEffect.READ ||
                    c.parameters.isNotEmpty() || c.syntax !in setOf("help", "?", "custom ?")) continue
                val remaining = (end-System.nanoTime()) / 1000000L
                if (remaining <= 0) break
                val timeout = minOf(remaining, limits.probeTimeoutMillis)
                val payload = CommandPayloadPreview.fromAscii(c.syntax,lineEnding).bytes()
                val result = manager.executeRequest(target.authorizationIdentity,payload,
                    probe.confirmationToken,timeoutMillis=timeout,idleMillis=minOf(250L,timeout),
                    maxRxBytes=limits.maxResponseBytes,cancelled=stop)
                val complete = result.txSucceeded && result.rxBytes > 0 && !stop() &&
                    result.end in setOf(SerialConsoleManager.ResponseEnd.IDLE,SerialConsoleManager.ResponseEnd.DELIMITER)
                val detected = if (complete) {
                    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(result.rx)
                        .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
                    parseUsage(result.rx.toString(Charsets.US_ASCII),target.connectionSession,target.transport)
                        .map { it.copy(evidence=it.evidence.map { evidence -> evidence.copy(responseDigest=digest) }) }
                } else emptyList()
                results.add(SerialDiscoveryResult(result,detected))
                if (!complete) break
            }
            return results
        } finally { running.set(false) }
    }
    /** Build bounded nested groups from parsed usage paths; unknown effects stay unknown. */
    fun groupUsage(commands: List<DiscoveredCommand>): List<CommandGroup> {
        fun children(path: List<String>, entries: List<DiscoveredCommand>): List<CommandGroup> =
            entries.filter { it.groupPath.size > path.size && it.groupPath.take(path.size)==path }
                .groupBy { it.groupPath[path.size] }.entries.take(128).map { (name,items) ->
                    val next=path+name
                    CommandGroup(name,next,items.filter { it.groupPath==next }.take(512),children(next,items))
                }
        return children(emptyList(),commands.take(512))
    }
    private fun encode(c:DiscoveredCommand):JSONObject=JSONObject()
        .put("syntax",c.syntax).put("groupPath",JSONArray(c.groupPath)).put("effect",c.effect.name)
        .put("easyEnglish",c.easyEnglish).put("transport",c.transport.name)
        .put("parameters",JSONArray(c.parameters.map { p -> JSONObject().put("name",p.name).put("type",p.type.name)
            .put("required",p.required).put("minimum",p.minimum ?: JSONObject.NULL).put("maximum",p.maximum ?: JSONObject.NULL)
            .put("choices",JSONArray(p.choices)).put("easyEnglish",p.easyEnglish).put("originalSignature",p.originalSignature) }))
        .put("evidence",JSONArray(c.evidence.map { e -> JSONObject().put("tier",e.tier.name).put("source",e.source)
            .put("observedAtUtc",e.observedAtUtc?.toString() ?: JSONObject.NULL).put("sessionId",e.sessionId?.toString() ?: JSONObject.NULL)
            .put("responseDigest",e.responseDigest ?: JSONObject.NULL) }))
    private fun encodeGroup(g:CommandGroup):JSONObject=JSONObject().put("name",g.name).put("path",JSONArray(g.path))
        .put("easyEnglish",g.easyEnglish).put("commands",JSONArray(g.commands.map(::encode))).put("subgroups",JSONArray(g.subgroups.map(::encodeGroup)))
    /** Persist catalog metadata only, not raw responses or credentials. */
    fun save(root:File,identity:DeviceIdentity,profile:DiscoveredCommandProfile):File {
        require(profile.deviceFolder==identity.folderName)
        val journal=PersistentLoggingEngine(root,identity.folderName,profile.sessionId,utc={profile.createdAtUtc},identity=identity)
        check(journal.operation("Command profile save requested"))
        val base=File(root,"hardware-logs").canonicalFile
        val target=File(journal.diagnostics,"Discovered_Commands_"+UUID.randomUUID()+".json")
        check(target.canonicalFile.toPath().startsWith(base.toPath()))
        val data=JSONObject().put("schemaVersion",profile.schemaVersion).put("deviceFolder",profile.deviceFolder)
            .put("sessionId",profile.sessionId.toString()).put("transport",profile.transport.name)
            .put("createdAtUtc",profile.createdAtUtc.toString()).put("updatedAtUtc",profile.updatedAtUtc.toString())
            .put("protocolPackIds",JSONArray(profile.protocolPackIds)).put("groups",JSONArray(profile.groups.map(::encodeGroup)))
            .put("ungroupedCommands",JSONArray(profile.ungroupedCommands.map(::encode))).toString().toByteArray(Charsets.UTF_8)
        require(data.size<=1048576)
        val tmp=File.createTempFile("commands-",".tmp",journal.diagnostics)
        try {
            FileOutputStream(tmp).use { it.write(data);it.fd.sync() }
            check(!target.exists() && tmp.renameTo(target))
        } finally { tmp.delete() }
        journal.operation("Command profile saved")
        return target
    }
}
