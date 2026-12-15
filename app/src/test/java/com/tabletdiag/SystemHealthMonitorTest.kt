package com.tabletdiag

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** JVM fixtures only: no physical hardware certification or hardware writes. */
class SystemHealthMonitorTest {
    private val id = MonitoredComponentId.USB_SERIAL
    private val self = MonitoredComponentId.HEALTH_MONITOR_SELF
    private val gate = MonitoredComponentId.CONFIRMATION_GATE
    private fun SystemHealthMonitor.record(id: MonitoredComponentId = this@SystemHealthMonitorTest.id) =
        snapshot.value.records.getValue(id)
    private fun scenario(block: suspend SystemHealthMonitor.() -> Unit) = runBlocking {
        val m = SystemHealthMonitor(clock = { 1000L }, defaultStaleAfterMs = 100L)
        try { withTimeout(10000L) { m.block() } } finally { m.shutdown() }
    }
    private suspend fun SystemHealthMonitor.observe(state: EngineHealthState) =
        recordObservation(record().copy(status = state))
    private suspend fun SystemHealthMonitor.success() =
        recordSuccess(id, VerificationLevel.LEVEL_2_AUTOMATED, "JVM fixture completed")
    private suspend fun SystemHealthMonitor.awaitState(id: MonitoredComponentId, state: EngineHealthState) {
        withTimeout(5000L) { snapshot.first { it.records.getValue(id).status == state } }
    }

    @Test fun initialBaseline() = scenario {
        val s = snapshot.value
        assertEquals(36, s.records.size)
        assertEquals(MonitoredComponentId.values().toSet(), s.records.keys)
        assertTrue(s.records.values.all { it.status == EngineHealthState.UNKNOWN &&
            it.verificationLevel == VerificationLevel.UNVERIFIED })
        assertFalse(s.hasActiveAlert)
        assertNull(s.primaryAlertSummary)
        assertEquals(36, s.unverifiedCount)
        assertEquals(36, s.staleCount)
    }

    @Test fun engineMapping() = scenario {
        assertEquals(21, EngineId.values().map { MonitoredComponentId.fromEngineId(it) }.toSet().size)
        EngineId.values().forEach { assertEquals(it.name, MonitoredComponentId.fromEngineId(it).name) }
    }

    @Test fun initializationObservationIsNotSuccess() = scenario {
        recordObservation(record().copy(status = EngineHealthState.OPERATIONAL,
            verificationLevel = VerificationLevel.LEVEL_4_PHYSICAL, lastSuccessEpochMs = 1000L))
        assertEquals(EngineHealthState.ONLINE, record().status)
        assertEquals(VerificationLevel.UNVERIFIED, record().verificationLevel)
        assertNull(record().lastSuccessEpochMs)
    }

    @Test fun explicitSuccess() = scenario {
        success()
        assertEquals(EngineHealthState.OPERATIONAL, record().status)
        assertEquals(VerificationLevel.LEVEL_2_AUTOMATED, record().verificationLevel)
        assertEquals(1000L, record().lastSuccessEpochMs!!)
        assertEquals(2, snapshot.value.operationalCount)
    }

    @Test fun everyHealthState() = scenario {
        assertEquals(16, EngineHealthState.values().size)
        for (state in EngineHealthState.values()) {
            if (state == EngineHealthState.OPERATIONAL) success() else observe(state)
            assertEquals(state, record().status)
        }
    }

    @Test fun aggregateCounters() = scenario {
        val states = listOf(EngineHealthState.STANDBY, EngineHealthState.DEGRADED,
            EngineHealthState.NOT_RESPONDING, EngineHealthState.FAILED, EngineHealthState.OFFLINE,
            EngineHealthState.DISCONNECTED, EngineHealthState.LOCKED)
        val ids = MonitoredComponentId.values().filter { it != id && it != self }
        states.forEachIndexed { i, state -> recordObservation(record(ids[i]).copy(status = state)) }
        success()
        val s = snapshot.value
        assertEquals(2, s.operationalCount)
        assertEquals(1, s.standbyCount)
        assertEquals(2, s.degradedCount)
        assertEquals(1, s.failedCount)
        assertEquals(2, s.offlineOrDisconnectedCount)
        assertEquals(1, s.lockedCount)
        assertEquals(35, s.unverifiedCount)
        assertEquals(27, s.staleCount)
        assertTrue(s.hasActiveAlert)
    }

    @Test fun emptyScanStandby() = scenario {
        recordBluetoothScan(0)
        assertEquals(EngineHealthState.STANDBY, record(MonitoredComponentId.BLE_TRANSPORT).status)
        assertFalse(snapshot.value.hasActiveAlert)
        assertEquals(0, snapshot.value.failedCount)
    }

