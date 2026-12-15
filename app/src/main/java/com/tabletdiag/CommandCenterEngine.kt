package com.tabletdiag

import android.content.Context
import android.hardware.usb.UsbDevice
import java.time.Instant
import java.util.UUID
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class CommandCenterEngine {
    fun search(commands:List<DiscoveredCommand>,filter:CommandCatalogFilter)=commands.filter(filter::matches)
    fun groups(commands:List<DiscoveredCommand>)=commands.groupBy { it.groupPath }
    fun validate(spec:CommandParameter,value:String):CommandParameterInput {
        require(value.length<=4096)
        fun result(state:CommandInputState,message:String)=CommandParameterInput(spec,value,state,message)
        if(value.isEmpty()) return result(if(spec.required) CommandInputState.EMPTY else CommandInputState.VALID,"No value")
        if(!value.matches(Regex("[A-Za-z0-9_./:+,-]+"))) return result(CommandInputState.INVALID,"Unsupported argument characters")
        val bounds=when(spec.type) {
            ParameterType.UINT8 -> 0L..255L
            ParameterType.UINT16 -> 0L..65535L
            ParameterType.UINT32 -> 0L..4294967295L
            ParameterType.INT8 -> -128L..127L
            ParameterType.INT16 -> -32768L..32767L
            ParameterType.INT32 -> -2147483648L..2147483647L
            else -> null
        }
        val valid=if(bounds!=null) {
            val n=value.toLongOrNull()
            n!=null && n in bounds && (spec.minimum==null || n>=spec.minimum) && (spec.maximum==null || n<=spec.maximum)
        } else when(spec.type) {
            ParameterType.BOOLEAN -> value in listOf("true","false","0","1")
            ParameterType.HEX -> value.length%2==0 && value.matches(Regex("[0-9A-Fa-f]+"))
            ParameterType.ENUM -> value in spec.choices
            ParameterType.STRING -> true
            else -> return result(CommandInputState.UNVERIFIED,"Unknown argument type")
        }
        return result(if(valid) CommandInputState.VALID else CommandInputState.INVALID,
            if(valid) "Syntax valid; device-specific safety not established" else "Invalid argument")
    }
    fun preview(selection:CommandCenterSelection):CommandPayloadPreview {
        val inputs=selection.inputs.map { validate(it.spec,it.value) }
        require(inputs.all { it.state==CommandInputState.VALID && it.value.isNotEmpty() })
        var index=0
        val text=Regex("<[^<>]+>").replace(selection.command.syntax) {
            require(index<inputs.size);inputs[index++].value
        }
        require(index==inputs.size && '<' !in text && '>' !in text)
        return CommandPayloadPreview.fromAscii(text,selection.lineEnding)
    }
    fun hex(bytes:ByteArray):String {
        require(bytes.size<=65536)
        return bytes.joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
    }
    fun decodeHex(value:String):ByteArray {
        require(value.length<=196608)
        val clean=value.filterNot { it.isWhitespace() }
        require(clean.length%2==0 && clean.matches(Regex("[0-9a-fA-F]*")) && clean.length<=131072)
        return ByteArray(clean.length/2) { clean.substring(it*2,it*2+2).toInt(16).toByte() }
    }
    private val running=AtomicBoolean(false)
    /** Ephemeral display result. Do not persist raw RX or include it in standard exports. */
    class SerialCommandResult(val response: CommandDeviceResponse,
        val transmittedByteCount: Int, val txSucceeded: Boolean,
        val deliveryUncertain: Boolean, val end: SerialConsoleManager.ResponseEnd?,
        bytes: ByteArray) {
        private val captured = bytes.copyOf()
        val receivedByteCount: Int get() = captured.size
        fun rxBytes(): ByteArray = captured.copyOf()
        val ascii: String get() = buildString {
            for (b in captured) {
                val n=b.toInt() and 255
                when {
                    n==10 || n==13 || n==9 || n in 32..126 -> append(n.toChar())
                    else -> append('.')
                }
            }
        }
        val hex: String get() = captured.joinToString(" ") { "%02X".format(Locale.ROOT,it.toInt() and 255) }
    }
    /** Caller supplies an explicit, single-use confirmation for the exact preview bytes.
     * The shared manager enforces the real transport gates; no token is minted here. */
    fun executeSerial(manager: SerialConsoleManager, request: CommandExecutionRequest,
        currentBinding: () -> CommandTargetBinding?, confirmationToken: String,
        timeoutMillis: Long = 5000, idleMillis: Long = 250, delimiter: ByteArray? = null,
        maxRxBytes: Int = 65536, cancelled: () -> Boolean = { false }): SerialCommandResult {
        require(request.target.transport in setOf(DiscoveryTransport.USB_SERIAL,DiscoveryTransport.BLE_UART))
        require(timeoutMillis in 1..60000 && idleMillis in 1..timeoutMillis && maxRxBytes in 1..65536)
        require(delimiter == null || delimiter.size in 1..256)
        check(running.compareAndSet(false,true)) { "Command already running" }
        val start=Instant.now()
        var exchange: SerialConsoleManager.ExchangeResult?=null
        var state=CommandResponseState.FAILED
        try {
            val target=request.target
            if(cancelled()) state=CommandResponseState.CANCELLED
            else if(currentBinding()!=target) state=CommandResponseState.DISCONNECTED
            else {
                val payload=request.preview.bytes()
                try {
                    val result=manager.executeRequest(target.authorizationIdentity,payload,confirmationToken,
                        timeoutMillis=timeoutMillis,idleMillis=idleMillis,delimiter=delimiter,
                        maxRxBytes=maxRxBytes,cancelled={cancelled() || currentBinding()!=target})
                    exchange=result
                    state=when {
                        currentBinding()!=target -> CommandResponseState.DISCONNECTED
                        result.end==SerialConsoleManager.ResponseEnd.DISCONNECTED -> CommandResponseState.DISCONNECTED
                        result.end==SerialConsoleManager.ResponseEnd.CANCELLED -> CommandResponseState.CANCELLED
                        result.end==SerialConsoleManager.ResponseEnd.TIMEOUT -> CommandResponseState.TIMED_OUT
                        !result.txSucceeded -> CommandResponseState.FAILED
                        result.end==SerialConsoleManager.ResponseEnd.IDLE ||
                            result.end==SerialConsoleManager.ResponseEnd.DELIMITER -> CommandResponseState.COMPLETED
                        else -> CommandResponseState.FAILED
                    }
                } finally { payload.fill(0) }
            }
        } catch(_:SecurityException) {
            state=CommandResponseState.AUTHORIZATION_DENIED
        } catch(_:Exception) {
            state=if(cancelled()) CommandResponseState.CANCELLED else CommandResponseState.FAILED
        } finally { running.set(false) }
        val observed=exchange?.rx ?: ByteArray(0)
        val digest=if(observed.isEmpty()) null else java.security.MessageDigest.getInstance("SHA-256")
            .digest(observed).joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
        val tx=exchange?.txBytes ?: 0
        val response=CommandDeviceResponse(request.requestId,request.target,start,maxOf(start,Instant.now()),
            state,observed.size,digest,"Serial command: "+state.name+"; confirmed TX="+tx+
                "; captured RX="+observed.size,exchange?.end==SerialConsoleManager.ResponseEnd.LIMIT)
        return SerialCommandResult(response,tx,exchange?.txSucceeded==true,
            exchange?.deliveryUncertain==true,exchange?.end,observed)
    }
    /** Coordinator-bound serial entry point. The request must name the exact
     * attachment, session and transport; the manager still consumes confirmation. */
    fun executeActiveSerial(coordinator: StudioBox25Coordinator,
        active: StudioBox25Coordinator.LiveBinding, request: CommandExecutionRequest,
        confirmationToken: String, timeoutMillis: Long=5000, idleMillis: Long=250,
        delimiter: ByteArray?=null, maxRxBytes: Int=65536,
        cancelled: () -> Boolean={false}): SerialCommandResult {
        val expected=when(active.transport) {
            StudioBox25Coordinator.Transport.USB_SERIAL -> DiscoveryTransport.USB_SERIAL
            StudioBox25Coordinator.Transport.BLE -> DiscoveryTransport.BLE_UART
            else -> error("Serial command unavailable for this interface")
        }
        require(request.target.transport==expected)
        require(request.target.connectionSession==active.scope.sessionId &&
            request.target.deviceFolder==active.scope.identity.folderName)
        check(coordinator.currentBinding(active)) { "Session disconnected" }
        val manager=coordinator.serialManager(active)
        val result=executeSerial(manager,request,
            { if(coordinator.currentBinding(active)) request.target else null },
            confirmationToken,timeoutMillis,idleMillis,delimiter,maxRxBytes,cancelled)
        coordinator.recordTransport(active,result.response.state==CommandResponseState.COMPLETED)
        return result
    }

    /** Wire counts include protocol framing; display bytes are bounded response
     * payloads, not a wire dump. Null means no transport measurement available. */
    data class NativeCommandResult(val response: CommandDeviceResponse,
        val transmittedByteCount: Int?=null, val receivedByteCount: Int?=null,
        val ascii: String?=null, val hex: String?=null,
        val exactTransmittedByteCount: Long?=transmittedByteCount?.toLong(),
        val exactReceivedByteCount: Long?=receivedByteCount?.toLong(),
        val responseTruncated: Boolean=false,
        val authenticationBytesExcluded: Boolean=false)

    fun executeActiveNative(coordinator: StudioBox25Coordinator,
        active: StudioBox25Coordinator.LiveBinding, context: Context,
        hw: UsbHardwareManager, device: UsbDevice, request: CommandExecutionRequest,
        cancelled: () -> Boolean={false}): NativeCommandResult {
        val expected=when(active.transport) {
            StudioBox25Coordinator.Transport.ADB -> DiscoveryTransport.ADB
            StudioBox25Coordinator.Transport.FASTBOOT -> DiscoveryTransport.FASTBOOT
            else -> error("Native command unavailable for this interface")
        }
        require(request.target.transport==expected &&
            request.target.connectionSession==active.scope.sessionId &&
            request.target.deviceFolder==active.scope.identity.folderName &&
            request.target.authorizationIdentity==WriteGate.identity(device))
        check(coordinator.currentBinding(active)) { "Session disconnected" }
        check(if(expected==DiscoveryTransport.ADB) hw.supportsAdb(device) else hw.supportsFastboot(device)) {
            "Requested native interface unavailable"
        }
        val result=executeMeasured(context,hw,device,request,
            { if(coordinator.currentBinding(active)) request.target else null },cancelled,
            active.scope.logger)
        coordinator.recordTransport(active,result.response.state==CommandResponseState.COMPLETED)
        return result
    }

    /** Only existing policy-approved USB diagnostics are enabled here.
     * Existing bulk transport logs actual wire bytes, including sensitive-packet redaction.
     * No generic write, serial, BLE or programming path is introduced. */
    fun execute(context:Context,hw:UsbHardwareManager,device:UsbDevice,
                request:CommandExecutionRequest,currentBinding:()->CommandTargetBinding?,
                cancelled:()->Boolean={false}, sharedJournal:PersistentLoggingEngine?=null):CommandDeviceResponse =
        executeMeasured(context,hw,device,request,currentBinding,cancelled,sharedJournal).response

    private fun executeMeasured(context:Context,hw:UsbHardwareManager,device:UsbDevice,
                request:CommandExecutionRequest,currentBinding:()->CommandTargetBinding?,
                cancelled:()->Boolean, sharedJournal:PersistentLoggingEngine?):NativeCommandResult {
        var snapshot:UsbBulkTransport.TransferSnapshot?=null
        check(running.compareAndSet(false,true)) { "Command already running" }
        val start=Instant.now()
        var state=CommandResponseState.FAILED
        try {
            val target=request.target
            fun connected()=hw.devices().any { WriteGate.identity(it)==WriteGate.identity(device) } &&
                hw.usb.hasPermission(device)
            fun bound()=currentBinding()==target && target.authorizationIdentity==WriteGate.identity(device) &&
                hw.identify(device).folderName==target.deviceFolder
            if(cancelled()) state=CommandResponseState.CANCELLED
            else if(!connected() || !bound()) state=CommandResponseState.DISCONNECTED
            else {
                val identity=hw.identify(device)
                val journal=sharedJournal ?: PersistentLoggingEngine(context.noBackupFilesDir,WriteGate.identity(device),target.connectionSession,identity=identity)
                val command=request.command
                val wire=when(target.transport) {
                    DiscoveryTransport.ADB -> command.syntax
                    DiscoveryTransport.FASTBOOT -> if(command.syntax=="getvar product") "getvar:product" else command.syntax
                    else -> ""
                }
                val allowed=command.effect==CommandEffect.READ && command.parameters.isEmpty() &&
                    request.preview.ascii==command.syntax && request.preview.lineEnding==CommandLineEnding.NONE &&
                    when(target.transport) {
                        DiscoveryTransport.ADB -> SecurityPolicy.adbAllowed(wire)
                        DiscoveryTransport.FASTBOOT -> SecurityPolicy.fastbootAllowed(wire)
                        else -> false
                    }
                if(!allowed) {
                    // Do not issue or consume a confirmation automatically. Existing
                    // guarded programming controls remain the only active write path.
                    state=CommandResponseState.AUTHORIZATION_DENIED
                    journal.operation("Command Center blocked unsupported or non-policy command")
                } else if(!journal.operation("Command Center diagnostic requested")) {
                    state=CommandResponseState.FAILED
                } else {
                    val protocol=if(target.transport==DiscoveryTransport.ADB) 1 else 3
                    check(if(protocol==1) hw.supportsAdb(device) else hw.supportsFastboot(device))
                    check((0 until device.interfaceCount).any { i -> device.getInterface(i).let {
                        it.interfaceClass==255 && it.interfaceSubclass==66 && it.interfaceProtocol==protocol
                    } })
                    if(cancelled() || !connected() || !bound()) {
                        state=if(cancelled()) CommandResponseState.CANCELLED else CommandResponseState.DISCONNECTED
                    } else {
                        val connection=hw.open(device)
                        try {
                            UsbBulkTransport(context,connection,device,protocol).use { transport ->
                                check(!cancelled() && connected() && bound())
                                val output:(String)->Unit={
                                    check(!cancelled() && connected() && bound()) { "Command target changed or cancelled" }
                                    // Raw bytes are logged by UsbBulkTransport, not reconstructed
                                    // from decoded strings. Do not duplicate secret-bearing output.
                                }
                                try {
                                    if(protocol==1) transport.adbShell(wire,output)
                                    else transport.fastboot(wire,log=output)
                                } finally { snapshot=transport.transferSnapshot() }
                            }
                        } finally { connection.close() }
                        state=when {
                            cancelled() -> CommandResponseState.CANCELLED
                            !connected() || !bound() -> CommandResponseState.DISCONNECTED
                            else -> CommandResponseState.COMPLETED
                        }
                    }
                    journal.operation("Command Center diagnostic state "+state.name)
                }
            }
        } catch(e:Exception) {
            state=when { cancelled() -> CommandResponseState.CANCELLED; currentBinding()!=request.target -> CommandResponseState.DISCONNECTED; e is SecurityException -> CommandResponseState.AUTHORIZATION_DENIED; else -> CommandResponseState.FAILED }
        } finally { running.set(false) }
        val measured=snapshot
        val bytes=measured?.response ?: byteArrayOf()
        val digest=if(bytes.isEmpty()) null else java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
        val summary="Command Center: "+state.name+
            (measured?.let { "; wire TX="+it.transmittedByteCount+"; wire RX="+it.receivedByteCount+
                "; captured response="+bytes.size+(if(it.responseTruncated) " (truncated)" else "") } ?: "; wire counts unavailable")
        val response=CommandDeviceResponse(request.requestId,request.target,start,maxOf(start,Instant.now()),
            state,bytes.size,digest,summary,measured?.responseTruncated==true)
        fun legacyCount(n:Long?)=n?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        val display=measured?.let { buildString {
            for(b in bytes) { val n=b.toInt() and 255
                append(if(n==9 || n==10 || n==13 || n in 32..126) n.toChar() else '.')
            }
        } }
        return NativeCommandResult(response,legacyCount(measured?.transmittedByteCount),
            legacyCount(measured?.receivedByteCount),display,measured?.let { hex(bytes) },
            measured?.transmittedByteCount,measured?.receivedByteCount,
            measured?.responseTruncated==true,measured?.authenticationBytesExcluded==true)
    }
}
