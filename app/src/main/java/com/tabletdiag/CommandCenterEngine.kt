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
    /** Only existing policy-approved USB diagnostics are enabled here.
     * Existing bulk transport logs actual wire bytes, including sensitive-packet redaction.
     * No generic write, serial, BLE or programming path is introduced. */
    fun execute(context:Context,hw:UsbHardwareManager,device:UsbDevice,
                request:CommandExecutionRequest,currentBinding:()->CommandTargetBinding?,
                cancelled:()->Boolean={false}):CommandDeviceResponse {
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
                val journal=PersistentLoggingEngine(context.noBackupFilesDir,WriteGate.identity(device),target.connectionSession,identity=identity)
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
                                if(protocol==1) transport.adbShell(wire,output)
                                else transport.fastboot(wire,log=output)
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
            state=if(cancelled()) CommandResponseState.CANCELLED else CommandResponseState.FAILED
        } finally { running.set(false) }
        // Existing backend does not expose exact aggregate RX count or digest.
        // Zero here means no response bytes captured by this engine, not zero wire bytes.
        return CommandDeviceResponse(request.requestId,request.target,start,maxOf(start,Instant.now()),state,0,
            sanitizedSummary="Command Center: "+state.name+"; raw transport journal separate")
    }
}
