package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PersistentLoggingEngineTest {
    @get:Rule val temp = TemporaryFolder()
    private fun logger(device: String = "device-a", session: UUID = UUID.randomUUID()) =
        PersistentLoggingEngine(temp.root, device, session)
    private fun raw(l: PersistentLoggingEngine) = File(l.directory, "Raw_TX_RX.bin")
    private fun log(l: PersistentLoggingEngine) = File(l.directory, "Complete_Session.txt")

    @Test fun persistentReopen() {
        val id = UUID.randomUUID()
        assertTrue(logger(session = id).operation("first"))
        val reopened = logger(session = id)
        assertTrue(reopened.operation("second"))
        assertTrue(log(reopened).readText().contains("first"))
        assertTrue(log(reopened).readText().contains("second"))
    }

    @Test fun exactRawBytes() {
        val l = logger()
        val bytes = byteArrayOf(42, 0, -1, 10, 99)
        assertTrue(l.transfer(PersistentLoggingEngine.Direction.RX, bytes, 3, 1))
        assertArrayEquals(byteArrayOf(0, -1, 10), raw(l).readBytes())
    }

    @Test fun timestampAccuracy() {
        val instant = Instant.parse("2026-12-14T12:00:00Z")
        val l = PersistentLoggingEngine(temp.root, "a", utc = { instant }, monotonic = { 123L })
        assertTrue(l.operation("clock"))
        assertTrue(log(l).readText().contains("$instant mono_ns=123"))
    }

    @Test fun concurrentLogging() {
        val l = logger()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0 until 40).map { i -> pool.submit<Boolean> { l.operation("event-$i") } }
            jobs.forEach { assertTrue(it.get(10, TimeUnit.SECONDS)) }
        } finally { pool.shutdownNow() }
        assertEquals(40, log(l).readLines().size)
    }

    @Test fun deviceSeparation() {
        val id = UUID.randomUUID()
        val a = logger("a", id)
        val b = logger("b", id)
        assertTrue(a.operation("alpha"))
        assertTrue(b.operation("beta"))
        assertNotEquals(a.directory, b.directory)
        assertFalse(log(a).readText().contains("beta"))
    }

    @Test fun appendOnly() {
        val l = logger()
        assertTrue(l.transfer(PersistentLoggingEngine.Direction.TX, byteArrayOf(1,2), 2))
        val prefix = log(l).readText()
        assertTrue(l.transfer(PersistentLoggingEngine.Direction.RX, byteArrayOf(3), 1))
        assertTrue(log(l).readText().startsWith(prefix))
        assertArrayEquals(byteArrayOf(1,2,3), raw(l).readBytes())
    }

    @Test fun storageFailure() {
        val blocked = temp.newFile()
        val l = PersistentLoggingEngine(blocked, "a")
        assertFalse(l.operation("test"))
        assertTrue(l.storageFailure)
    }

    @Test fun sensitiveInfoProtection() {
        val l = logger()
        val token = UUID.randomUUID().toString()
        assertTrue(l.operation("token=$token"))
        val secret = byteArrayOf(1,2,3)
        assertTrue(l.transfer(PersistentLoggingEngine.Direction.TX, secret, secret.size,
            sensitivity = PersistentLoggingEngine.Sensitivity.ADB_AUTH))
        assertFalse(log(l).readText().contains(token))
        assertTrue(log(l).readText().contains("[REDACTED]"))
        assertFalse(raw(l).exists())
    }

    @Test fun authorizationGuardPreservation() {
        val l = logger()
        WriteGate.disarm()
        try {
            assertFalse(WriteGate.allowed("a", true))
            assertTrue(l.operation("denied"))
            assertFalse(WriteGate.allowed("a", true))
            WriteGate.arm("a")
            val token = Confirmation.issue("a", "test")
            assertTrue(l.operation("confirmation issued", PersistentLoggingEngine.Sensitivity.CONFIRMATION))
            assertTrue(Confirmation.consume(token, "a", "test"))
            assertFalse(Confirmation.consume(token, "a", "test"))
            assertFalse(SecurityPolicy.adbAllowed("reboot"))
        } finally { WriteGate.disarm() }
    }
}
