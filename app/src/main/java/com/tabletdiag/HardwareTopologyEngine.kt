package com.tabletdiag

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Descriptor-only input; IDs must identify the current attachment, not just VID/PID. */
class UsbDeviceObservation(
    val attachmentId: String,
    val vendorId: Int,
    val productId: Int,
    val manufacturer: String? = null,
    val productName: String? = null,
    val usbClassSummary: String? = null,
    val interfaceCount: Int = 0,
    val endpointSummary: String? = null,
    val permissionGranted: Boolean = false,
    val isSerialBridge: Boolean = false,
    val isHub: Boolean = false,
    val appliedFraming: String? = null,
    val matchedIntelligenceFamily: String? = null,
    availableMethods: List<String> = emptyList()
) {
    val availableMethods: List<String> = java.util.Collections.unmodifiableList(ArrayList(availableMethods))
    init {
        require(attachmentId.isNotBlank())
        require(vendorId in 0..65535 && productId in 0..65535 && interfaceCount >= 0)
    }
}

/** Only supply actually observed peripherals/endpoints, not inferred inventory. */
data class TopologyPeripheralObservation(
    val observationId: String,
    val role: TopologyNodeRole,
    val displayName: String,
    val componentId: MonitoredComponentId,
    val transportLabel: String,
    val parentObservationId: String? = null,
    val missingPermission: String? = null
) {
    init {
        require(observationId.isNotBlank())
        require(role in setOf(TopologyNodeRole.OTG_HUB_OR_ADAPTER,
            TopologyNodeRole.BLUETOOTH_ADAPTER, TopologyNodeRole.BLE_PERIPHERAL,
            TopologyNodeRole.ADB_ENDPOINT, TopologyNodeRole.FASTBOOT_ENDPOINT,
            TopologyNodeRole.ETHERNET_ADAPTER))
    }
}

/** Trusted backend observation of an independently validated response.
 * Never construct from descriptor matches, cached profiles or UI input.
 * The engine checks freshness and session binding, not protocol semantics.
 */
data class TopologyVerifiedResponse(
    val attachmentId: String,
    val sessionId: String,
    val generation: Long,
    val targetDeviceId: String,
    val downstreamDisplayName: String,
    val verifiedFraming: String?,
    val responseSha256: String,
    val observedEpochMs: Long
) {
    init { require(responseSha256.matches(Regex("[a-fA-F0-9]{64}"))) }
}

