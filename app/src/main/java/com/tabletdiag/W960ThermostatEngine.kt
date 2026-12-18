package com.tabletdiag

import android.content.Context
import android.hardware.usb.UsbDevice
import java.time.Instant
import java.security.MessageDigest
import java.util.Locale

class W960ThermostatEngine {
    private val diagnosticAllowlist=setOf("custom CheckVersion","custom usbConfigGet","custom ?",
        "plugin ota-bootload info","plugin ota-storage-common storage-info","plugin ota-storage-common printImages")
    private val liveQueries=setOf("custom CheckVersion","custom usbConfigGet","custom readSN","custom CheckSHTC3")
    fun catalog(context:Context):List<W960Tool> =
        CommandDiscoveryEngine().load(context).filter { it.id=="vtech-w960" }.flatMap { pack ->
            pack.commands.map { c ->
                val group=when {
                    c.syntax.contains("set",true) -> W960ToolGroup.SETPOINT_CONFIG
                    c.syntax.contains("Oled",true) || c.syntax.contains("LCD",true) -> W960ToolGroup.LCD_DIAGNOSTICS
                    c.syntax.contains("Temperature",true) || c.syntax.contains("SHTC3",true) -> W960ToolGroup.SENSOR_DIAGNOSTICS
                    else -> W960ToolGroup.DEVICE_INFO
                }
                W960Tool(group,c,W960Evidence(W960EvidenceTier.DOCUMENTED,
                    c.evidence.firstOrNull()?.source ?: "Bundled catalog"),researchOnly=true)
            }
        } + (diagnosticAllowlist + liveQueries).sorted().map { syntax ->
            val group=when { syntax.startsWith("plugin ") -> W960ToolGroup.FIRMWARE_OTA; syntax=="custom CheckSHTC3" -> W960ToolGroup.SENSOR_DIAGNOSTICS; else -> W960ToolGroup.DEVICE_INFO }
            W960Tool(group,DiscoveredCommand(syntax,effect=CommandEffect.READ,transport=DiscoveryTransport.USB_SERIAL),
                W960Evidence(W960EvidenceTier.UNVERIFIED_RESEARCH,"Historical command candidate; current session not verified"),researchOnly=false)
        }

    fun setpointDecision(target:W960Target,proposal:W960SetpointProposal,bounds:W960OperatingBounds?) =
        proposal.assess(target,bounds)

    /** Accept only explicit labelled, unit-bearing fields from a bounded response.
     * Actual W960T sensor output grammar has not yet been verified. Parsed fields
     * are observations, not proof of command execution or calibrated measurements. */
    fun parseTelemetry(target:W960Target,raw:ByteArray,connected:Boolean,now:Instant=Instant.now()):W960Telemetry {
        if(!connected || target.state!=W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
            return W960Telemetry(target)
        require(raw.size<=65536)
        val session=target.binding?.connectionSession ?: return W960Telemetry(target)
        val text=raw.toString(Charsets.US_ASCII)
        val pattern=Regex("^(Temperature|Humidity|Heating setpoint|Cooling setpoint)\\s*[:=]\\s*(-?[0-9]{1,5}(?:\\.[0-9]{1,4})?)\\s*(C|F|%RH)$",RegexOption.IGNORE_CASE)
        val evidence=W960Evidence(W960EvidenceTier.OBSERVED,"Explicit labelled serial response",now,session,digest(raw))
        val readings=text.lineSequence().mapNotNull { line ->
            val m=pattern.matchEntire(line.trim()) ?: return@mapNotNull null
            val kind=when(m.groupValues[1].lowercase(Locale.ROOT)) {
                "temperature" -> W960TelemetryKind.TEMPERATURE
                "humidity" -> W960TelemetryKind.HUMIDITY
                "heating setpoint" -> W960TelemetryKind.HEATING_SETPOINT
                else -> W960TelemetryKind.COOLING_SETPOINT
            }
            val unit=when(m.groupValues[3].uppercase(Locale.ROOT)) {
                "C" -> W960Unit.CELSIUS
                "F" -> W960Unit.FAHRENHEIT
                else -> W960Unit.PERCENT_RELATIVE_HUMIDITY
            }
            val value=m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            runCatching { W960Reading(kind,value,unit,now,evidence) }.getOrNull()
        }.toList().groupBy { it.kind }.values.filter { it.size==1 }.map { it.single() }
        return W960Telemetry(target,readings)
    }
    private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }

