package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

class ConfigurationRollbackTest {
    private lateinit var engine: ConfigurationRollbackEngine

    @Before fun setup() { WriteGate.disarm(); engine = ConfigurationRollbackEngine() }
    @After fun teardown() { WriteGate.disarm() }

    private fun record(scope: SnapshotScope = SnapshotScope.DEVICE_CONFIGURATION,
        target: String = "target", entries: Map<String,String> = mapOf("a" to "1")) =
        ConfigurationSnapshotRecord.create("snap",scope,target,"fw","session",1,100,entries)

    private suspend fun capture(id: String, entries: Map<String,String> = mapOf("a" to "1")) =
        engine.captureSnapshot(id,SnapshotScope.DEVICE_CONFIGURATION,"target","fw","session",1,100,entries)

    private suspend fun plan(r: ConfigurationSnapshotRecord, target: String = "target",
        firmware: String = "fw", connected: Boolean = true, reversible: Boolean = true,
        uncertain: Boolean = false) =
        engine.prepareRollbackPlan(r,target,firmware,connected,reversible,uncertain)

    private suspend fun reject(block: suspend () -> Unit) {
        try { block(); fail("Expected IllegalArgumentException") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun scopeTypes() = runBlocking<Unit> {
        assertEquals(setOf("DEVICE_CONFIGURATION","FIRMWARE_METADATA_AND_LAYOUT","PARTITION_TABLE_AND_HEADERS","WORKSPACE_PREFERENCES"), SnapshotScope.values().map { it.name }.toSet())
    }

    @Test fun eligibilityTypes() = runBlocking<Unit> {
        assertEquals(setOf("ELIGIBLE_WITH_CONFIRMATION","BLOCKED_DISARMED","BLOCKED_TARGET_OR_FIRMWARE_MISMATCH","BLOCKED_CHECKSUM_INVALID","BLOCKED_UNCERTAIN_WRITE_PENDING","NON_REVERSIBLE_HARDWARE_STATE"), RollbackEligibility.values().map { it.name }.toSet())
    }

    @Test fun canonicalSortedKeys() = runBlocking<Unit> {
        val a = record(entries = linkedMapOf("b" to "2", "a" to "1"))
        val b = record(entries = linkedMapOf("a" to "1", "b" to "2"))
        assertEquals(a.canonicalSha256, b.canonicalSha256)
        assertTrue(engine.verifySnapshotIntegrity(a))
    }

    @Test fun canonicalLengthPrefixes() = runBlocking<Unit> {
        assertNotEquals(record(entries = mapOf("ab" to "c")).canonicalSha256, record(entries = mapOf("a" to "bc")).canonicalSha256)
    }

    @Test fun canonicalVersionedEncoding() = runBlocking<Unit> {
        val r = record(entries = mapOf("a" to "1"))
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            fun field(s: String) { out.writeInt(s.length); out.writeChars(s) }
            field("StudioBox.ConfigurationSnapshot.v1")
            field("snap"); field("DEVICE_CONFIGURATION"); field("target"); field("fw"); field("session")
            out.writeLong(1); out.writeLong(100)
            out.writeInt(1); field("a"); field("1"); out.writeInt(0)
        }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, r.canonicalSha256)
    }

    @Test fun immutableInputs() = runBlocking<Unit> {
        val entries = mutableMapOf("a" to "1")
        val limits = mutableListOf("original")
        val r = ConfigurationSnapshotRecord.create("snap", SnapshotScope.DEVICE_CONFIGURATION, "target", "fw", "session", 1, 100, entries, limits)
        entries["a"] = "2"; limits.clear()
        assertEquals(mapOf("a" to "1"), r.entries)
        assertEquals(listOf("original"), r.limitations)
        assertTrue(r.verifyChecksum())
    }

