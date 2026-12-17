package com.tabletdiag

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** JVM behavior and source contracts, not Android transport certification. */
class StudioBox30BackendIntegrationTest {
    private fun source(name: String): String {
        val p = "src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(p), File("app/$p")).first { it.isFile }.readText()
    }
    private fun adapters() = source("StudioBox30EngineAdapters")
    private fun shell() = source("StudioBox30ShellController")
    private fun contract(name: String, id: String, bus: String, dependency: String? = null) {
        val section = adapters().substringAfter("class ${name}EngineAdapter(").substringBefore("\nclass ")
        assertTrue(section.contains("StudioBox30EngineAdapter(EngineId.$id,setOf(PhysicalBusId.$bus)"))
        if (dependency != null) assertTrue(section.contains("setOf(EngineId.$dependency)"))
        assertTrue(shell().contains("${name}EngineAdapter("))
    }
    private class Fixture(id: EngineId, bus: PhysicalBusId, deps: Set<EngineId> = emptySet(),
        private val status: EngineHealthState = EngineHealthState.UNVERIFIED) :
        StudioBox30EngineAdapter(id, setOf(bus), deps) {
        override fun observe() = Observation(status, "JVM fixture only")
    }
    @Test fun usbDetectionContract() = contract("UsbDetection","USB_DETECTION","USB_HOST_BUS")
    @Test fun usbSerialContract() = contract("UsbSerial","USB_SERIAL","USB_HOST_BUS","USB_DETECTION")
    @Test fun uartContract() = contract("UartTransport","UART_TRANSPORT","SERIAL_UART_ENDPOINT","USB_SERIAL")
    @Test fun bleContract() = contract("BleTransport","BLE_TRANSPORT","BLUETOOTH_ADAPTER")
    @Test fun intelligenceContract() = contract("DeviceIntelligence","DEVICE_INTELLIGENCE","INTERNAL_SOFTWARE")
    @Test fun securityContract() = contract("SecurityPolicy","SECURITY_POLICY_ENGINE","INTERNAL_SOFTWARE")
    @Test fun registryLifecycleFixture() = runBlocking {
        val engines = listOf(
            Fixture(EngineId.USB_DETECTION,PhysicalBusId.USB_HOST_BUS),
            Fixture(EngineId.USB_SERIAL,PhysicalBusId.USB_HOST_BUS,setOf(EngineId.USB_DETECTION)),
            Fixture(EngineId.UART_TRANSPORT,PhysicalBusId.SERIAL_UART_ENDPOINT,setOf(EngineId.USB_SERIAL)),
            Fixture(EngineId.BLE_TRANSPORT,PhysicalBusId.BLUETOOTH_ADAPTER),
            Fixture(EngineId.DEVICE_INTELLIGENCE,PhysicalBusId.INTERNAL_SOFTWARE),
            Fixture(EngineId.SECURITY_POLICY_ENGINE,PhysicalBusId.INTERNAL_SOFTWARE,status=EngineHealthState.LOCKED))
        val r = HardwareServiceRegistry(engines)
        try {
            val reports = r.initializeAll()
            assertEquals(engines.map { it.engineId }.toSet(), reports.keys)
            assertTrue(reports.values.none { it.status == EngineHealthState.OPERATIONAL })
            assertEquals(EngineHealthState.LOCKED,reports[EngineId.SECURITY_POLICY_ENGINE]?.status)
        } finally { r.shutdownAll() }
        Unit
    }
    @Test fun bridgeCandidateContract() {
        val s=adapters().substringAfter("class UartTransportEngineAdapter").substringBefore("class BleTransportEngineAdapter")
        assertTrue(s.contains("0x10C4") && s.contains("0xEA60"))
        assertTrue(s.contains("Observation(EngineHealthState.UNVERIFIED"))
        assertTrue(s.contains("CANDIDATE framing is not downstream verification"))
        assertFalse(s.contains("EngineHealthState.OPERATIONAL"))
    }
    @Test fun lockedContract() {
        val s=adapters().substringAfter("class SecurityPolicyEngineAdapter")
        assertTrue(s.contains("Authorization.LOCKED"))
        assertTrue(s.contains("Observation(EngineHealthState.LOCKED"))
        assertFalse(s.contains("EngineHealthState.FAILED"))
    }
    @Test fun historicalIntelligenceContract() {
        val s=adapters().substringAfter("class DeviceIntelligenceEngineAdapter").substringBefore("class SecurityPolicyEngineAdapter")
        assertTrue(s.contains("owner.refresh()"))
        assertTrue(s.contains("Observation(EngineHealthState.UNVERIFIED"))
        assertFalse(s.contains("EngineHealthState.OPERATIONAL"))
    }
    @Test fun unverifiedHasNoSuccessTimestamp() = runBlocking {
        val e=Fixture(EngineId.UART_TRANSPORT,PhysicalBusId.SERIAL_UART_ENDPOINT)
        val h=e.performHealthCheck()
        assertEquals(EngineHealthState.UNVERIFIED,h.status)
        assertNull(h.lastSuccessEpochMs)
        assertFalse(h.recoveryEligible)
    }
    @Test fun lockedIsNotFailure() = runBlocking {
        val e=Fixture(EngineId.SECURITY_POLICY_ENGINE,PhysicalBusId.INTERNAL_SOFTWARE,status=EngineHealthState.LOCKED)
        assertTrue(e.initialize().success)
        assertEquals(EngineHealthState.LOCKED,e.performHealthCheck().status)
    }
    @Test fun refreshDoesNotClaimRecovery() = runBlocking {
        val e=Fixture(EngineId.USB_SERIAL,PhysicalBusId.USB_HOST_BUS)
        val result=e.safeRecover()
        assertTrue(result.attempted)
        assertFalse(result.recovered)
    }
    @Test fun adapterShutdownIdempotent() = runBlocking {
        val e=Fixture(EngineId.USB_SERIAL,PhysicalBusId.USB_HOST_BUS)
        assertTrue(e.shutdown().success)
        assertTrue(e.shutdown().success)
        assertEquals(EngineHealthState.DISABLED,e.performHealthCheck().status)
        assertFalse(e.safeRecover().attempted)
    }
    @Test fun shellStartupContract() {
        val s=shell()
        assertTrue(s.contains("HardwareServiceRegistry(adapters)"))
        assertTrue(s.contains("healthMonitor.bindTo(sessionController, serviceRegistry)"))
        assertTrue(s.contains("incidentEngine.bindTo(healthMonitor, sessionController)"))
        assertTrue(s.contains("serviceRegistry.initializeAll()"))
    }
    @Test fun shellFlowsContract() {
        val s=shell()
        listOf("navigationState: StateFlow<StudioBoxNavigationState>","sessionSnapshot: StateFlow<CentralSessionSnapshot>","healthSnapshot: StateFlow<SystemHealthSnapshot>","incidentSnapshot: StateFlow<IncidentSnapshot>").forEach { assertTrue(s.contains(it)) }
    }
    @Test fun navigationContract() {
        val s=shell().substringAfter("fun onSelectTab").substringBefore("suspend fun onDisarmRequested")
        assertTrue(s.contains("it.selectTab(tab)") && s.contains("it.navigateBack()"))
        assertTrue(s.contains("mutableNavigation.update(transform)"))
        assertFalse(s.contains("coordinator.reset()"))
        assertFalse(s.contains("WriteGate.disarm()"))
    }
    private fun session(block: suspend (CentralSessionController,Long)->Unit) = runBlocking {
        val c=CentralSessionController()
        try {
            val g=c.beginSession("USB_SERIAL","stage10-test")
            assertTrue(c.markConnected(g))
            WriteGate.arm("stage10-test")
            assertTrue(c.armSession(g,"stage10-test"))
            block(c,g)
        } finally { c.shutdown(); WriteGate.disarm() }
    }
    @Test fun navigationPreservesArmedSession() = session { c,_ ->
        val before=c.state.value
        val n=StudioBoxNavigationState()
        assertEquals(n,n.selectTab(StudioBoxTab.DEVICES).navigateBack())
        assertEquals(before,c.state.value)
        assertTrue(WriteGate.allowed("stage10-test",true))
    }
    @Test fun disarmPreservesCentralAttachment() = session { c,_ ->
        val id=c.state.value.sessionId
        WriteGate.disarm()
        c.disarmAndRevoke("user_disarm")
        assertEquals(id,c.state.value.sessionId)
        assertEquals(CentralConnectionState.CONNECTED,c.state.value.connectionState)
        assertFalse(WriteGate.allowed("stage10-test",true))
    }
    @Test fun shellDisarmContract() {
        val s=shell().substringAfter("suspend fun onDisarmRequested").substringBefore("suspend fun onDisconnectRequested")
        assertTrue(s.contains("WriteGate.disarm()"))
        assertTrue(s.contains("sessionController.disarmAndRevoke(\"user_disarm\")"))
        assertFalse(s.contains("intelligenceCoordinator.cancel()"))
        assertFalse(s.contains("coordinator.reset()"))
    }
    @Test fun disconnectCurrentGeneration() = session { c,g ->
        c.onTransportDisconnected(g,"user_disconnect")
        assertEquals(CentralConnectionState.DISCONNECTED,c.state.value.connectionState)
        assertFalse(WriteGate.allowed("stage10-test",true))
    }
    @Test fun shellDisconnectContract() {
        val s=shell().substringAfter("suspend fun onDisconnectRequested").substringBefore("private suspend fun refreshInternal")
        assertTrue(s.contains("sessionSnapshot.value.generation != generation"))
        assertTrue(s.contains("coordinator.reset()"))
        assertTrue(s.contains("sessionController.onTransportDisconnected(generation"))
    }
    @Test fun refreshContract() {
        val s=shell()
        assertTrue(s.contains("serviceRegistry.performHealthCheck(it.engineId)"))
        assertTrue(s.contains("healthMonitor.evaluateStaleness()"))
    }
    @Test fun recoveryContract() {
        val s=shell()
        assertTrue(s.contains("recoverySupervisor.recover(incidentId, refreshAction"))
        val caller=s.substringAfter("private fun recoveryAllowed()").substringBefore("suspend fun initialize()")
        assertTrue(caller.contains("recheckSafe(s,coordinator.transportObservation.value)"))
        assertTrue(caller.contains("StudioBox25Coordinator.Authorization.LOCKED"))
        val guard=s.substringAfter("internal fun recheckSafe(").substringBefore("internal fun recheckBlock(")
        assertTrue(guard.contains("state.uncertainInFlightOperationId == null"))
        assertTrue(guard.contains("!state.isOperationInFlight"))
        assertTrue(guard.contains("state.authorizationState != CentralAuthorizationState.ARMED"))
        assertTrue(guard.contains("!owner.gateArmed") && guard.contains("owner.activeWriteId == null") &&
            guard.contains("owner.uncertainWriteId == null"))
        val recovery=s.substringAfter("private suspend fun recoverLocked(").substringBefore("suspend fun shutdown()")
        assertTrue(recovery.contains("destructiveOrStateChanging = !recoveryAllowed()"))
        assertTrue(s.contains("uncertainOperationId = { sessionSnapshot.value.uncertainInFlightOperationId ?: coordinator.transportObservation.value.uncertainWriteId }"))
        assertFalse(s.contains("WriteGate.arm("))
        assertFalse(adapters().contains("WriteGate.arm("))
    }
    @Test fun shutdownContract() {
        val s=shell().substringAfter("suspend fun shutdown()")
        assertTrue(s.contains("if (closed) return@withLock"))
        val order=listOf("recoverySupervisor.shutdown()","incidentEngine.shutdown()","healthMonitor.shutdown()","serviceRegistry.shutdownAll()").map { s.indexOf(it) }
        assertTrue(order.all { it >= 0 })
        assertEquals(order.sorted(),order)
    }
}
