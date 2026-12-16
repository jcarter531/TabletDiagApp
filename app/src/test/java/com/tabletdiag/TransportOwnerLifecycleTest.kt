package com.tabletdiag

import java.io.File
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Owner-evidence projection contracts, not simulated physical hardware acceptance. */
class TransportOwnerLifecycleTest {
    @After fun clearGate() { WriteGate.disarm() }

    private fun observation(rev: Long, binding: String = "binding-a",
        transport: String = "USB_SERIAL", ready: Boolean = false,
        armed: Boolean = false, target: String = "target-a") =
        TransportOwnerObservation(rev, binding, "session-$binding", transport, target, ready, armed)

    private fun source(name: String): String {
        val path = "src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(path), File("app", path)).first { it.isFile }.readText()
    }

    private fun owner(block: suspend (CentralSessionController) -> Unit) = runBlocking {
        val c = CentralSessionController.forTransportOwner()
        try { block(c) } finally { c.shutdown() }
    }

    @Test fun manualControllerRejectsOwnerObservations() = runBlocking {
        val c = CentralSessionController()
        try {
            assertFalse(c.observeTransportOwner(observation(1)))
            assertEquals(CentralConnectionState.DISCONNECTED, c.state.value.connectionState)
        } finally { c.shutdown() }
    }

    @Test fun absentOwnerCannotReportReadyOrArmed() {
        assertTrue(runCatching { TransportOwnerObservation(1, transportReady = true) }.isFailure)
        assertTrue(runCatching { TransportOwnerObservation(1, gateArmed = true) }.isFailure)
    }

    @Test fun partialOwnerIdentityRejected() {
        assertTrue(runCatching { TransportOwnerObservation(1, bindingId = "only") }.isFailure)
        assertTrue(runCatching { observation(1, target = "") }.isFailure)
    }

    @Test fun unverifiedNativeAndRootCannotClaimTransportReadiness() {
        listOf("USB","ADB","FASTBOOT","ROOT").forEach {
            assertTrue(it, runCatching { observation(1, transport = it, ready = true) }.isFailure)
        }
        assertTrue(runCatching { observation(1, transport = "ROOT", armed = true) }.isFailure)
    }

    @Test fun bluetoothConnectingCannotReportAuthorizedGate() {
        assertTrue(runCatching { observation(1, transport = "BLE", armed = true) }.isFailure)
        assertFalse(observation(1, transport = "BLE").transportReady)
    }

    @Test fun serialReadyPreservesActualOwnerIdentityAndGeneration() = owner { c ->
        assertTrue(c.observeTransportOwner(observation(1)))
        val attached = c.state.value
        assertEquals(CentralConnectionState.ATTACHING, attached.connectionState)
        assertEquals("session-binding-a", attached.sessionId)
        assertTrue(c.observeTransportOwner(observation(2, ready = true)))
        val ready = c.state.value
        assertEquals(CentralConnectionState.CONNECTED, ready.connectionState)
        assertEquals(attached.generation, ready.generation)
        assertEquals(attached.ownerBindingId, ready.ownerBindingId)
    }

    @Test fun nativeDescriptorRemainsUnverifiedEvenWithExternalGate() = owner { c ->
        assertTrue(c.observeTransportOwner(observation(1, transport = "ADB", armed = true)))
        val s = c.state.value
        assertEquals(CentralConnectionState.ATTACHING, s.connectionState)
        assertEquals(CentralAuthorizationState.ARMED, s.authorizationState)
        assertFalse(c.beginOperation(s.generation, "no-handshake"))
    }

    @Test fun readyBleGateIsObservationNotCentralGrant() = owner { c ->
        c.observeTransportOwner(observation(1, transport = "BLE", ready = true, armed = true))
        val s = c.state.value
        assertEquals(CentralConnectionState.CONNECTED, s.connectionState)
        assertEquals(CentralAuthorizationState.ARMED, s.authorizationState)
        assertFalse(c.armSession(s.generation, "target-a"))
        assertFalse(c.beginOperation(s.generation, "not-authority"))
        assertFalse(c.addRevocationListener { error("observer cannot own revocation") })
        assertTrue(runCatching { c.beginSession("USB","other") }.isFailure)
    }

    @Test fun staleAndDuplicateRevisionsIgnored() = owner { c ->
        assertTrue(c.observeTransportOwner(observation(4, ready = true)))
        assertFalse(c.observeTransportOwner(observation(4)))
        assertFalse(c.observeTransportOwner(TransportOwnerObservation(3)))
        assertEquals(CentralConnectionState.CONNECTED, c.state.value.connectionState)
        val old = c.state.value.generation
        // A conflated disarm/re-arm or readiness transition may have occurred.
        assertTrue(c.observeTransportOwner(observation(7, ready = true)))
        assertEquals(old + 1, c.state.value.generation)
    }