    @Test fun nonemptyScanOnline() = scenario {
        recordBluetoothScan(2)
        assertEquals(EngineHealthState.ONLINE, record(MonitoredComponentId.BLE_TRANSPORT).status)
        assertFalse(snapshot.value.hasActiveAlert)
    }

    @Test fun disarmedIsLocked() = scenario {
        recordPermissionState(gate, AuthorizationStatus.LOCKED)
        assertEquals(EngineHealthState.LOCKED, record(gate).status)
        assertEquals(0, snapshot.value.failedCount)
        assertFalse(snapshot.value.hasActiveAlert)
    }

    @Test fun missingPermissionIsLocked() = scenario {
        recordPermissionState(id, AuthorizationStatus.UNKNOWN, listOf("USB"))
        assertEquals(AuthorizationStatus.PERMISSION_REQUIRED, record().authorizationStatus)
        assertEquals(EngineHealthState.LOCKED, record().status)
    }

    @Test fun lockedFailureRemainsLocked() = scenario {
        recordPermissionState(id, AuthorizationStatus.REVOKED)
        recordFailure(id, "Authorization revoked")
        assertEquals(EngineHealthState.LOCKED, record().status)
        assertEquals(0, snapshot.value.failedCount)
    }

    @Test fun permissionRestorationNotSuccess() = scenario {
        recordPermissionState(id, AuthorizationStatus.PERMISSION_DENIED)
        recordPermissionState(id, AuthorizationStatus.AUTHORIZED)
        assertEquals(EngineHealthState.UNKNOWN, record().status)
        assertNull(record().lastSuccessEpochMs)
    }

    @Test fun bridgeOnlyAwaitingResponse() = scenario {
        recordBridgeDetected()
        for (component in listOf(MonitoredComponentId.UART_TRANSPORT, MonitoredComponentId.UART_FRAMING_CONFIG,
            MonitoredComponentId.PROTOCOL_ANALYZER, MonitoredComponentId.PROTOCOL_DECODER,
            MonitoredComponentId.SERIAL_TX_PATH, MonitoredComponentId.SERIAL_RX_PATH)) {
            assertEquals(EngineHealthState.AWAITING_RESPONSE, record(component).status)
            assertEquals(VerificationLevel.UNVERIFIED, record(component).verificationLevel)
        }
    }

    @Test fun bridgeResetsPriorDownstreamEvidence() = scenario {
        val decoder = MonitoredComponentId.PROTOCOL_DECODER
        recordSuccess(decoder, VerificationLevel.LEVEL_2_AUTOMATED, "Fixture response")
        recordBridgeDetected()
        assertNull(record(decoder).lastSuccessEpochMs)
        assertEquals(VerificationLevel.UNVERIFIED, record(decoder).verificationLevel)
    }

    @Test fun freshEvidence() = scenario {
        success()
        evaluateStaleness(1099L)
        assertFalse(record().isEvidenceStale(1099L))
        assertEquals(34, snapshot.value.staleCount)
    }

    @Test fun expiredEvidence() = scenario {
        success()
        evaluateStaleness(1101L)
        assertTrue(record().isEvidenceStale(1101L))
        assertEquals(35, snapshot.value.staleCount)
        assertEquals(EngineHealthState.OPERATIONAL, record().status)
        assertTrue(snapshot.value.hasActiveAlert)
    }

    @Test fun exactExpiryBoundary() = scenario {
        success()
        evaluateStaleness(1100L)
        assertTrue(record().isEvidenceStale(1100L))
    }

    @Test fun clockRollback() = scenario {
        success()
        evaluateStaleness(999L)
        assertTrue(record().isEvidenceStale(999L))
        assertEquals(35, snapshot.value.staleCount)
        assertEquals(EngineHealthState.OPERATIONAL, record().status)
    }

    @Test fun failureAlertAndRecoveryHistory() = scenario {
        recordFailure(id, "Fixture fault", "E1")
        assertEquals(EngineHealthState.FAILED, record().status)
        assertEquals("E1", record().errorCode)
        assertTrue(snapshot.value.primaryAlertSummary!!.contains("Fixture fault"))
        recordRecoveryAttempt(id, "Attempt failed")
        assertEquals(1, record().recoveryAttempts)
        assertEquals("Attempt failed", record().lastRecoveryResult)
        assertEquals(EngineHealthState.FAILED, record().status)
    }