/** Passive snapshot reducer. No hardware I/O, scans, authorization or command probes. */
class HardwareTopologyEngine(
    private val clock: () -> Long = System::currentTimeMillis,
    private val verificationMaxAgeMs: Long = 30000L
) {
    init { require(verificationMaxAgeMs > 0) }
    private val mutex = Mutex()
    private val hostId = "host-tablet"
    private fun host() = TopologyNode(hostId, TopologyNodeRole.HOST_TABLET,
        "Host Tablet", EvidenceBasis.OBSERVED_HARDWARE,
        null,null,null,null,0,null,null,null,null,emptyList(),emptyList(),emptyList(),null,false)
    private fun baseline(now: Long) = HardwareTopologySnapshot(listOf(host()),emptyList(),0,0,0,now)
    private val mutableSnapshot = MutableStateFlow(baseline(clock()))
    val snapshot: StateFlow<HardwareTopologySnapshot> = mutableSnapshot.asStateFlow()

    private val faultStates = setOf(EngineHealthState.FAILED, EngineHealthState.NOT_RESPONDING,
        EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED, EngineHealthState.LOCKED)

    private fun knownBridge(vid: Int, pid: Int): Boolean =
        (vid == 0x10C4 && pid in setOf(0xEA60,0xEA70,0xEA71)) ||
        (vid == 0x0403 && pid in setOf(0x6001,0x6010,0x6011,0x6014,0x6015)) ||
        (vid == 0x1A86 && pid in setOf(0x7523,0x5523)) ||
        (vid == 0x067B && pid == 0x2303)

    suspend fun update(
        usbDevices: List<UsbDeviceObservation>,
        peripherals: List<TopologyPeripheralObservation>,
        session: CentralSessionSnapshot,
        health: SystemHealthSnapshot,
        verifiedResponses: List<TopologyVerifiedResponse> = emptyList()
    ): HardwareTopologySnapshot = mutex.withLock {
        val now = clock()
        val usb = usbDevices.toList()
        val other = peripherals.toList()
        val responses = verifiedResponses.toList()
        val records = health.records.toMap()
        require(usb.map { it.attachmentId }.distinct().size == usb.size)
        require(other.map { it.observationId }.distinct().size == other.size)
        val nodes = mutableListOf(host())
        val links = mutableListOf<TopologyLink>()
        fun link(from: String, to: String, label: String, component: MonitoredComponentId,
                 basis: EvidenceBasis, fallback: EngineHealthState, permissionMissing: Boolean = false) {
            val record = records[component]
            val reported = record?.takeUnless { it.isEvidenceStale(now) }?.status
            val state = when {
                permissionMissing -> EngineHealthState.LOCKED
                reported in faultStates -> checkNotNull(reported)
                else -> fallback
            }
            val hint = if (state in faultStates) component.name.replace('_',' ') +
                ": " + state.name.replace('_',' ') else null
            links.add(TopologyLink("link:$to",from,to,label,state,basis,hint))
        }
        for (d in usb) {
            val id = "usb:${d.attachmentId}"
            val cp210x = d.vendorId == 0x10C4 && d.productId == 0xEA60
            val bridge = d.isSerialBridge || knownBridge(d.vendorId,d.productId)
            val role = when {
                bridge -> TopologyNodeRole.USB_UART_BRIDGE
                d.isHub -> TopologyNodeRole.OTG_HUB_OR_ADAPTER
                else -> TopologyNodeRole.DIRECT_USB_DEVICE
            }
            val vidPid = String.format(Locale.ROOT,"%04X:%04X",d.vendorId,d.productId)
            val candidate = if (cp210x) "115200 8N1" else null
            val limits = if (bridge) listOf(
                "USB-to-UART bridge VID:PID identifies adapter only; downstream target requires validated protocol response",
                "Pinout/wiring beyond USB host interface is not directly observable"
            ) else listOf("USB descriptors do not establish protocol readiness or authorization")
            val missing = if (d.permissionGranted) emptyList() else listOf("USB permission")
            nodes.add(TopologyNode(id,role,d.productName ?: if (bridge) "USB-UART Bridge" else "USB Device",
                EvidenceBasis.OBSERVED_HARDWARE,vidPid,d.manufacturer,d.productName,d.usbClassSummary,
                d.interfaceCount,d.endpointSummary,d.appliedFraming,candidate,null,
                d.availableMethods,missing,limits,d.matchedIntelligenceFamily,false))
            link(hostId,id,"USB",MonitoredComponentId.USB_DETECTION,EvidenceBasis.OBSERVED_HARDWARE,
                EngineHealthState.ONLINE,!d.permissionGranted)
            if (bridge) {
                val targetId = "downstream:${d.attachmentId}"
                val uartHealth = records[MonitoredComponentId.UART_TRANSPORT]
                val evidence = responses.filter {
                    it.attachmentId == d.attachmentId && it.sessionId.isNotBlank() &&
                    it.sessionId == session.sessionId && it.generation == session.generation &&
                    it.targetDeviceId == session.targetDeviceId && it.targetDeviceId == d.attachmentId &&
                    session.connectionState == CentralConnectionState.CONNECTED &&
                    session.transportType == "USB_SERIAL" && d.permissionGranted &&
                    session.uncertainInFlightOperationId == null &&
                    it.observedEpochMs > 0 && now >= it.observedEpochMs &&
                    now - it.observedEpochMs < verificationMaxAgeMs &&
                    uartHealth != null && !uartHealth.isEvidenceStale(now) &&
                    uartHealth.status !in faultStates &&
                    (it.verifiedFraming == null || it.verifiedFraming == d.appliedFraming)
                }.singleOrNull()
                val basis = if (evidence != null) EvidenceBasis.VERIFIED_SESSION
                    else if (candidate != null) EvidenceBasis.CANDIDATE_INFERRED
                    else EvidenceBasis.UNKNOWN_UNVERIFIED
                nodes.add(TopologyNode(targetId,TopologyNodeRole.DOWNSTREAM_TARGET,
                    evidence?.downstreamDisplayName ?: "Downstream Target",basis,
                    null,null,null,null,0,null,d.appliedFraming,candidate,evidence?.verifiedFraming,
                    emptyList(),missing,if (evidence == null) limits else listOf("Verification limited to supplied current-session response"),
                    null,evidence != null))
                link(id,targetId,"UART",MonitoredComponentId.UART_TRANSPORT,basis,
                    if (evidence != null) EngineHealthState.ONLINE else EngineHealthState.UNVERIFIED,!d.permissionGranted)
            }
        }
        // Resolve only explicit parent relationships to already observed nodes.
        // No inferred hub, BLE adapter or physical wiring is invented.
        val otherIds = other.map { "peripheral:${it.observationId}" }.toSet()
        for (p in other) {
            val id = "peripheral:${p.observationId}"
            nodes.add(TopologyNode(id,p.role,p.displayName,EvidenceBasis.OBSERVED_HARDWARE,
                null,null,null,null,0,null,null,null,null,emptyList(),listOfNotNull(p.missingPermission),
                listOf("Observation does not establish successful protocol communication"),null,false))
        }
        for (p in other) {
            val id = "peripheral:${p.observationId}"
            val parent = p.parentObservationId?.let { key ->
                val usbId = "usb:$key"
                val peripheralId = "peripheral:$key"
                when {
                    nodes.any { it.nodeId == usbId } -> usbId
                    peripheralId in otherIds && peripheralId != id &&
                        other.any { it.observationId == key && it.parentObservationId == null } -> peripheralId
                    else -> hostId
                }
            } ?: hostId
            link(parent,id,p.transportLabel,p.componentId,EvidenceBasis.OBSERVED_HARDWARE,
                EngineHealthState.UNVERIFIED,p.missingPermission != null)
        }
        HardwareTopologySnapshot(nodes,links,
            nodes.count { it.evidenceBasis == EvidenceBasis.OBSERVED_HARDWARE &&
                it.role in setOf(TopologyNodeRole.OTG_HUB_OR_ADAPTER,TopologyNodeRole.USB_UART_BRIDGE,
                    TopologyNodeRole.BLUETOOTH_ADAPTER,TopologyNodeRole.ETHERNET_ADAPTER) },
            nodes.count { it.isVerifiedDownstreamTarget },
            nodes.count { it.role == TopologyNodeRole.DOWNSTREAM_TARGET && !it.isVerifiedDownstreamTarget },
            now).also { mutableSnapshot.value = it }
    }

    suspend fun clearToHostBaseline(): HardwareTopologySnapshot = mutex.withLock {
        baseline(clock()).also { mutableSnapshot.value = it }
    }
}
