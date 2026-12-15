package com.tabletdiag

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** JVM-only behavioral fixtures; no physical hardware certification. */
class HardwareServiceRegistryTest {
    private val usb = EngineId.USB_DETECTION
    private val ble = EngineId.BLE_TRANSPORT
    private val intel = EngineId.DEVICE_INTELLIGENCE
    private val security = EngineId.SECURITY_POLICY_ENGINE
    private val online = EngineHealthState.OPERATIONAL
    private fun ok(id: EngineId) = EngineOperationResult(id, true, online)
    private inner class Fake(
        override val engineId: EngineId,
        override val dependencies: Set<EngineId> = emptySet(),
        override val requiredBuses: Set<PhysicalBusId> = emptySet()
    ) : ManagedHardwareEngine {
        var init: suspend () -> EngineOperationResult = { ok(engineId) }
        var health: suspend () -> EngineHealthReport = { observation() }
        var recover: suspend () -> RecoveryAttemptResult = { RecoveryAttemptResult(engineId, true, true, online) }
        var close: suspend () -> EngineOperationResult = { ok(engineId) }
        val recoverCalls = AtomicInteger()
        fun observation(state: EngineHealthState = online, eligible: Boolean = false) =
            EngineHealthReport(engineId, state, null, "Ready", 1L, eligible, 2L)
        override suspend fun initialize() = init()
        override suspend fun performHealthCheck() = health()
        override suspend fun safeRecover(): RecoveryAttemptResult { recoverCalls.incrementAndGet(); return recover() }
        override suspend fun shutdown() = close()
    }
    private fun scenario(vararg engines: Fake, depth: Int = 4, timeout: Long = 3000,
                         block: suspend CoroutineScope.(HardwareServiceRegistry) -> Unit) {
        runBlocking {
            val r = HardwareServiceRegistry(engines.toList(), depth, timeout)
            try { withTimeout(12000) { block(r) } }
            finally { r.shutdownAll() }
        }
    }
    private fun invalid(vararg engines: Fake) {
        try { HardwareServiceRegistry(engines.toList()); fail("Invalid graph accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun engineIds() {
        assertEquals("USB_DETECTION USB_SERIAL UART_TRANSPORT BLE_TRANSPORT NORDIC_UART USB_BULK USB_CONTROL ADB_BRIDGE FASTBOOT_BRIDGE OTG_STORAGE ETHERNET_BRIDGE ROOT_DIAGNOSTICS FIRMWARE_ENGINE MEMORY_ENGINE FILE_MANAGER PROTOCOL_ANALYZER COMMAND_LEARNER DEVICE_INTELLIGENCE PERSISTENT_LOGGER SECURITY_POLICY_ENGINE HEALTH_MONITOR".split(" ").toSet(), EngineId.values().map { it.name }.toSet())
    }
    @Test fun busPriorities() {
        assertEquals(5, PhysicalBusId.values().size)
        assertEquals(listOf(10,20,30,40,50), PhysicalBusId.values().map { it.lockPriority }.sorted())
    }
    @Test fun healthStates() {
        assertEquals("OPERATIONAL ONLINE STANDBY OFFLINE DISCONNECTED NOT_RESPONDING DEGRADED FAILED DISABLED LOCKED UNSUPPORTED UNVERIFIED NOT_IMPLEMENTED RECOVERING UNKNOWN AWAITING_RESPONSE".split(" ").toSet(), EngineHealthState.values().map { it.name }.toSet())
    }
    @Test fun initializationExceptionIsolated() {
        val a = Fake(usb).apply { init = { error("fixture") } }
        scenario(a, Fake(ble), Fake(intel), Fake(security)) { r ->
            val reports = r.initializeAll()
            assertEquals(EngineHealthState.FAILED, reports[usb]?.status)
            listOf(ble,intel,security).forEach { assertEquals(online, reports[it]?.status) }
        }
    }
    @Test fun initializationFailureIsolated() {
        val a = Fake(usb).apply { init = { EngineOperationResult(usb,false,EngineHealthState.FAILED) } }
        scenario(a, Fake(ble), Fake(intel), Fake(security)) { r ->
            val reports = r.initializeAll()
            assertEquals(EngineHealthState.FAILED, reports[usb]?.status)
            listOf(ble,intel,security).forEach { assertEquals(online, reports[it]?.status) }
        }
    }
    @Test fun operationExceptionIsolated() = scenario(Fake(usb),Fake(ble)) { r ->
        r.initializeAll()
        assertFalse(r.enqueueOperation(usb) { error("fixture") }.success)
        assertTrue(r.enqueueOperation(ble) { ok(ble) }.success)
        assertTrue(r.enqueueOperation(usb) { ok(usb) }.success)
    }
    @Test fun missingDependency() { invalid(Fake(usb,setOf(ble))) }
    @Test fun twoNodeCycle() { invalid(Fake(usb,setOf(ble)),Fake(ble,setOf(usb))) }
    @Test fun threeNodeCycle() { invalid(Fake(usb,setOf(ble)),Fake(ble,setOf(intel)),Fake(intel,setOf(usb))) }
    @Test fun forwardOrder() {
        val trace = mutableListOf<EngineId>()
        val a = Fake(usb).apply { init = { trace.add(usb); ok(usb) } }
        val b = Fake(ble,setOf(usb)).apply { init = { trace.add(ble); ok(ble) } }
        val c = Fake(intel,setOf(ble)).apply { init = { trace.add(intel); ok(intel) } }
        scenario(c,b,a) { r -> r.initializeAll(); assertEquals(listOf(usb,ble,intel),trace) }
    }
    @Test fun reverseOrder() {
        val trace = mutableListOf<EngineId>()
        val a = Fake(usb).apply { close = { trace.add(usb); ok(usb) } }
        val b = Fake(ble,setOf(usb)).apply { close = { trace.add(ble); ok(ble) } }
        val c = Fake(intel,setOf(ble)).apply { close = { trace.add(intel); ok(intel) } }
        scenario(a,b,c) { r -> r.initializeAll(); r.shutdownAll(); assertEquals(listOf(intel,ble,usb),trace) }
    }
    @Test fun repeatShutdown() {
        val count = AtomicInteger()
        val a = Fake(usb).apply { close = { count.incrementAndGet(); ok(usb) } }
        scenario(a) { r -> r.initializeAll(); r.shutdownAll(); r.shutdownAll(); assertEquals(1,count.get()) }
    }
    @Test fun failedDependencyBlocksDependent() {
        val a = Fake(usb).apply { init = { error("fixture") } }
        val b = Fake(ble,setOf(usb)).apply { init = { fail("Dependent executed"); ok(ble) } }
        scenario(a,b) { r -> assertEquals(EngineHealthState.OFFLINE,r.initializeAll()[ble]?.status) }
    }
    @Test fun oppositeBusSetsSerialize() {
        val x = PhysicalBusId.USB_HOST_BUS
        val y = PhysicalBusId.BLUETOOTH_ADAPTER
        scenario(Fake(usb,requiredBuses=linkedSetOf(x,y)),Fake(ble,requiredBuses=linkedSetOf(y,x))) { r ->
            r.initializeAll()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val active = AtomicInteger()
            val a = async { r.enqueueOperation(usb) {
                assertEquals(1,active.incrementAndGet())
                try { entered.complete(Unit); release.await(); ok(usb) } finally { active.decrementAndGet() }
            } }
            entered.await()
            val b = async(start=CoroutineStart.UNDISPATCHED) { r.enqueueOperation(ble) {
                assertEquals(1,active.incrementAndGet())
                try { ok(ble) } finally { active.decrementAndGet() }
            } }
            release.complete(Unit)
            assertTrue(a.await().success); assertTrue(b.await().success)
        }
    }
    @Test fun cancellationReleasesBus() {
        val bus = setOf(PhysicalBusId.USB_HOST_BUS)
        scenario(Fake(usb,requiredBuses=bus),Fake(ble,requiredBuses=bus)) { r ->
            r.initializeAll()
            val entered = CompletableDeferred<Unit>()
            val cancel = CompletableDeferred<Unit>()
            val a = async { r.enqueueOperation(usb) { entered.complete(Unit); cancel.await(); throw CancellationException("fixture") } }
            entered.await(); cancel.complete(Unit)
            assertFalse(a.await().success)
            assertTrue(r.enqueueOperation(ble) { ok(ble) }.success)
        }
    }
    @Test fun boundedQueueOverflowPreservesEarlierWork() = scenario(Fake(usb),depth=1) { r ->
        r.initializeAll()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val a = async { r.enqueueOperation(usb) { entered.complete(Unit); release.await(); count.incrementAndGet(); ok(usb) } }
        entered.await()
        val b = async(start=CoroutineStart.UNDISPATCHED) { r.enqueueOperation(usb) { count.incrementAndGet(); ok(usb) } }
        val overflow = r.enqueueOperation(usb) { error("Overflow executed") }
        assertFalse(overflow.success); assertEquals("Queue overflow",overflow.failureReason)
        release.complete(Unit)
        assertTrue(a.await().success); assertTrue(b.await().success); assertEquals(2,count.get())
    }
    @Test fun initializationTimeout() {
        val a = Fake(usb).apply { init = { awaitCancellation() } }
        scenario(a,timeout=100) { r -> assertEquals(EngineHealthState.NOT_RESPONDING,r.initializeAll()[usb]?.status) }
    }
    @Test fun healthTimeout() {
        val a = Fake(usb).apply { health = { awaitCancellation() } }
        scenario(a,timeout=100) { r -> r.initializeAll(); assertEquals(EngineHealthState.NOT_RESPONDING,r.performHealthCheck(usb).status) }
    }
    @Test fun operationTimeout() = scenario(Fake(usb),timeout=100) { r ->
        r.initializeAll()
        val result = r.enqueueOperation(usb) { awaitCancellation() }
        assertFalse(result.success); assertEquals(EngineHealthState.NOT_RESPONDING,result.status)
    }
    @Test fun staleOperationAfterRecovery() {
        val a = Fake(usb).apply { health = { observation(eligible=true) } }
        scenario(a) { r ->
            r.initializeAll(); r.performHealthCheck(usb)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val work = async { r.enqueueOperation(usb) { entered.complete(Unit); release.await(); ok(usb) } }
            entered.await()
            val recovery = async(start=CoroutineStart.UNDISPATCHED) { r.safeRecover(usb) }
            assertEquals(EngineHealthState.RECOVERING,r.healthReports.value[usb]?.status)
            release.complete(Unit)
            assertFalse(work.await().success); assertTrue(recovery.await().recovered)
        }
    }
    @Test fun staleHealthAfterShutdown() {
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val a = Fake(usb).apply { health = { entered.complete(Unit); release.await(); observation() } }
        scenario(a) { r ->
            r.initializeAll()
            val check = async { r.performHealthCheck(usb) }
            entered.await()
            val shutdown = async(start=CoroutineStart.UNDISPATCHED) { r.shutdownAll() }
            release.complete(Unit); check.await(); shutdown.await()
            assertEquals(EngineHealthState.OFFLINE,r.healthReports.value[usb]?.status)
        }
    }
    @Test fun recoveryIneligible() {
        val a = Fake(usb)
        scenario(a) { r -> r.initializeAll(); assertFalse(r.safeRecover(usb).attempted); assertEquals(0,a.recoverCalls.get()) }
    }
    @Test fun recoveryDoesNotReplayOperation() {
        val a = Fake(usb).apply { health = { observation(eligible=true) } }
        val count = AtomicInteger()
        scenario(a) { r ->
            r.initializeAll(); r.performHealthCheck(usb)
            assertFalse(r.enqueueOperation(usb) { count.incrementAndGet(); error("Uncertain fixture") }.success)
            assertTrue(r.safeRecover(usb).recovered)
            assertEquals(1,count.get()); assertEquals(1,a.recoverCalls.get())
        }
    }
    @Test fun recoveryDoesNotInvokeAuthorizationAction() {
        val a = Fake(usb).apply { health = { observation(eligible=true) } }
        val authorizationCalls = AtomicInteger()
        scenario(a) { r ->
            r.initializeAll(); r.performHealthCheck(usb)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val active = async { r.enqueueOperation(usb) { entered.complete(Unit); release.await(); ok(usb) } }
            entered.await()
            val queued = async(start=CoroutineStart.UNDISPATCHED) { r.enqueueOperation(usb) { authorizationCalls.incrementAndGet(); ok(usb) } }
            val recovery = async(start=CoroutineStart.UNDISPATCHED) { r.safeRecover(usb) }
            release.complete(Unit)
            assertFalse(active.await().success); assertFalse(queued.await().success)
            assertTrue(recovery.await().recovered); assertEquals(0,authorizationCalls.get())
        }
    }
    @Test fun healthUnknownBeforeStartup() = scenario(Fake(usb)) { r ->
        assertEquals(EngineHealthState.UNKNOWN,r.healthReports.value[usb]?.status)
        r.initializeAll(); assertEquals(online,r.healthReports.value[usb]?.status)
    }
    @Test fun standbyHealthDistinct() {
        val a = Fake(usb).apply { health = { observation(EngineHealthState.STANDBY) } }
        scenario(a) { r -> r.initializeAll(); r.performHealthCheck(usb); assertEquals(EngineHealthState.STANDBY,r.healthReports.value[usb]?.status) }
    }
    @Test fun failedHealthDistinct() {
        val a = Fake(usb).apply { health = { observation(EngineHealthState.FAILED) } }
        scenario(a) { r -> r.initializeAll(); r.performHealthCheck(usb); assertEquals(EngineHealthState.FAILED,r.healthReports.value[usb]?.status) }
    }
    @Test fun lockedHealthDistinct() {
        val a = Fake(usb).apply { health = { observation(EngineHealthState.LOCKED) } }
        scenario(a) { r -> r.initializeAll(); r.performHealthCheck(usb); assertEquals(EngineHealthState.LOCKED,r.healthReports.value[usb]?.status) }
    }
    @Test fun operationRejectedAfterShutdown() = scenario(Fake(usb)) { r ->
        r.initializeAll(); r.shutdownAll()
        assertFalse(r.enqueueOperation(usb) { error("Closed registry executed") }.success)
    }
    @Test fun recoveryFailureReported() {
        val a = Fake(usb).apply {
            health = { observation(eligible=true) }
            recover = { RecoveryAttemptResult(usb,true,false,EngineHealthState.FAILED,"Fixture failure") }
        }
        scenario(a) { r ->
            r.initializeAll(); r.performHealthCheck(usb)
            assertFalse(r.safeRecover(usb).recovered)
            assertEquals(EngineHealthState.FAILED,r.healthReports.value[usb]?.status)
        }
    }
}
