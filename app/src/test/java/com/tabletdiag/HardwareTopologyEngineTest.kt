package com.tabletdiag

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Deterministic descriptor/response fixtures; no physical hardware certification. */
class HardwareTopologyEngineTest {
    private val now = 100000L
    private val uart = MonitoredComponentId.UART_TRANSPORT
    private fun engine() = HardwareTopologyEngine({ now },30000L)
    private fun node(id: String, role: TopologyNodeRole = TopologyNodeRole.HOST_TABLET,
        basis: EvidenceBasis = EvidenceBasis.OBSERVED_HARDWARE,
        verified: String? = null, target: Boolean = false) =
        TopologyNode(id,role,id,basis,null,null,null,null,0,null,null,null,verified,
            emptyList(),emptyList(),emptyList(),null,target)
    private fun link(id: String, from: String, to: String) =
        TopologyLink(id,from,to,"USB",EngineHealthState.ONLINE,EvidenceBasis.OBSERVED_HARDWARE,null)
    private fun invalid(block: () -> Unit) {
        try { block(); fail("Invalid topology accepted") } catch (_: IllegalArgumentException) {}
    }
    private fun record(id: MonitoredComponentId, status: EngineHealthState, observed: Long = now) =
        MonitoredComponentRecord(id,id.name,"Transport",status,ImplementationStatus.IMPLEMENTED,
            AvailabilityStatus.AVAILABLE,AuthorizationStatus.NOT_REQUIRED,VerificationLevel.UNVERIFIED,
            null,observed,observed,10000L,null,emptyList(),emptySet(),emptyList(),null,0,null,"Inspect")
    private fun health(vararg records: MonitoredComponentRecord) =
        SystemHealthSnapshot(records.associateBy { it.componentId },0,0,0,0,0,0,0,0,false,null,now)
    private fun bridge(applied: String? = "115200 8N1", permission: Boolean = true) =
        UsbDeviceObservation("bridge",0x10C4,0xEA60,permissionGranted=permission,appliedFraming=applied)
    private fun session() = CentralSessionSnapshot(sessionId="session",generation=7,
        connectionState=CentralConnectionState.CONNECTED,transportType="USB_SERIAL",targetDeviceId="bridge")
    private fun response() = TopologyVerifiedResponse("bridge","session",7,"bridge","Fixture target",
        "115200 8N1","a".repeat(64),now-1)
    private suspend fun build(e: HardwareTopologyEngine = engine(), d: UsbDeviceObservation = bridge(),
        s: CentralSessionSnapshot = session(), h: SystemHealthSnapshot = health(record(uart,EngineHealthState.ONLINE)),
        responses: List<TopologyVerifiedResponse> = emptyList()) =
        e.update(listOf(d),emptyList(),s,h,responses)
    private fun downstream(s: HardwareTopologySnapshot) = s.nodes.single { it.role == TopologyNodeRole.DOWNSTREAM_TARGET }
    private fun unverified(s: HardwareTopologySnapshot) {
        assertEquals(0,s.verifiedTargetCount)
        assertFalse(downstream(s).isVerifiedDownstreamTarget)
        assertNull(downstream(s).verifiedFraming)
    }
    @Test fun duplicateNodes() = invalid {
        HardwareTopologySnapshot(listOf(node("a"),node("a")),emptyList(),0,0,0,now)
    }
    @Test fun duplicateLinks() = invalid {
        HardwareTopologySnapshot(listOf(node("a"),node("b")),listOf(link("l","a","b"),link("l","a","b")),0,0,0,now)
    }
    @Test fun danglingEndpoint() = invalid {
        HardwareTopologySnapshot(listOf(node("a")),listOf(link("l","a","missing")),0,0,0,now)
    }
    @Test fun candidateCannotClaimVerifiedFraming() = invalid {
        node("a",TopologyNodeRole.DOWNSTREAM_TARGET,EvidenceBasis.CANDIDATE_INFERRED,"115200 8N1")
    }
    @Test fun adapterCannotBeVerifiedTarget() {
        invalid { node("a",TopologyNodeRole.USB_UART_BRIDGE,EvidenceBasis.VERIFIED_SESSION,target=true) }
        invalid { HardwareTopologySnapshot(listOf(node("a",TopologyNodeRole.USB_UART_BRIDGE)),emptyList(),1,1,0,now) }
    }
    @Test fun hostBaseline() {
        val s=engine().snapshot.value
        assertEquals(TopologyNodeRole.HOST_TABLET,s.nodes.single().role)
        assertEquals(EvidenceBasis.OBSERVED_HARDWARE,s.nodes.single().evidenceBasis)
        assertTrue(s.links.isEmpty())
    }
    @Test fun bridgeSeparated() = runBlocking {
        val s=build(d=bridge(null))
        val b=s.nodes.single { it.role==TopologyNodeRole.USB_UART_BRIDGE }
        assertEquals("10C4:EA60",b.vidPid)
        assertEquals(EvidenceBasis.OBSERVED_HARDWARE,b.evidenceBasis)
        assertEquals(1,s.observedAdapterCount)
        assertEquals(1,s.unverifiedCandidateCount)
        assertEquals(EvidenceBasis.CANDIDATE_INFERRED,downstream(s).evidenceBasis)
        assertEquals("115200 8N1",downstream(s).candidateFraming)
        assertNull(downstream(s).appliedFraming)
        assertNull(b.verifiedFraming)
        assertTrue(b.limitations.any { it.contains("Pinout/wiring") })
        assertTrue(s.links.any { it.fromNodeId==b.nodeId && it.toNodeId==downstream(s).nodeId })
        unverified(s)
    }
    @Test fun appliedIsNotVerified() = runBlocking { unverified(build()) }
    @Test fun validSessionPromotion() = runBlocking {
        val s=build(responses=listOf(response()))
        assertEquals(1,s.verifiedTargetCount)
        assertEquals(0,s.unverifiedCandidateCount)
        assertEquals(EvidenceBasis.VERIFIED_SESSION,downstream(s).evidenceBasis)
        assertEquals("115200 8N1",downstream(s).verifiedFraming)
        assertTrue(downstream(s).isVerifiedDownstreamTarget)
    }
    @Test fun wrongAttachment() = runBlocking { unverified(build(responses=listOf(response().copy(attachmentId="other")))) }
    @Test fun wrongSession() = runBlocking { unverified(build(responses=listOf(response().copy(sessionId="other")))) }
    @Test fun staleGeneration() = runBlocking { unverified(build(responses=listOf(response().copy(generation=6)))) }
    @Test fun wrongTarget() = runBlocking { unverified(build(responses=listOf(response().copy(targetDeviceId="other")))) }
    @Test fun staleOrFutureResponse() = runBlocking {
        for (t in listOf(now-30000,now+1,0L)) unverified(build(responses=listOf(response().copy(observedEpochMs=t))))
    }
    @Test fun framingMismatch() = runBlocking { unverified(build(d=bridge("9600 8N1"),responses=listOf(response()))) }
    @Test fun disconnectedOrWrongTransport() = runBlocking {
        unverified(build(s=session().copy(connectionState=CentralConnectionState.DISCONNECTED),responses=listOf(response())))
        unverified(build(s=session().copy(transportType="BLE"),responses=listOf(response())))
    }
    @Test fun permissionAndUncertainOperation() = runBlocking {
        unverified(build(d=bridge(permission=false),responses=listOf(response())))
        unverified(build(s=session().copy(uncertainInFlightOperationId="pending"),responses=listOf(response())))
    }
    @Test fun absentOrStaleHealth() = runBlocking {
        unverified(build(h=health(),responses=listOf(response())))
        unverified(build(h=health(record(uart,EngineHealthState.ONLINE,now-10000)),responses=listOf(response())))
    }
    @Test fun faultHintsAndNoPromotion() = runBlocking {
        for (state in listOf(EngineHealthState.FAILED,EngineHealthState.NOT_RESPONDING,
            EngineHealthState.OFFLINE,EngineHealthState.DISCONNECTED,EngineHealthState.LOCKED)) {
            val s=build(h=health(record(uart,state)),responses=listOf(response()))
            unverified(s)
            val l=s.links.single { it.transportLabel=="UART" }
            assertEquals(state,l.healthState)
            assertTrue(l.faultPointSummary.orEmpty().contains(state.name.replace('_',' ')))
        }
    }
    @Test fun ambiguousResponsesRejected() = runBlocking {
        unverified(build(responses=listOf(response(),response().copy(responseSha256="b".repeat(64)))))
    }
    @Test fun multiTransportGraph() = runBlocking {
        val p=listOf(
            TopologyPeripheralObservation("bt",TopologyNodeRole.BLUETOOTH_ADAPTER,"BT",MonitoredComponentId.BLUETOOTH_ADAPTER_STATE,"Bluetooth"),
            TopologyPeripheralObservation("ble",TopologyNodeRole.BLE_PERIPHERAL,"BLE",MonitoredComponentId.BLE_TRANSPORT,"BLE","bt"),
            TopologyPeripheralObservation("adb",TopologyNodeRole.ADB_ENDPOINT,"ADB",MonitoredComponentId.ADB_BRIDGE,"ADB","direct"),
            TopologyPeripheralObservation("fast",TopologyNodeRole.FASTBOOT_ENDPOINT,"Fastboot",MonitoredComponentId.FASTBOOT_BRIDGE,"Fastboot","direct"),
            TopologyPeripheralObservation("eth",TopologyNodeRole.ETHERNET_ADAPTER,"Ethernet",MonitoredComponentId.ETHERNET_BRIDGE,"Ethernet"))
        val s=engine().update(listOf(UsbDeviceObservation("hub",1,2,isHub=true),
            UsbDeviceObservation("direct",3,4)),p,session(),health())
        assertEquals(8,s.nodes.size)
        assertEquals(7,s.links.size)
        assertEquals(3,s.observedAdapterCount)
        assertEquals(0,s.verifiedTargetCount)
        assertEquals("peripheral:bt",s.links.single { it.toNodeId=="peripheral:ble" }.fromNodeId)
        assertEquals("usb:direct",s.links.single { it.toNodeId=="peripheral:adb" }.fromNodeId)
        assertTrue(s.nodes.any { it.role==TopologyNodeRole.OTG_HUB_OR_ADAPTER })
    }
    @Test fun defensiveCollections() {
        val n=mutableListOf(node("a"))
        val s=HardwareTopologySnapshot(n,emptyList(),0,0,0,now)
        n.clear()
        assertEquals(1,s.nodes.size)
        val methods=mutableListOf("USB")
        val d=UsbDeviceObservation("a",1,2,availableMethods=methods)
        methods.clear()
        assertEquals(listOf("USB"),d.availableMethods)
    }
    @Test fun passiveSourceContract() {
        val p="src/main/java/com/tabletdiag/HardwareTopologyEngine.kt"
        val source=listOf(File(p),File("app/$p")).first { it.isFile }.readText()
        listOf("bulkTransfer(","controlTransfer(","writeCharacteristic(","WriteGate.","openDevice(","exchangeBytes(","sendCommand(").forEach {
            assertFalse("Unexpected I/O API: $it",source.contains(it))
        }
    }
    @Test fun resetToHost() = runBlocking {
        val e=engine()
        build(e,responses=listOf(response()))
        val s=e.clearToHostBaseline()
        assertSame(s,e.snapshot.value)
        assertEquals(1,s.nodes.size)
        assertTrue(s.links.isEmpty())
        assertEquals(0,s.verifiedTargetCount)
        assertEquals(0,s.observedAdapterCount)
        assertEquals(0,s.unverifiedCandidateCount)
    }
    @Test fun verificationInvalidatedOnUpdate() = runBlocking {
        val e=engine()
        assertEquals(1,build(e,responses=listOf(response())).verifiedTargetCount)
        unverified(build(e,s=session().copy(generation=8),responses=listOf(response())))
        assertEquals(0,e.snapshot.value.verifiedTargetCount)
    }
}
