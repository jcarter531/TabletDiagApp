package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.After

class HardwareCompatibilityExtensionTest {
    @Before fun resetGate() { WriteGate.disarm() }
    @After fun clearGate() { WriteGate.disarm() }

    private fun profile(id: String = "bridge", vids: Set<String> = setOf("10C4:EA60")) =
        DeclarativeDeviceProfile(id, "USB serial bridge", vids, listOf(115200), "8N1",
            setOf("serial"), listOf("Candidate only; downstream identity unverified"))
    private fun rule() = DeclarativeProtocolRule("rule", "candidate protocol",
        FrameEncodingFormat.values().first(), "\n", setOf("ERROR"))
    private fun control() = DeclarativeControlBlueprint("control", "Read", "INFO",
        OperationRiskTier.READ_ONLY, false)
    private fun pack(id: String = "pack", schema: Int = EXTENSION_PACK_SCHEMA_VERSION,
                     profiles: List<DeclarativeDeviceProfile> = listOf(profile()),
                     rules: List<DeclarativeProtocolRule> = listOf(rule()),
                     controls: List<DeclarativeControlBlueprint> = listOf(control())) =
        ExtensionPackManifest.create(id, "Example", "1", schema, profiles, rules, controls)
    private fun tampered(m: ExtensionPackManifest) = ExtensionPackManifest(
        m.packId, m.displayName + " changed", m.version, m.schemaVersion,
        m.deviceProfiles, m.protocolRules, m.controlBlueprints, m.canonicalSha256)
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected structural rejection") } catch (_: IllegalArgumentException) {}
    }
    private fun immutable(block: () -> Unit) {
        try { block(); fail("Expected immutable collection") } catch (_: UnsupportedOperationException) {}
    }
    private fun emptyActive(s: ExtensionFrameworkSnapshot) {
        assertTrue(s.enabledPacks.isEmpty())
        assertTrue(s.candidateProfiles.isEmpty())
        assertTrue(s.protocolRules.isEmpty())
        assertTrue(s.controlBlueprints.isEmpty())
    }

    @Test fun statusClassifications() = runBlocking<Unit> {
        assertEquals(setOf("ENABLED_VERIFIED", "DISABLED_BY_USER", "REJECTED_CHECKSUM_INVALID",
            "REJECTED_SCHEMA_UNSUPPORTED", "REJECTED_UNSAFE_CAPABILITY"),
            ExtensionPackStatus.values().map { it.name }.toSet())
        assertEquals(1, EXTENSION_PACK_SCHEMA_VERSION)
    }
    @Test fun validAdmission() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        val m = pack()
        assertTrue(m.verifyChecksum())
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.registerExtensionPack(m))
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.snapshot.value.packStatuses[m.packId])
        assertEquals(1, e.snapshot.value.candidateProfiles.size)
        assertEquals(1, e.snapshot.value.protocolRules.size)
        assertEquals(1, e.snapshot.value.controlBlueprints.size)
    }
    @Test fun unsupportedSchema() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        assertEquals(ExtensionPackStatus.REJECTED_SCHEMA_UNSUPPORTED, e.registerExtensionPack(pack(schema = 2)))
        emptyActive(e.snapshot.value)
    }
    @Test fun checksumTampering() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        val m = tampered(pack())
        assertFalse(m.verifyChecksum())
        assertEquals(ExtensionPackStatus.REJECTED_CHECKSUM_INVALID, e.registerExtensionPack(m))
        emptyActive(e.snapshot.value)
    }
    @Test fun bypassRejectedAtConstruction() = runBlocking<Unit> {
        val m = pack()
        rejects { ExtensionPackManifest(m.packId, m.displayName, m.version, m.schemaVersion,
            m.deviceProfiles, m.protocolRules, m.controlBlueprints, m.canonicalSha256, true) }
    }
    @Test fun unconfirmedMutationRejectedAtConstruction() = runBlocking<Unit> {
        OperationRiskTier.values().filter { it != OperationRiskTier.READ_ONLY }.forEach {
            rejects { DeclarativeControlBlueprint("x", "Change", "TOKEN", it, false) }
        }
    }
    @Test fun confirmedMutationIsInert() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        val c = DeclarativeControlBlueprint("x", "Change", "TOKEN", OperationRiskTier.NON_VOLATILE_WRITE, true)
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.registerExtensionPack(pack(controls = listOf(c))))
        assertTrue(e.snapshot.value.controlBlueprints.single().requiresExplicitConfirmation)
        assertFalse(WriteGate.allowed("target", true))
    }
    @Test fun rejectedReplacementDeactivates() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        val m = pack()
        e.registerExtensionPack(m)
        assertEquals(ExtensionPackStatus.REJECTED_CHECKSUM_INVALID, e.registerExtensionPack(tampered(m)))
        emptyActive(e.snapshot.value)
        assertEquals(ExtensionPackStatus.REJECTED_CHECKSUM_INVALID, e.enablePack(m.packId))
        emptyActive(e.snapshot.value)
    }
    @Test fun disableRemovesAllActiveContent() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        assertEquals(ExtensionPackStatus.DISABLED_BY_USER, e.disablePack("pack"))
        assertEquals(ExtensionPackStatus.DISABLED_BY_USER, e.snapshot.value.packStatuses["pack"])
        emptyActive(e.snapshot.value)
    }
    @Test fun enableRestoresAllContent() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack()); e.disablePack("pack")
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.enablePack("pack"))
        assertEquals(1, e.snapshot.value.candidateProfiles.size)
        assertEquals(1, e.snapshot.value.protocolRules.size)
        assertEquals(1, e.snapshot.value.controlBlueprints.size)
    }
    @Test fun removeClearsStatusAndContent() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        assertTrue(e.removePack("pack"))
        assertTrue(e.snapshot.value.packStatuses.isEmpty())
        emptyActive(e.snapshot.value)
        assertNull(e.enablePack("pack"))
    }
    @Test fun disabledReplacementStaysDisabled() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack()); e.disablePack("pack")
        assertEquals(ExtensionPackStatus.DISABLED_BY_USER, e.registerExtensionPack(pack()))
        emptyActive(e.snapshot.value)
    }
    @Test fun unknownLifecycleIsNoOp() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        assertNull(e.enablePack("missing")); assertNull(e.disablePack("missing"))
        assertFalse(e.removePack("missing"))
        assertTrue(e.snapshot.value.packStatuses.isEmpty())
    }
    @Test fun matchingIsCaseInsensitive() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        val p = e.findCandidateProfilesForVidPid("10c4:ea60").single()
        assertEquals("bridge", p.profileId)
        assertEquals(listOf(115200), p.candidateBaudRates)
        assertTrue(p.limitations.single().contains("unverified"))
        assertFalse(WriteGate.allowed("target", true))
    }
    @Test fun unmatchedAndMalformedVidPid() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        assertTrue(e.findCandidateProfilesForVidPid("FFFF:FFFF").isEmpty())
        assertTrue(e.findCandidateProfilesForVidPid("invalid").isEmpty())
    }
    @Test fun disabledAndRemovedCandidatesExcluded() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        e.disablePack("pack")
        assertTrue(e.findCandidateProfilesForVidPid("10C4:EA60").isEmpty())
        e.enablePack("pack"); e.removePack("pack")
        assertTrue(e.findCandidateProfilesForVidPid("10C4:EA60").isEmpty())
    }
    @Test fun multipleEnabledPacksAndIsolation() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack("a")); e.registerExtensionPack(pack("b"))
        assertEquals(2, e.findCandidateProfilesForVidPid("10C4:EA60").size)
        e.disablePack("a")
        assertEquals(1, e.findCandidateProfilesForVidPid("10C4:EA60").size)
        assertEquals("b", e.snapshot.value.enabledPacks.single().packId)
    }
    @Test fun packCapacityRejectsWithoutEviction() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine(maxPacks = 1)
        e.registerExtensionPack(pack("a"))
        assertEquals(ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY, e.registerExtensionPack(pack("b")))
        assertEquals(setOf("a"), e.snapshot.value.packStatuses.keys)
        assertEquals("a", e.snapshot.value.enabledPacks.single().packId)
    }
    @Test fun removalFreesCapacity() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine(maxPacks = 1)
        e.registerExtensionPack(pack("a")); e.removePack("a")
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.registerExtensionPack(pack("b")))
    }
    @Test fun itemCapacityEnforced() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine(maxItemsPerPack = 2)
        assertEquals(ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY, e.registerExtensionPack(pack()))
        emptyActive(e.snapshot.value)
        assertEquals(ExtensionPackStatus.ENABLED_VERIFIED, e.registerExtensionPack(pack(rules = emptyList())))
    }
    @Test fun nestedCapacityEnforced() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine(maxItemsPerPack = 3)
        val p = profile(vids = setOf("0001:0001", "0002:0002", "0003:0003", "0004:0004"))
        assertEquals(ExtensionPackStatus.REJECTED_UNSAFE_CAPABILITY, e.registerExtensionPack(pack(profiles = listOf(p))))
        emptyActive(e.snapshot.value)
    }
    @Test fun invalidCapacityRejected() = runBlocking<Unit> {
        rejects { HardwareCompatibilityExtensionEngine(maxPacks = 0) }
        rejects { HardwareCompatibilityExtensionEngine(maxPacks = 129) }
        rejects { HardwareCompatibilityExtensionEngine(maxItemsPerPack = 0) }
        rejects { HardwareCompatibilityExtensionEngine(maxItemsPerPack = 1025) }
    }
    @Test fun snapshotCollectionsImmutable() = runBlocking<Unit> {
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(pack())
        val s = e.snapshot.value
        immutable { (s.packStatuses as MutableMap<String, ExtensionPackStatus>).clear() }
        immutable { (s.enabledPacks as MutableList<ExtensionPackManifest>).clear() }
        immutable { (s.candidateProfiles as MutableList<DeclarativeDeviceProfile>).clear() }
        immutable { (s.protocolRules as MutableList<DeclarativeProtocolRule>).clear() }
        immutable { (s.controlBlueprints as MutableList<DeclarativeControlBlueprint>).clear() }
        assertEquals(1, e.snapshot.value.candidateProfiles.size)
    }
    @Test fun defensiveCopiesAndHistoricalSnapshot() = runBlocking<Unit> {
        val vids = mutableSetOf("10C4:EA60")
        val profiles = mutableListOf(profile(vids = vids))
        val m = pack(profiles = profiles)
        vids.clear(); profiles.clear()
        assertTrue(m.verifyChecksum())
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(m)
        val old = e.snapshot.value
        e.disablePack("pack")
        assertEquals(1, old.candidateProfiles.size)
        assertEquals(setOf("10C4:EA60"), old.candidateProfiles.single().matchingVidPids)
        emptyActive(e.snapshot.value)
    }
    @Test fun canonicalSetOrderAndCandidateResultImmutability() = runBlocking<Unit> {
        val a = pack(profiles = listOf(profile(vids = linkedSetOf("10C4:EA60", "1234:5678"))))
        val b = pack(profiles = listOf(profile(vids = linkedSetOf("1234:5678", "10C4:EA60"))))
        assertEquals(a.canonicalSha256, b.canonicalSha256)
        val e = HardwareCompatibilityExtensionEngine()
        e.registerExtensionPack(a)
        val matches = e.findCandidateProfilesForVidPid("10C4:EA60")
        immutable { (matches as MutableList<DeclarativeDeviceProfile>).clear() }
        assertEquals(1, e.findCandidateProfilesForVidPid("10C4:EA60").size)
    }
}
