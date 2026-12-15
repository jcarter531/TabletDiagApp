package com.tabletdiag

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** UI selections are opaque identifiers, never raw commands or authorization tokens. */
object DynamicDeviceControlInterface {
    data class Selection(val operationId: String, val choiceId: String? = null)
    data class Control(val operation: IntelligenceOperation, val available: Boolean, val notice: String)

    fun controls(record: DeviceIntelligenceRecord?, executableIds: Set<String>): List<Control> =
        record?.operations.orEmpty().map { op ->
            val verified = op.hasExecutionEvidence
            val available = verified && op.control.operationId in executableIds &&
                op.control.effect != IntelligenceEffect.UNKNOWN
            Control(op,available,when {
                op.needsRevalidation -> "Current-session revalidation required"
                !verified -> "Passive or unverified candidate — execution unavailable"
                !available -> "Execution evidence recorded; live capability unavailable"
                op.control.requiresConfirmation -> "Verified operation; explicit confirmation required"
                else -> "Execution verified; existing transport guards still apply"
            })
        }

    /** Caller supplies only currently bound, policy-approved executable IDs.
     * onRequest must resolve opaque IDs against the current session and obtain any
     * required confirmation before I/O. UI availability is not authorization. */
    @Composable
    fun Render(coordinator: StudioBox26Coordinator,
        snapshot: DeviceIntelligenceDatabase.Snapshot?,
        executableIds: Set<String>,
        response: AutomaticResponseDecoder.Result?,
        busy: Boolean,
        onRequest: (Selection) -> Unit,
        modifier: Modifier = Modifier) {
        Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Device intelligence",style=MaterialTheme.typography.titleLarge)
            val entries = controls(snapshot?.record,executableIds)
            if (entries.isEmpty()) Text("No verified device operations available. Connect a supported device and establish its capabilities.")
            entries.forEach { entry ->
                val op=entry.operation
                val spec=op.control
                key(snapshot?.record?.deviceFolder,snapshot?.record?.firmwareSha256,snapshot?.record?.runtimeIdentity,spec.operationId) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(spec.label,style=MaterialTheme.typography.titleMedium)
                            Text(spec.description)
                            Text(entry.notice,style=MaterialTheme.typography.bodySmall)
                            Text("Evidence: "+op.evidence.map { it.tier.name }.distinct().joinToString())
                            val enabled=entry.available && !busy
                            val request: (String?) -> Unit = { choice ->
                                val current=coordinator.refresh()?.record
                                val latest=controls(current,coordinator.executableOperationIds()).firstOrNull {
                                    it.operation.control.operationId==spec.operationId
                                }
                                if (current?.deviceFolder==snapshot?.record?.deviceFolder &&
                                    current?.firmwareSha256==snapshot?.record?.firmwareSha256 &&
                                    current?.runtimeIdentity==snapshot?.record?.runtimeIdentity &&
                                    latest?.available==true && latest.operation==op &&
                                    (if(spec.kind==IntelligenceControlKind.BUTTON) choice==null
                                     else spec.choices.any { it.id==choice }))
                                    onRequest(Selection(spec.operationId,choice))
                            }
                            when(spec.kind) {
                                IntelligenceControlKind.BUTTON ->
                                    Button(enabled=enabled,onClick={ request(null) }) { Text(spec.label) }
                                IntelligenceControlKind.DROPDOWN -> {
                                    var expanded by remember { mutableStateOf(false) }
                                    var selected by remember { mutableStateOf<String?>(null) }
                                    Box {
                                        OutlinedButton(enabled=enabled,onClick={ expanded=true }) {
                                            Text(spec.choices.firstOrNull { it.id==selected }?.label ?: "Select value")
                                        }
                                        DropdownMenu(expanded=expanded && enabled,onDismissRequest={ expanded=false }) {
                                            spec.choices.forEach { choice ->
                                                DropdownMenuItem(text={ Text(choice.label) },onClick={
                                                    selected=choice.id; expanded=false
                                                })
                                            }
                                        }
                                    }
                                    Button(enabled=enabled && selected!=null,onClick={ request(selected) }) { Text("Apply selection") }
                                }
                                IntelligenceControlKind.SWITCH -> {
                                    // This is a pending selection, not a claim about actual device state.
                                    var selected by remember { mutableStateOf<Boolean?>(null) }
                                    Text("Current device state not established")
                                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                        Text(spec.choices[0].label)
                                        Switch(checked=selected==true,enabled=enabled,onCheckedChange={ selected=it })
                                        Text(spec.choices[1].label)
                                    }
                                    Button(enabled=enabled && selected!=null,onClick={
                                        selected?.let { request(spec.choices[if(it) 1 else 0].id) }
                                    }) { Text("Apply selected state") }
                                }
                            }
                        }
                    }
                }
            }
            response?.let { ResponseCard(it) }
        }
    }

    @Composable
    fun ResponseCard(response: AutomaticResponseDecoder.Result) {
        var showRaw by remember(response) { mutableStateOf(false) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Device response",style=MaterialTheme.typography.titleMedium)
                Text("Format: "+response.format.name+" · "+response.record.state.name)
                Text("Received: "+response.record.receivedBytes+" bytes; unknown: "+response.record.unknownBytes)
                if(response.record.truncated) Text("Incomplete response")
                response.record.fields.forEach { field ->
                    Text(field.label,style=MaterialTheme.typography.labelMedium)
                    Text(listOfNotNull(field.value,field.unit).joinToString(" "))
                    Text("Confidence: "+field.confidence.name,style=MaterialTheme.typography.bodySmall)
                }
                response.record.limitations.forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
                if(response.rawViewSuppressed) Text("Raw response suppressed")
                else {
                    OutlinedButton(onClick={ showRaw=!showRaw }) { Text(if(showRaw) "Hide raw bytes" else "View raw bytes") }
                    if(showRaw) {
                        val bytes=response.rawBytes()
                        Text(bytes.take(256).joinToString(" ") { "%02X".format(it.toInt() and 255) })
                        if(bytes.size>256) Text("Showing first 256 of "+bytes.size+" bytes")
                    }
                }
            }
        }
    }
}


