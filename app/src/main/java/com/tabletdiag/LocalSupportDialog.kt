package com.tabletdiag

import android.os.storage.StorageManager
import android.hardware.usb.UsbConstants
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SupportView(val title: String) {
    MAP("USB map"), TOOLS("Bundled tools"), HELP("Offline help")
}

@Composable
internal fun LocalSupportDialog(view: SupportView, engine: OperationsSupportEngine,
    hardware: UsbHardwareManager, runner: NativeBinaryRunner, session: CentralSessionSnapshot,
    health: SystemHealthSnapshot, revision: Int, onEvidence: (LocalSupportEvidence) -> Unit,
    previous: LocalSupportEvidence, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var map by remember { mutableStateOf<HardwareTopologySnapshot?>(null) }
    var tools by remember { mutableStateOf<List<ToolDependencyStatus>?>(null) }
    var integrity by remember { mutableStateOf<Map<String, BundledToolIntegrity>?>(null) }
    var volumes by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(true) }
    val latest by rememberUpdatedState(previous)
    LaunchedEffect(view, refresh, if (view == SupportView.MAP) revision else 0,
        if (view == SupportView.MAP) session.generation else 0L) {
        busy = true
        try {
            when (view) {
                SupportView.HELP -> onEvidence(latest.copy(helpTopics = engine.searchHelpTopics("").size))
                SupportView.TOOLS -> {
                    tools = withContext(Dispatchers.IO) { bundledToolInventory(engine, runner::available) }
                    integrity = withContext(Dispatchers.IO) {
                        listOf("adb", "fastboot").associateWith(runner::bundledFileIntegrity)
                    }
                    val present = tools?.count { it.availability == DependencyAvailability.BUILTIN_READY }
                    val verified = integrity?.count { (key, state) -> state == BundledToolIntegrity.VERIFIED &&
                        tools.orEmpty().any { it.toolId == key && it.availability == DependencyAvailability.BUILTIN_READY } }
                    onEvidence(latest.copy(toolsPresent = present, toolsVerified = verified))
                }
                SupportView.MAP -> {
                    map = withContext(Dispatchers.IO) {
                        val usb = hardware.devices().map { device ->
                            UsbDeviceObservation(WriteGate.identity(device), device.vendorId, device.productId,
                                interfaceCount = device.interfaceCount, permissionGranted = hardware.usb.hasPermission(device),
                                isHub = device.deviceClass == UsbConstants.USB_CLASS_HUB)
                        }
                        HardwareTopologyEngine().update(usb, emptyList(), session, health)
                    }
                    volumes = withContext(Dispatchers.IO) {
                        if (android.os.Build.VERSION.SDK_INT < 24) null else try {
                            context.getSystemService(StorageManager::class.java)?.storageVolumes?.let { list ->
                                mountedRemovableCount(list.map { it.isRemovable to it.state })
                            }
                        } catch (_: SecurityException) { null }
                    }
                    onEvidence(latest.copy(usbNodes = map?.let(::observedUsbCount), mountedRemovable = volumes))
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            map = null
            volumes = null
            tools = null
            integrity = null
            onEvidence(when (view) {
                SupportView.MAP -> latest.copy(usbNodes = null, mountedRemovable = null)
                SupportView.TOOLS -> latest.copy(toolsPresent = null, toolsVerified = null)
                SupportView.HELP -> latest.copy(helpTopics = null)
            })
        } finally { busy = false }
    }
    AlertDialog(onDismissRequest = onClose, title = { Text(view.title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (busy) Text("Checking…") else when (view) {
                SupportView.HELP -> {
                    OutlinedTextField(query, { query = it.take(100) }, label = { Text("Search topics") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                    val results = engine.searchHelpTopics(query)
                    if (results.isEmpty()) Text("No matching topics")
                    results.forEach { topic ->
                        Text(topic.title, style = MaterialTheme.typography.titleMedium)
                        Text(topic.summary)
                        topic.steps.forEachIndexed { index, step -> Text("${index + 1}. $step") }
                        Text(topic.safetyWarning, color = MaterialTheme.colorScheme.primary)
                        Divider()
                    }
                }
                SupportView.TOOLS -> {
                    if (tools == null) Text("Tool inventory unavailable")
                    tools.orEmpty().forEach { tool ->
                        val label = if (tool.availability == DependencyAvailability.BUILTIN_READY)
                            "Executable present" else "Missing or not executable"
                        Text(tool.displayName + " · " + label)
                        Text(when (integrity?.get(tool.toolId)) {
                            BundledToolIntegrity.VERIFIED -> "Matches packaged SHA-256 manifest"
                            BundledToolIntegrity.MISMATCH -> "Checksum mismatch — do not use"
                            BundledToolIntegrity.NOT_PRESENT -> "Executable unavailable"
                            BundledToolIntegrity.UNREADABLE -> "File integrity could not be read"
                            else -> "Checksum manifest unavailable"
                        })
                    }
                    Text("Offline byte check only. Versions, dependencies and device access remain unverified.")
                }
                SupportView.MAP -> {
                    val current = map
                    if (current == null) Text("USB inventory unavailable") else {
                        Text("Host tablet", style = MaterialTheme.typography.titleMedium)
                        val nodes = current.nodes.associateBy { it.nodeId }
                        val direct = current.links.filter { it.fromNodeId == "host-tablet" }
                        if (direct.isEmpty()) Text("No USB devices observed")
                        direct.forEach { link ->
                            val node = nodes.getValue(link.toNodeId)
                            Text("└─ " + node.displayName + " · " + node.vidPid.orEmpty())
                            Text("    " + node.interfaceCount + " interfaces · " +
                                if (node.missingPermissions.isEmpty()) "Permission granted" else "Permission required")
                            if (node.role == TopologyNodeRole.USB_UART_BRIDGE)
                                Text("    └─ UART target unknown")
                        }
                        Text("Snapshot of USB descriptors. Refresh after changing connections.")
                        Divider()
                        Text("Mounted removable volumes · " + (volumes?.toString() ?: "Unknown"))
                        Text("Removable storage can include SD cards. No volume is assigned to a USB device.")
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = { if (view != SupportView.HELP) TextButton(enabled = !busy,
            onClick = { refresh++ }) { Text("Refresh") } })
}