    class PreparedDiagnostic internal constructor(val target:CommandTargetBinding,val preview:CommandPayloadPreview) {
        val action:String get()=PayloadAction.serial(preview.bytes())
    }
    /** Preparation only; no serial send or automatic confirmation. Native policy
     * does not authorize serial. Only the existing guarded serial path may send,
     * after actual port/session binding is implemented. */
    fun prepareDiagnostic(target:W960Target,syntax:String):PreparedDiagnostic {
        require(target.state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
        require(syntax in diagnosticAllowlist || syntax in liveQueries)
        check(!SecurityPolicy.nativeAllowed("serial",listOf(syntax)))
        return PreparedDiagnostic(requireNotNull(target.binding),CommandPayloadPreview.fromAscii(syntax,CommandLineEnding.LF))
    }
    /** Live diagnostic result for transient UI display; serial numbers and raw RX
     * must not be persisted in standard exports. No target promotion from USB VID/PID. */
    data class LiveDiagnostic(val result: CommandCenterEngine.SerialCommandResult,
        val telemetry: W960Telemetry)
    private val liveCenter=CommandCenterEngine()
    private var observedBinding: StudioBox25Coordinator.LiveBinding? = null
    private var observedTarget: W960Target? = null

    private fun commandBinding(active: StudioBox25Coordinator.LiveBinding, authorizationIdentity: String) =
        CommandTargetBinding(active.scope.identity.folderName, authorizationIdentity,
            active.scope.sessionId, DiscoveryTransport.USB_SERIAL)

    /** A version response must explicitly identify the downstream model and firmware.
     * The accepted labelled grammar is conservative and still requires hardware validation.
     * An echo, bridge descriptor, partial response or generic version is insufficient. */
    internal fun identifyVersion(candidate: W960Target, result: CommandCenterEngine.SerialCommandResult): W960Target {
        val binding = candidate.binding ?: return candidate
        if (!candidate.isCp210xBridge || result.response.target != binding ||
            result.response.state != CommandResponseState.COMPLETED || !result.txSucceeded ||
            result.deliveryUncertain || result.end !in setOf(SerialConsoleManager.ResponseEnd.IDLE, SerialConsoleManager.ResponseEnd.DELIMITER)) return candidate
        val raw = result.rxBytes()
        if (raw.isEmpty() || raw.size > 65536) return candidate
        val captured = ProtocolResponseValidator().capturedW960Version(raw)
        if (captured != null) {
            val version = captured.value ?: return candidate
            return candidate.copy(state=W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE,
                downstreamModel="W960T MG12 Zigbee", firmwareVersion=version,
                evidence=listOf(W960Evidence(W960EvidenceTier.EXECUTION_VERIFIED,
                    "Captured W960T command acknowledgement and model prompt in completed version exchange",
                    result.response.endedAtUtc,binding.connectionSession,captured.responseSha256)))
        }
        val lines = raw.toString(Charsets.US_ASCII).lineSequence().map { it.trim() }.toList()
        val models = lines.mapNotNull { Regex("^(?:Model|Device model)\\s*[:=]\\s*(.+)$", RegexOption.IGNORE_CASE).matchEntire(it)?.groupValues?.get(1) }
        val versions = lines.mapNotNull { Regex("^(?:Firmware|Firmware version)\\s*[:=]\\s*([0-9][A-Za-z0-9._-]{0,63})$", RegexOption.IGNORE_CASE).matchEntire(it)?.groupValues?.get(1) }
        if (models.size != 1 || !models.single().equals("W960T MG12 Zigbee",true) || versions.size != 1) return candidate
        return candidate.copy(state=W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE,
            downstreamModel="W960T MG12 Zigbee", firmwareVersion=versions.single(),
            evidence=listOf(W960Evidence(W960EvidenceTier.EXECUTION_VERIFIED,
                "Explicit model and firmware fields in completed version exchange",
                result.response.endedAtUtc,binding.connectionSession,digest(raw))))
    }

    /** The caller supplies the actual USB authorization identity and single-use token.
     * No new token is issued here. Observations never survive a transport generation. */
    @Synchronized fun activeTarget(coordinator: StudioBox25Coordinator,
        active: StudioBox25Coordinator.LiveBinding, authorizationIdentity: String): W960Target {
        if (!coordinator.currentBinding(active) || active.transport != StudioBox25Coordinator.Transport.USB_SERIAL) {
            observedBinding=null; observedTarget=null
            return W960Target()
        }
        val identity=active.scope.identity
        val binding=commandBinding(active,authorizationIdentity)
        if(observedBinding === active && observedTarget?.binding == binding) return observedTarget!!
        observedBinding=active
        return W960Target(binding,identity.vendorId,identity.productId,
            W960TargetState.SERIAL_BRIDGE_ONLY).also { observedTarget=it }
    }

    fun executeActiveDiagnostic(coordinator: StudioBox25Coordinator,
        active: StudioBox25Coordinator.LiveBinding, authorizationIdentity: String,
        syntax: String, confirmationToken: String, timeoutMillis: Long=5000,
        cancelled: () -> Boolean={false}): LiveDiagnostic {
        val target=activeTarget(coordinator,active,authorizationIdentity)
        require(target.isCp210xBridge && target.binding != null)
        val binding=requireNotNull(target.binding)
        val manager=coordinator.serialManager(active)
        val diagnostic=executeDiagnostic(manager,target,syntax,
            { if(coordinator.currentBinding(active)) binding else null },confirmationToken,
            timeoutMillis,cancelled)
        val valid=coordinator.currentBinding(active) && !cancelled()
        val updated=if(valid && syntax=="custom CheckVersion") identifyVersion(target,diagnostic.result) else target
        synchronized(this) {
            if(valid && observedBinding === active && coordinator.currentBinding(active)) observedTarget=updated
            else if(observedBinding === active) { observedBinding=null; observedTarget=null }
        }
        coordinator.recordTransport(active,valid && diagnostic.result.response.state==CommandResponseState.COMPLETED)
        return if(!valid) LiveDiagnostic(diagnostic.result,W960Telemetry(W960Target()))
            else if(syntax=="custom CheckVersion") LiveDiagnostic(diagnostic.result,W960Telemetry(updated))
            else diagnostic
    }
    fun executeDiagnostic(manager: SerialConsoleManager,target: W960Target,syntax: String,
        currentBinding: () -> CommandTargetBinding?,confirmationToken: String,
        timeoutMillis: Long = 5000,cancelled: () -> Boolean = { false }): LiveDiagnostic {
        require(syntax in liveQueries)
        val binding=requireNotNull(target.binding)
        require(binding.transport==DiscoveryTransport.USB_SERIAL)
        // Permit an explicitly confirmed version query for a candidate, but never
        // infer downstream identity or display thermostat telemetry from a bridge alone.
        require(target.state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE ||
            (syntax=="custom CheckVersion" && target.state in setOf(W960TargetState.SERIAL_BRIDGE_ONLY,W960TargetState.DOWNSTREAM_CANDIDATE)))
        check(!SecurityPolicy.nativeAllowed("serial",listOf(syntax)))
        val preview=CommandPayloadPreview.fromAscii(syntax,CommandLineEnding.LF)
        val command=DiscoveredCommand(syntax,effect=CommandEffect.READ,transport=DiscoveryTransport.USB_SERIAL)
        val request=CommandExecutionRequest(binding,command,preview)
        val result=liveCenter.executeSerial(manager,request,currentBinding,confirmationToken,
            timeoutMillis=timeoutMillis,idleMillis=minOf(250L,timeoutMillis),cancelled=cancelled)
        val valid=result.response.state==CommandResponseState.COMPLETED && result.txSucceeded &&
            result.receivedByteCount>0 && currentBinding()==binding && !cancelled() &&
            syntax=="custom CheckSHTC3"
        val telemetry=if(valid) parseTelemetry(target,result.rxBytes(),true,result.response.endedAtUtc)
            else W960Telemetry(target)
        return LiveDiagnostic(result,telemetry)
    }
    /** Called only from an explicit user confirmation action, after a future
     * serial adapter establishes actual port identity. No token issued here
     * until that adapter exists; never bypass the existing serial guard. */
    fun checkPreparation(context:Context,hw:UsbHardwareManager,device:UsbDevice,
                         prepared:PreparedDiagnostic,currentBinding:CommandTargetBinding):Boolean {
        if(prepared.target!=currentBinding || currentBinding.authorizationIdentity!=WriteGate.identity(device) ||
            !hw.devices().any { WriteGate.identity(it)==currentBinding.authorizationIdentity } ||
            !hw.usb.hasPermission(device) || hw.identify(device).folderName!=currentBinding.deviceFolder) return false
        return runCatching {
            WriteGate.checkDevice(context,device)
            val journal=PersistentLoggingEngine(context.noBackupFilesDir,WriteGate.identity(device),
                currentBinding.connectionSession,identity=hw.identify(device))
            check(journal.operation("W960 diagnostic prepared; serial adapter confirmation integration pending"))
            // Confirmation.issue and consume must occur in the explicit confirmation
            // and actual serial send paths respectively, not during preparation.
            false
        }.getOrDefault(false)
    }
}