    @Test fun sameBindingCannotChangeTargetOrTransport() = owner { c ->
        c.observeTransportOwner(observation(1))
        assertFalse(c.observeTransportOwner(observation(2, target = "other")))
        assertFalse(c.observeTransportOwner(observation(3, transport = "BLE")))
        assertTrue(c.observeTransportOwner(observation(4, ready = true)))
        assertEquals("target-a", c.state.value.targetDeviceId)
    }

    @Test fun replacementInvalidatesOldGenerationEvenOnSameTarget() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true))
        val old = c.state.value.generation
        c.observeTransportOwner(observation(2, binding = "binding-b", ready = true))
        assertEquals(old + 1, c.state.value.generation)
        assertEquals("binding-b", c.state.value.ownerBindingId)
        assertFalse(c.executeGuardedCallback(old) { error("stale callback accepted") })
    }

    @Test fun disconnectClearsIdentityAndObservedGate() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true, armed = true))
        val old = c.state.value.generation
        c.observeTransportOwner(TransportOwnerObservation(2))
        val s = c.state.value
        assertEquals(CentralConnectionState.DISCONNECTED, s.connectionState)
        assertEquals(CentralAuthorizationState.DISARMED, s.authorizationState)
        assertNull(s.ownerBindingId)
        assertNull(s.targetDeviceId)
        assertNull(s.transportType)
        assertEquals(old + 1, s.generation)
    }

    @Test fun observedGateLossRevokesSnapshotWithoutChangingAttachment() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true, armed = true))
        val old = c.state.value
        c.observeTransportOwner(observation(2, ready = true))
        val s = c.state.value
        assertEquals(CentralAuthorizationState.REVOKED, s.authorizationState)
        assertEquals(old.sessionId, s.sessionId)
        assertEquals(CentralConnectionState.CONNECTED, s.connectionState)
        assertEquals(old.generation + 1, s.generation)
    }

    @Test fun readinessLossInvalidatesGeneration() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true))
        val old = c.state.value.generation
        c.observeTransportOwner(observation(2))
        assertEquals(CentralConnectionState.ATTACHING, c.state.value.connectionState)
        assertEquals(old + 1, c.state.value.generation)
    }

    @Test fun delayedCentralEventsDoNotDisarmReplacementGate() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true))
        val old = c.state.value.generation
        WriteGate.arm("replacement")
        c.observeTransportOwner(observation(2, binding = "binding-b", target = "replacement", ready = true, armed = true))
        c.onTransportDisconnected(old)
        c.onPermissionRevoked(old)
        c.disarmAndRevoke("delayed UI callback")
        assertTrue(WriteGate.allowed("replacement", true))
        assertEquals("binding-b", c.state.value.ownerBindingId)
    }

    @Test fun ownerShutdownDoesNotDisarmRecreatedActivityGate() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true))
        WriteGate.arm("new-activity")
        c.shutdown()
        assertTrue(WriteGate.allowed("new-activity", true))
        assertFalse(c.observeTransportOwner(observation(2)))
        assertEquals(CentralConnectionState.DISCONNECTED, c.state.value.connectionState)
    }

    @Test fun replacementCancelsGenerationBoundTask() = owner { c ->
        c.observeTransportOwner(observation(1, ready = true))
        val started = CompletableDeferred<Unit>()
        val task = c.launchSupervised { started.complete(Unit); awaitCancellation() }
        withTimeout(5000) { started.await() }
        c.observeTransportOwner(observation(2, binding = "binding-b"))
        withTimeout(5000) { task.join() }
        assertTrue(task.isCancelled)
    }

    @Test fun activityCollectsOwnerEvidenceWithoutPromotingDescriptors() {
        val activity = source("MainActivity")
        assertTrue(activity.contains("CentralSessionController.forTransportOwner()"))
        assertTrue(activity.contains("coordinator.transportObservation.collect { sessionController.observeTransportOwner(it) }"))
        assertFalse(activity.contains("sessionController.beginSession("))
        assertFalse(activity.contains("sessionController.markConnected("))
        val coordinator = source("StudioBox25Coordinator")
        assertTrue(coordinator.contains("mutableTransportObservation.value = next.copy(revision"))
        assertTrue(coordinator.contains("binding.transport == Transport.USB_SERIAL && capability == Capability.USB_SERIAL_READY"))
        assertTrue(coordinator.contains("binding.transport == Transport.BLE && capability == Capability.BLE_READY"))
        assertTrue(coordinator.contains("publishTransportObservation(Capability.OFFLINE_ONLY, Authorization.LOCKED)"))
    }
}
