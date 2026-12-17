package com.tabletdiag

import android.hardware.usb.UsbDevice
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

/**
 * The dashboard owns both coordinators and the live transport. This workspace
 * never arms a target, opens another connection or promotes learned syntax.
 * Dynamic operations resolve exclusively through the coordinator registry.
 * Legacy host arguments remain source-compatible; learning needs a guarded usage-query backend.
 */
@Composable
fun IntelligenceWorkspaceScreen(
    coordinator: StudioBox26Coordinator,
    transport: StudioBox25Coordinator,
    hardware: UsbHardwareManager,
    device: UsbDevice?,
    refreshKey: Int = 0,
    executableIds: (StudioBox25Coordinator.LiveBinding) -> Set<String> = { emptySet() },
    guardedRequest: (suspend (StudioBox25Coordinator.LiveBinding,
        DynamicDeviceControlInterface.Selection) -> SerialConsoleManager.IntelligenceObservation?)? = null,
    guardedLearning: (suspend (StudioBox25Coordinator.LiveBinding) ->
        SerialConsoleManager.IntelligenceObservation?)? = null,
    modifier: Modifier = Modifier,
    bleAddress: String? = null,
    controlSummary: @Composable (StudioBox25Coordinator.LiveBinding?, DeviceIntelligenceRecord?, Set<String>) -> Unit = { _, _, _ -> },
    onLearningEvidence: (String, String, Int?) -> Unit = { _, _, _ -> }
) {
    val scope = rememberCoroutineScope()
    var binding by remember(transport) { mutableStateOf<StudioBox25Coordinator.LiveBinding?>(null) }
    var snapshot by remember(coordinator) { mutableStateOf<DeviceIntelligenceDatabase.Snapshot?>(null) }
    var profile by remember(coordinator) { mutableStateOf<HardwareIntelligenceProfile?>(null) }
    var capability by remember { mutableStateOf("OFFLINE_ONLY") }
    var ids by remember { mutableStateOf(emptySet<String>()) }
    var response by remember { mutableStateOf<AutomaticResponseDecoder.Result?>(null) }
    var learned by remember { mutableStateOf<List<AdaptiveCommandLearningEngine.LearnedCommand>>(emptyList()) }
    var notice by remember { mutableStateOf("Waiting for a connected device") }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<DynamicDeviceControlInterface.Selection?>(null) }
    var pendingLearning by remember { mutableStateOf(false) }
    var pendingBinding by remember { mutableStateOf<StudioBox25Coordinator.LiveBinding?>(null) }
    var pendingRecord by remember { mutableStateOf<DeviceIntelligenceRecord?>(null) }
    var showSaved by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("help") }
    var ending by remember { mutableStateOf(CommandLineEnding.CRLF) }
    var authorized by remember(transport) { mutableStateOf(false) }
    var verificationNotice by remember { mutableStateOf<String?>(null) }
    val learningReady = authorized && when (binding?.transport) {
        StudioBox25Coordinator.Transport.USB_SERIAL -> device != null
        StudioBox25Coordinator.Transport.BLE -> bleAddress != null
        else -> false
    }

    LaunchedEffect(coordinator, transport, device, refreshKey, refresh) {
        while (true) {
            val current = transport.activeBinding()
            capability = transport.state().capability.name
            authorized = transport.state().authorization == StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED
            if (binding !== current) {
                notice = if (current == null) "Device disconnected. Reconnect to resume operations." else "New device session detected. Verifying available operations."
                verificationNotice = null
                binding = current
                snapshot = null
                profile = null
                response = null
                learned = emptyList()
                pending = null
                pendingLearning = false
                pendingBinding = null
                pendingRecord = null
                ids = emptySet()
            }
            val restored = withContext(Dispatchers.IO) {
                coordinator.refresh()
            }
            if (current != null && transport.currentBinding(current)) {
                snapshot = restored
                profile = withContext(Dispatchers.IO) {
                    runCatching {
                        when (current.transport) {
                            StudioBox25Coordinator.Transport.BLE,
                            StudioBox25Coordinator.Transport.USB_SERIAL ->
                                transport.serialManager(current).intelligenceProfile()
                            else -> null
                        } ?: device?.takeIf {
                            current.transport != StudioBox25Coordinator.Transport.BLE &&
                            current.transport != StudioBox25Coordinator.Transport.ROOT &&
                            it.vendorId == current.scope.identity.vendorId &&
                            it.productId == current.scope.identity.productId &&
                            hardware.usb.hasPermission(it)
                        }?.let { coordinator.inspectUsb(hardware, it) }
                    }.getOrNull()
                }
                val observedIds = if (transport.currentBinding(current)) withContext(Dispatchers.IO) {
                    coordinator.executableOperationIds()
                } else emptySet()
                if (transport.currentBinding(current)) {
                    ids = observedIds
                } else {
                    snapshot = null
                    profile = null
                    ids = emptySet()
                }
            } else {
                snapshot = null
                profile = null
                ids = emptySet()
            }
            delay(500)
        }
    }

    fun execute(selection: DynamicDeviceControlInterface.Selection?, learning: Boolean,
        expected: StudioBox25Coordinator.LiveBinding?, approvedRecord: DeviceIntelligenceRecord?,
        approvedQuery: String, approvedEnding: CommandLineEnding) {
        if (expected == null || binding !== expected || !transport.currentBinding(expected)) {
            notice = "Device session changed. Select the operation again for the current device."
            return
        }
        if (busy) {
            notice = "Another operation is running. Wait for it to finish."
            return
        }
        busy = true
        notice = "Executing approved operation through the current device session."
        response = null
        if (learning) {
            learned = emptyList()
            onLearningEvidence(expected.generation.toString(), expected.scope.sessionId.toString(), null)
        }
        verificationNotice = null
        scope.launch {
            try {
                check(transport.currentBinding(expected))
                val runtimeVerification = learning && approvedQuery in setOf("Custom CheckVersion","Custom readSN","Custom usbConfigGet")
                val observation = if (learning) {
                    val job = coroutineContext[kotlinx.coroutines.Job]
                    withContext(Dispatchers.IO) {
                        check(transport.currentBinding(expected))
                        val protocol = when (expected.transport) {
                            StudioBox25Coordinator.Transport.USB_SERIAL -> DiscoveryTransport.USB_SERIAL
                            StudioBox25Coordinator.Transport.BLE -> DiscoveryTransport.BLE_UART
                            else -> error("Unsupported learning transport")
                        }
                        val identity = if (protocol == DiscoveryTransport.USB_SERIAL) {
                            val d = checkNotNull(device)
                            check(hardware.usb.hasPermission(d))
                            WriteGate.identity(d)
                        } else BluetoothAuthorization.identity(checkNotNull(bleAddress))
                        val target = CommandTargetBinding(expected.scope.identity.folderName,
                            identity, expected.scope.sessionId, protocol)
                        val payload = CommandPayloadPreview.fromAscii(approvedQuery,approvedEnding).bytes()
                        val token = Confirmation.issue(identity,PayloadAction.serial(payload))
                        if (runtimeVerification) {
                            val outcome = coordinator.verifyRuntimeCommand(target,approvedQuery,approvedEnding,token,
                                cancelled = { job?.isActive == false || !transport.currentBinding(expected) })
                            check(outcome == StudioBox26Coordinator.HardwareVerificationResult.VERIFIED)
                            return@withContext null
                        }
                        val result = coordinator.learnCommands(target,approvedQuery,approvedEnding,token,
                            cancelled = { job?.isActive == false || !transport.currentBinding(expected) })
                        check(result.outcome == StudioBox26Coordinator.HardwareVerificationResult.VERIFIED)
                        result.observation
                    }
                } else {
                    val selected = checkNotNull(selection)
                    val current = coordinator.refresh()
                    check(current?.record == approvedRecord)
                    val control = DynamicDeviceControlInterface.controls(current?.record, coordinator.executableOperationIds())
                        .firstOrNull { it.available && it.operation.control.operationId == selected.operationId }
                    checkNotNull(control) { "Operation requires current-session evidence" }
                    val spec = control.operation.control
                    check(if (spec.kind == IntelligenceControlKind.BUTTON) selected.choiceId == null
                        else spec.choices.any { it.id == selected.choiceId })
                    check(transport.currentBinding(expected))
                    val job = coroutineContext[kotlinx.coroutines.Job]
                    withContext(Dispatchers.IO) {
                        check(transport.currentBinding(expected))
                        check(coordinator.refresh()?.record == approvedRecord)
                        val token = coordinator.prepareOperationConfirmation(selected.operationId, selected.choiceId)
                        check(transport.currentBinding(expected))
                        var captured: SerialConsoleManager.IntelligenceObservation? = null
                        val result = coordinator.requestOperationExecution(
                            selected.operationId, selected.choiceId, token,
                            cancelled = { job?.isActive == false || !transport.currentBinding(expected) }
                        ) { captured = it }
                        check(result.txSucceeded && !result.deliveryUncertain) { "Transmission not confirmed" }
                        captured
                    }
                }
                if (transport.currentBinding(expected)) {
                    response = observation?.decoded
                    if (learning && !runtimeVerification) {
                        learned = observation?.learned.orEmpty()
                        if (observation != null) onLearningEvidence(expected.generation.toString(),
                            expected.scope.sessionId.toString(), learned.size)
                    }
                    if (runtimeVerification) verificationNotice = if (approvedQuery == "Custom CheckVersion")
                        "Version response validated. Next verify serial identity." else "Response validated; refreshing verified controls."
                    notice = if (runtimeVerification) verificationNotice.orEmpty() else if (observation == null) "No decoded response returned"
                        else "Observed response received through guarded transport"
                    refresh++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (transport.currentBinding(expected)) {
                    notice = "Operation unavailable or rejected by current-session guards"
                }
            } finally {
                busy = false
            }
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("StudioBox 3.0 · Autonomous Discovery", style = MaterialTheme.typography.titleLarge)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Hardware: " + capability)
                Text("Live transport: " + (binding?.transport?.name ?: "None"))
                Text("Protocol candidates: " + (profile?.transportCandidates?.joinToString() ?: "Unknown"))
                Text("Framing: " + (profile?.framing?.confidence?.name ?: "Unknown"))
                Text("Saved profile: " + if (ids.isNotEmpty()) "Current-session operations verified" else if (snapshot != null) "Restored; revalidation required" else "None")
                snapshot?.record?.runtimeIdentity?.let { identity ->
                    Text("Target: " + identity.targetModel + " · firmware " + identity.firmwareVersion)
                    Text(if (identity.sessionId == binding?.scope?.sessionId && ids.isNotEmpty()) "Current-session identity" else "Historical identity; revalidation required")
                }
                Text("Descriptor matches do not establish command compatibility or authorization.")
                profile?.let { p ->
                    Text("Adapter: " + (p.adapter?.model ?: "Unknown"))
                    Text("Device: " + (p.downstream?.model ?: p.directDevice?.model ?: "Unknown"))
                    p.gattServices.forEach { service ->
                        Text("GATT service: " + service.uuid)
                        service.characteristics.forEach { characteristic ->
                            Text("Characteristic: " + characteristic.uuid + " · properties " + characteristic.properties)
                        }
                    }
                }
                profile?.limitations?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Button(enabled = !busy, onClick = { refresh++; notice = "Refreshing passive hardware metadata" }) {
            Text("Discover Hardware")
        }
        OutlinedButton(enabled = binding != null && !busy, onClick = {
            refresh++
            notice = "Reviewing observed transport and framing evidence; no automatic probes"
        }) { Text("Analyze Protocol") }
        Text("Read-only usage query (choose a query supported by your device)")
        Row {
            listOf("help","?","custom ?").forEach { q ->
                TextButton(enabled = !busy && !pendingLearning && pending == null,onClick = { query = q }) {
                    Text(if (query == q) "✓ " + q else q)
                }
            }
        }
        TextButton(enabled = !busy && !pendingLearning && pending == null,onClick = {
            ending = CommandLineEnding.values()[(ending.ordinal + 1) % CommandLineEnding.values().size]
        }) { Text("Line ending: " + ending.name) }
        OutlinedButton(enabled = learningReady && !busy && !pendingLearning && pending == null && query in setOf("help","?","custom ?"),
            onClick = { pendingBinding = binding; pendingRecord = snapshot?.record; pendingLearning = true }) { Text("Learn Commands") }
        Text("W960T documented read-only verification (select only for a known W960T target)")
        listOf("Custom CheckVersion" to "1. Verify firmware version",
            "Custom readSN" to "2. Verify serial identity",
            "Custom usbConfigGet" to "3. Verify USB configuration").forEach { (command,label) ->
            OutlinedButton(enabled = learningReady && !busy && !pendingLearning && pending == null,
                onClick = { query = command; pendingBinding = binding; pendingRecord = snapshot?.record; pendingLearning = true }) { Text(label) }
        }
        if (!learningReady) Text("Connect and authorize a supported serial target before learning. BLE requires the host to supply its connected address.")
        OutlinedButton(onClick = { showSaved = !showSaved; refresh++ }) { Text("Saved Intelligence") }
        if (showSaved) {
            Text(snapshot?.let { "Saved operations: " + it.record.operations.size } ?: "No saved intelligence for this attachment")
            snapshot?.record?.operations?.forEach { op ->
                Text(op.control.label + " — " + if (op.hasExecutionEvidence) "Execution evidence recorded" else "Unverified candidate")
            }
        }
        Text("Discovered command candidates: " + learned.size, style = MaterialTheme.typography.titleMedium)
        if (learned.isEmpty()) {
            Text("No command candidates from the current session. Use a supported usage query to discover commands.",
                style = MaterialTheme.typography.bodySmall)
        } else {
            Text("These commands were observed in a device response. They are not executable controls until independently verified.",
                style = MaterialTheme.typography.bodySmall)
        }
        Text("Verified executable operations: " + ids.size, style = MaterialTheme.typography.bodyMedium)
        learned.forEach {
            Text("Unverified candidate · " + it.definition.syntax, style = MaterialTheme.typography.bodySmall)
            Text(it.definition.easyEnglish, style = MaterialTheme.typography.bodySmall)
        }
        Text("Device response", style = MaterialTheme.typography.titleMedium)
        Text(notice)
        Text(when {
            busy -> "Waiting for the current operation to finish."
            binding == null -> "Connect a device to receive a live response."
            response != null -> "A decoded response is available below. A response alone does not prove that a command is safe or supported."
            verificationNotice != null -> "The documented response passed verification. Available controls depend on current-session evidence."
            else -> "No decoded response is available for the current operation. This does not establish whether the device supports the command."
        }, style = MaterialTheme.typography.bodySmall)
        controlSummary(binding, snapshot?.record, ids)
        Text(when {
            binding == null -> "Connect a device to enable verified controls."
            busy -> "Controls are temporarily unavailable while an operation runs."
            pending != null || pendingLearning -> "Finish or cancel the current confirmation before selecting another control."
            ids.isEmpty() -> "No executable operations verified for this session. Saved commands require revalidation."
            else -> "Select an available verified control below. Existing authorization and confirmation rules still apply."
        }, style = MaterialTheme.typography.bodySmall)
        DynamicDeviceControlInterface.Render(coordinator, snapshot, ids, response, busy || pending != null || pendingLearning,
            onRequest = { selection ->
                val current = binding
                if (!busy && pending == null && !pendingLearning && current != null && transport.currentBinding(current)) {
                    pendingBinding = current
                    pendingRecord = snapshot?.record
                    pending = selection
                } else {
                    notice = "Operation unavailable: finish the pending request or reconnect the device."
                }
            })
    }

    if (pending != null || pendingLearning) {
        val selection = pending
        val learning = pendingLearning
        val expected = pendingBinding
        val approvedRecord = pendingRecord
        val approvalCurrent = expected != null && binding === expected && !busy && transport.currentBinding(expected) &&
            (learning || (selection != null && selection.operationId in ids && snapshot?.record == approvedRecord))
        val spec = approvedRecord?.operations?.firstOrNull { it.control.operationId == selection?.operationId }?.control
        AlertDialog(
            onDismissRequest = { pending = null; pendingLearning = false; pendingBinding = null; pendingRecord = null },
            title = { Text(if (learning && query.startsWith("Custom ")) "Verify documented read-only command?" else if (learning) "Request command learning?" else "Request device operation?") },
            text = { Text(if (learning) "Send exactly one command: " + query + " (" + ending.name + "). Existing target authorization is required. Only structurally validated documented responses can support verification; usage listings remain unverified."
                else "Target: " + (expected?.scope?.identity?.folderName ?: "Unavailable") +
                    "\nOperation: " + (spec?.label ?: "Unavailable") +
                    (spec?.choices?.firstOrNull { it.id == selection?.choiceId }?.let { "\nSelection: " + it.label } ?: "") +
                    "\nApprove this selection for one payload-specific confirmation. Existing transport authorization is still required.") },
            dismissButton = { TextButton(onClick = { pending = null; pendingLearning = false; pendingBinding = null; pendingRecord = null }) { Text("Cancel") } },
            confirmButton = { Button(enabled = approvalCurrent && (!learning || learningReady), onClick = {
                pending = null
                pendingLearning = false
                pendingBinding = null
                pendingRecord = null
                execute(selection, learning, expected, approvedRecord, query, ending)
            }) { Text("Confirm once") } }
        )
    }
}