    @Test fun tamperedChecksum() = runBlocking<Unit> {
        val r = record()
        val bad = ConfigurationSnapshotRecord(r.snapshotId,r.scope,r.targetIdentity,r.firmwareVersion,r.sessionId,r.generation,r.capturedEpochMs,mapOf("a" to "tampered"),r.canonicalSha256,r.limitations)
        assertFalse(engine.verifySnapshotIntegrity(bad))
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.BLOCKED_CHECKSUM_INVALID, plan(bad).eligibility)
    }

    @Test fun captureBeforeAfter() = runBlocking<Unit> {
        val before = capture("before", mapOf("a" to "1"))
        val after = capture("after", mapOf("a" to "2"))
        assertEquals(listOf(before,after), engine.listSnapshots())
        assertSame(before, engine.getSnapshot("before"))
        assertTrue(after.verifyChecksum())
        assertTrue(before.limitations.any { it.contains("fuse") && it.contains("bootloader") })
    }

    @Test fun defaultRetention() = runBlocking<Unit> {
        repeat(65) { capture("s$it") }
        assertEquals(64, engine.listSnapshots().size)
        assertNull(engine.getSnapshot("s0"))
        assertEquals("s1", engine.listSnapshots().first().snapshotId)
        assertEquals("s64", engine.listSnapshots().last().snapshotId)
    }

    @Test fun customRetention() = runBlocking<Unit> {
        val e = ConfigurationRollbackEngine(2)
        repeat(3) { e.captureSnapshot("s$it", SnapshotScope.DEVICE_CONFIGURATION,"target","fw","session",1,100,emptyMap()) }
        assertEquals(listOf("s1","s2"), e.listSnapshots().map { it.snapshotId })
    }

    @Test fun duplicateCaptureRejected() = runBlocking<Unit> {
        capture("same")
        reject { capture("same") }
        assertEquals(1, engine.listSnapshots().size)
    }

    @Test fun deterministicDiff() = runBlocking<Unit> {
        val a = record(entries = mapOf("z" to "old","gone" to "1","same" to "x"))
        val b = record(entries = mapOf("newB" to "2","z" to "new","same" to "x","newA" to "1"))
        val d = engine.computeSnapshotDiff(a,b)
        assertEquals(listOf("newA","newB"), d.addedKeys.toList())
        assertEquals(setOf("gone"), d.removedKeys)
        assertEquals(setOf("z"), d.changedKeys)
        assertEquals("Added: 2; removed: 1; changed: 1", d.summary)
    }

    @Test fun unchangedDiff() = runBlocking<Unit> {
        val r = record()
        val d = engine.computeSnapshotDiff(r,r)
        assertTrue(d.addedKeys.isEmpty() && d.removedKeys.isEmpty() && d.changedKeys.isEmpty())
    }

    @Test fun crossTargetDiffRejected() = runBlocking<Unit> {
        reject { engine.computeSnapshotDiff(record(), record(target = "other")) }
    }

    @Test fun disarmedBlocked() = runBlocking<Unit> {
        assertEquals(RollbackEligibility.BLOCKED_DISARMED, plan(record()).eligibility)
    }

    @Test fun targetMismatch() = runBlocking<Unit> {
        WriteGate.arm("other")
        assertEquals(RollbackEligibility.BLOCKED_TARGET_OR_FIRMWARE_MISMATCH, plan(record(), target = "other").eligibility)
    }

    @Test fun firmwareMismatch() = runBlocking<Unit> {
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.BLOCKED_TARGET_OR_FIRMWARE_MISMATCH, plan(record(), firmware = "other").eligibility)
    }

    @Test fun firmwareInspectionOnly() = runBlocking<Unit> {
        WriteGate.arm("target")
        val p = plan(record(scope = SnapshotScope.FIRMWARE_METADATA_AND_LAYOUT))
        assertEquals(RollbackEligibility.NON_REVERSIBLE_HARDWARE_STATE,p.eligibility)
        assertEquals(OperationRiskTier.DESTRUCTIVE_RECOVERY,p.riskTier)
    }

    @Test fun partitionInspectionOnly() = runBlocking<Unit> {
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.NON_REVERSIBLE_HARDWARE_STATE,plan(record(scope = SnapshotScope.PARTITION_TABLE_AND_HEADERS)).eligibility)
    }

    @Test fun unverifiedReversibility() = runBlocking<Unit> {
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.NON_REVERSIBLE_HARDWARE_STATE,plan(record(), reversible = false).eligibility)
    }

    @Test fun uncertainLockSurvivesRearm() = runBlocking<Unit> {
        WriteGate.arm("target")
        engine.markUncertainRollbackPending("target")
        assertFalse(WriteGate.allowed("target",true))
        WriteGate.arm("target")
        repeat(3) { assertEquals(RollbackEligibility.BLOCKED_UNCERTAIN_WRITE_PENDING,plan(record()).eligibility) }
        assertTrue(engine.isUncertainRollbackPending("target"))
    }

    @Test fun manualClearRequiresEvidence() = runBlocking<Unit> {
        engine.markUncertainRollbackPending("target")
        assertFalse(engine.clearUncertainRollbackAfterManualVerification("target","readback",false))
        reject { engine.clearUncertainRollbackAfterManualVerification("target","",true) }
        assertTrue(engine.isUncertainRollbackPending("target"))
        WriteGate.arm("target")
        assertTrue(engine.clearUncertainRollbackAfterManualVerification("target","verified readback",true))
        assertFalse(engine.isUncertainRollbackPending("target"))
        assertFalse(WriteGate.allowed("target",true))
        assertEquals(RollbackEligibility.BLOCKED_DISARMED,plan(record()).eligibility)
    }

    @Test fun externalUncertaintyAndDisconnect() = runBlocking<Unit> {
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.BLOCKED_UNCERTAIN_WRITE_PENDING,plan(record(), uncertain = true).eligibility)
        assertFalse(WriteGate.allowed("target",true))
        WriteGate.arm("target")
        assertEquals(RollbackEligibility.BLOCKED_DISARMED,plan(record(), connected = false).eligibility)
        assertFalse(WriteGate.allowed("target",true))
    }

    @Test fun eligibleDeviceConfiguration() = runBlocking<Unit> {
        WriteGate.arm("target")
        val r = capture("before")
        val p = plan(r)
        assertEquals(RollbackEligibility.ELIGIBLE_WITH_CONFIRMATION,p.eligibility)
        assertTrue(p.requiresExplicitConfirmation)
        assertEquals(OperationRiskTier.NON_VOLATILE_WRITE,p.riskTier)
        assertSame(r,p.snapshot)
        assertEquals(listOf(r),engine.listSnapshots())
    }

    @Test fun eligibleWorkspacePreferences() = runBlocking<Unit> {
        WriteGate.arm("target")
        val r = record(scope = SnapshotScope.WORKSPACE_PREFERENCES)
        val p = plan(r)
        assertEquals(RollbackEligibility.ELIGIBLE_WITH_CONFIRMATION,p.eligibility)
        assertTrue(p.requiresExplicitConfirmation)
        assertEquals(OperationRiskTier.NON_VOLATILE_WRITE,p.riskTier)
        reject { RollbackPreflightPlan(r,"target","fw",p.eligibility,requiresExplicitConfirmation = false) }
    }
}