    @Test fun selfEvaluation() = scenario {
        evaluateStaleness(1234L)
        assertEquals(EngineHealthState.OPERATIONAL, record(self).status)
        assertEquals(1234L, record(self).lastSuccessEpochMs!!)
        assertEquals(VerificationLevel.UNVERIFIED, record(self).verificationLevel)
    }

    @Test fun selfEvaluationException() = scenario {
        recordBluetoothScan(-1)
        assertEquals(EngineHealthState.FAILED, record(self).status)
        assertTrue(snapshot.value.hasActiveAlert)
        evaluateStaleness(1000L)
        assertEquals(EngineHealthState.OPERATIONAL, record(self).status)
    }

    @Test fun shutdownIdempotent() = scenario {
        success()
        shutdown()
        val before = snapshot.value
        shutdown()
        recordFailure(id, "Ignored after shutdown")
        assertEquals(before, snapshot.value)
    }

    @Test fun defensiveCollections() = scenario {
        val functions = mutableListOf("Read")
        val deps = mutableSetOf(MonitoredComponentId.USB_DETECTION)
        val permissions = mutableListOf("USB")
        recordObservation(record().copy(affectedFunctions = functions, dependencies = deps,
            missingPermissions = permissions))
        val before = snapshot.value
        functions.clear(); deps.clear(); permissions.clear()
        assertEquals(listOf("Read"), record().affectedFunctions)
        assertEquals(setOf(MonitoredComponentId.USB_DETECTION), record().dependencies)
        assertEquals(listOf("USB"), record().missingPermissions)
        val newPermissions = mutableListOf("BLE")
        recordPermissionState(id, AuthorizationStatus.PERMISSION_REQUIRED, newPermissions)
        newPermissions.clear()
        assertEquals(listOf("BLE"), record().missingPermissions)
        assertEquals(listOf("USB"), before.records.getValue(id).missingPermissions)
    }

    private class FixtureEngine : ManagedHardwareEngine {
        override val engineId = EngineId.USB_SERIAL
        override val requiredBuses = emptySet<PhysicalBusId>()
        override val dependencies = emptySet<EngineId>()
        override suspend fun initialize() = EngineOperationResult(engineId, true, EngineHealthState.OPERATIONAL)
        override suspend fun performHealthCheck() = EngineHealthReport(engineId, EngineHealthState.DEGRADED,
            "Fixture degraded", "None", null, false, 1001L)
        override suspend fun safeRecover() = RecoveryAttemptResult(engineId, false, false, EngineHealthState.DEGRADED)
        override suspend fun shutdown() = EngineOperationResult(engineId, true, EngineHealthState.OFFLINE)
    }

    @Test fun registryEvents() = scenario {
        val registry = HardwareServiceRegistry(listOf(FixtureEngine()), clock = { 1000L })
        val controller = CentralSessionController()
        try {
            bindTo(controller, registry)
            registry.initializeAll()
            awaitState(id, EngineHealthState.ONLINE)
            assertNull(record().lastSuccessEpochMs)
            success()
            assertEquals(EngineHealthState.OPERATIONAL, record().status)
            registry.performHealthCheck(EngineId.USB_SERIAL)
            awaitState(id, EngineHealthState.DEGRADED)
            assertEquals("Fixture degraded", record().failureReason)
        } finally { shutdown(); registry.shutdownAll(); controller.shutdown() }
    }

    @Test fun sessionEvents() = scenario {
        val registry = HardwareServiceRegistry(emptyList())
        val controller = CentralSessionController()
        val session = MonitoredComponentId.CENTRAL_SESSION_CONTROLLER
        try {
            WriteGate.disarm()
            bindTo(controller, registry)
            awaitState(gate, EngineHealthState.LOCKED)
            val generation = controller.beginSession("fixture", "health-test-target")
            awaitState(session, EngineHealthState.STANDBY)
            assertTrue(controller.markConnected(generation))
            awaitState(session, EngineHealthState.ONLINE)
            assertFalse(controller.armSession(generation, "health-test-target"))
            WriteGate.arm("health-test-target")
            assertTrue(controller.armSession(generation, "health-test-target"))
            awaitState(gate, EngineHealthState.UNVERIFIED)
            controller.disarmAndRevoke("Fixture disarm")
            awaitState(gate, EngineHealthState.LOCKED)
            assertEquals(AuthorizationStatus.REVOKED, record(gate).authorizationStatus)
            controller.onTransportDisconnected(controller.state.value.generation)
            awaitState(session, EngineHealthState.DISCONNECTED)
        } finally { shutdown(); controller.shutdown(); registry.shutdownAll(); WriteGate.disarm() }
    }
}
