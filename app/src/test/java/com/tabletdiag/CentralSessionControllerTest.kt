package com.tabletdiag

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.After

class CentralSessionControllerTest {
    @After fun clearGate() { WriteGate.disarm() }

    private suspend fun connected(c: CentralSessionController): Long {
        val g = c.beginSession("USB_SERIAL", "test-target")
        assertTrue(c.markConnected(g))
        WriteGate.arm("test-target")
        assertTrue(c.armSession(g, "test-target"))
        return g
    }

    @Test fun disarmThenNavigation() = runBlocking {
        val c = CentralSessionController()
        val g = connected(c)
        val id = c.state.value.sessionId
        c.disarmAndRevoke("User")
        val pages = mutableListOf("Intelligence")
        pages.add("USB")
        assertEquals("USB", pages.last())
        assertEquals(id, c.state.value.sessionId)
        assertEquals(CentralConnectionState.CONNECTED, c.state.value.connectionState)
        assertEquals(CentralAuthorizationState.REVOKED, c.state.value.authorizationState)
        assertEquals(g + 1, c.state.value.generation)
        assertFalse(WriteGate.allowed("test-target", true))
        c.shutdown()
    }

    @Test fun uncertainOperationNotRetried() = runBlocking {
        val c = CentralSessionController()
        val g = connected(c)
        assertTrue(c.beginOperation(g, "op"))
        c.disarmAndRevoke("User")
        assertEquals("op", c.state.value.uncertainInFlightOperationId)
        assertFalse(c.state.value.isOperationInFlight)
        assertFalse(c.finishOperation(g, "op", true))
        val next = c.state.value.generation
        WriteGate.arm("test-target")
        assertTrue(c.armSession(next, "test-target"))
        assertFalse(c.beginOperation(next, "retry"))
        c.shutdown()
    }

    @Test fun concurrentTerminalTransitions() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val c = CentralSessionController(revokeHook = {
            entered.countDown()
            check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
        })
        val g = connected(c)
        val disarm = launch(Dispatchers.Default) { c.disarmAndRevoke("User") }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, java.util.concurrent.TimeUnit.SECONDS) })
            val disconnect = launch(start = CoroutineStart.UNDISPATCHED) { c.onTransportDisconnected(g) }
            val shutdown = launch(start = CoroutineStart.UNDISPATCHED) { c.shutdown() }
            release.countDown()
            withTimeout(5000) { joinAll(disarm, disconnect, shutdown) }
            assertEquals(CentralConnectionState.DISCONNECTED, c.state.value.connectionState)
            assertNull(c.state.value.targetDeviceId)
            c.shutdown()
            assertTrue(runCatching { c.beginSession("USB", "new") }.isFailure)
        } finally { release.countDown() }
    }

    @Test fun staleCallbacksRejected() = runBlocking {
        val c = CentralSessionController()
        val g = connected(c)
        c.disarmAndRevoke("User")
        assertFalse(c.executeGuardedCallback(g) { error("stale") })
        c.onTransportDisconnected(c.state.value.generation)
        val next = connected(c)
        assertFalse(c.executeGuardedCallback(g) { error("stale") })
        assertTrue(c.executeGuardedCallback(next) {})
        c.shutdown()
    }

    @Test fun repeatedCyclesAndPersistentListener() = runBlocking {
        val c = CentralSessionController()
        var calls = 0
        c.addRevocationListener { calls++ }
        repeat(5) {
            val g = connected(c)
            c.disarmAndRevoke("User")
            assertEquals(g + 1, c.state.value.generation)
            c.onTransportDisconnected(c.state.value.generation)
        }
        assertEquals(10, calls)
        c.shutdown()
        assertEquals(11, calls)
    }

    @Test fun supervisedTaskCancelledOnDisarm() = runBlocking {
        val c = CentralSessionController()
        connected(c)
        val started = CompletableDeferred<Unit>()
        val job = c.launchSupervised { started.complete(Unit); awaitCancellation() }
        withTimeout(5000) { started.await() }
        c.disarmAndRevoke("User")
        withTimeout(5000) { job.join() }
        assertTrue(job.isCancelled)
        c.shutdown()
    }
}