/** Runtime-only mapping. The trusted backend must supply actual execution evidence
 * for each exact selection; this registry neither probes nor grants authorization.
 * Live state is checked on every access, including after formatting. */
class VerifiedOperationRegistry internal constructor(
    private val activeSession: () -> GuardedTransportSession?,
    private val currentRecord: () -> DeviceIntelligenceRecord?
) {
    /** Transitional Android adapter; registry validation itself uses the session contract. */
    constructor(transport: StudioBox25Coordinator, currentRecord: () -> DeviceIntelligenceRecord?) :
        this(AndroidSessionSource(transport), currentRecord)

    private class AndroidSessionSource(private val transport: StudioBox25Coordinator) :
        () -> GuardedTransportSession? {
        private var binding: StudioBox25Coordinator.LiveBinding? = null
        private var session: GuardedTransportSession? = null
        override fun invoke(): GuardedTransportSession? {
            val next = transport.activeBinding()?.takeIf {
                it.transport in setOf(StudioBox25Coordinator.Transport.USB_SERIAL,
                    StudioBox25Coordinator.Transport.BLE)
            }
            if (next !== binding) {
                binding = next
                session = next?.let { transport.guardedSession(it) }
            }
            return session
        }
        fun legacyBinding(): StudioBox25Coordinator.LiveBinding? = binding
    }
    data class Template(
        val command: DiscoveredCommand,
        val parameters: Map<String, String>,
        val lineEnding: CommandLineEnding,
        val framing: SerialBleConnectionEngine.Framing?,
        val evidence: IntelligenceEvidence
    )
    data class Resolved internal constructor(
        internal val session: GuardedTransportSession,
        private val legacyBinding: StudioBox25Coordinator.LiveBinding?,
        val selection: DynamicDeviceControlInterface.Selection,
        val firmwareSha256: String?,
        val framing: SerialBleConnectionEngine.Framing?,
        val preview: CommandPayloadPreview,
        val runtimeIdentity: VerifiedRuntimeIdentity? = null
    ) {
        /** Compatibility for the existing Android coordinator until its migration. */
        val binding: StudioBox25Coordinator.LiveBinding get() = checkNotNull(legacyBinding)
    }
    private data class Entry(val operation: IntelligenceOperation, val resolved: Resolved)
    private val entries = mutableMapOf<DynamicDeviceControlInterface.Selection, Entry>()
    private var owner: GuardedTransportSession? = null
    private var revocation: AutoCloseable? = null
    private var firmware: String? = null
    private var runtimeIdentity: VerifiedRuntimeIdentity? = null
    private val formatter = CommandCenterEngine()

    @Synchronized fun clear() {
        revocation?.close()
        revocation = null
        entries.clear()
        owner = null
        firmware = null
        runtimeIdentity = null
    }

    private fun synchronize(): Pair<GuardedTransportSession, DeviceIntelligenceRecord>? {
        val binding = activeSession()
        val record = currentRecord()
        val digest = record?.firmwareSha256
        val runtime = record?.runtimeIdentity
        if (binding == null || record == null || (digest == null && runtime == null) ||
            (runtime != null && runtime.sessionId != binding.sessionId) ||
            binding.protocol !in setOf(DiscoveryTransport.USB_SERIAL, DiscoveryTransport.BLE_UART) ||
            record.deviceFolder != binding.activeDeviceIdentity()?.folderName ||
            !(binding.isSessionActive() && activeSession() === binding)) {
            clear()
            return null
        }
        if (owner !== binding || firmware != digest || runtimeIdentity != runtime) {
            clear()
            owner = binding
            revocation = binding.addRevocationListener {
                synchronized(this) { if (owner === binding) clear() }
            }
            firmware = digest
            runtimeIdentity = runtime
        }
        entries.entries.removeAll { (_, entry) ->
            record.operations.none { it == entry.operation && it.hasExecutionEvidence } ||
                (binding.protocol == DiscoveryTransport.USB_SERIAL &&
                    (record.hardware.framing.framing != entry.resolved.framing ||
                    binding.activePortFraming() != entry.resolved.framing))
        }
        return binding to record
    }

    /** Only a trusted verifier may register a template. Evidence must describe
     * this exact parameter selection and framing, not just a usage listing. */
    @Synchronized internal fun register(
        selection: DynamicDeviceControlInterface.Selection, template: Template
    ) {
        val (binding, record) = checkNotNull(synchronize())
        val digest = record.firmwareSha256
        val runtime = record.runtimeIdentity
        require(digest != null || runtime?.sessionId == binding.sessionId)
        val operation = record.operations.single { it.control.operationId == selection.operationId }
        val spec = operation.control
        require(operation.hasExecutionEvidence && operation.firmwareSha256 == digest)
        require(if (spec.kind == IntelligenceControlKind.BUTTON) selection.choiceId == null
            else spec.choices.any { it.id == selection.choiceId })
        val expected = when (binding.protocol) {
            DiscoveryTransport.USB_SERIAL -> {
                require(operation.transport == IntelligenceTransport.USB_SERIAL)
                require(template.framing != null &&
                    record.hardware.framing.confidence == IntelligenceConfidence.Verified &&
                    record.hardware.framing.framing == template.framing &&
                    binding.activePortFraming() == template.framing)
                template.framing.validate()
                DiscoveryTransport.USB_SERIAL
            }
            DiscoveryTransport.BLE_UART -> {
                require(operation.transport == IntelligenceTransport.BLE && template.framing == null)
                DiscoveryTransport.BLE_UART
            }
            else -> error("Unsupported registry transport")
        }
        val command = template.command
        require(command.transport == expected)
        // Runtime-only verification is limited to known read-only operations.
        if (digest == null) require(command.effect == CommandEffect.READ &&
            spec.effect == IntelligenceEffect.READ_ONLY)
        require(when (spec.effect) {
            IntelligenceEffect.READ_ONLY -> command.effect == CommandEffect.READ
            IntelligenceEffect.MODIFICATION -> command.effect == CommandEffect.WRITE
            IntelligenceEffect.UNKNOWN -> false
        })
        val evidence = template.evidence
        require(evidence in operation.evidence &&
            evidence.tier == IntelligenceEvidenceTier.ExecutionVerified &&
            evidence.sessionId == binding.sessionId && evidence.firmwareSha256 == digest)
        require(command.evidence.any {
            it.tier == EvidenceTier.EXECUTION_VERIFIED &&
                it.sessionId == binding.sessionId &&
                it.responseDigest == evidence.responseSha256
        })
        require(template.parameters.keys == command.parameters.map { it.name }.toSet())
        require(command.parameters.none { it.type == ParameterType.UNKNOWN })
        val inputs = command.parameters.map {
            formatter.validate(it, template.parameters.getValue(it.name))
        }
        require(inputs.all { it.state == CommandInputState.VALID && it.value.isNotEmpty() })
        val preview = formatter.preview(CommandCenterSelection(command, inputs,
            lineEnding = template.lineEnding))
        check((binding.isSessionActive() && activeSession() === binding) && currentRecord() == record)
        require(entries.size < 4096 || selection in entries)
        entries[selection] = Entry(operation, Resolved(binding, (activeSession as? AndroidSessionSource)?.legacyBinding(),
            selection, digest, template.framing, preview, runtime))
    }

    @Synchronized fun resolve(selection: DynamicDeviceControlInterface.Selection): Resolved? {
        val (binding, record) = synchronize() ?: return null
        val entry = entries[selection] ?: return null
        if (!(binding.isSessionActive() && activeSession() === binding) || currentRecord() != record) {
            clear()
            return null
        }
        return entry.resolved
    }

    @Synchronized fun executableIds(): Set<String> {
        val (_, record) = synchronize() ?: return emptySet()
        return record.operations.filter { op ->
            val spec = op.control
            val selections = if (spec.kind == IntelligenceControlKind.BUTTON)
                listOf(DynamicDeviceControlInterface.Selection(spec.operationId))
            else spec.choices.map { DynamicDeviceControlInterface.Selection(spec.operationId, it.id) }
            selections.all { resolve(it) != null }
        }.map { it.control.operationId }.toSet()
    }
}
