package com.tabletdiag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OperationsSupportTest {
    private val engine = OperationsSupportEngine()
    private val bytes = "abc".toByteArray(Charsets.UTF_8)
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private fun report(topology: String = "USB connected", health: String = "Healthy",
                       incidents: List<String> = listOf("Timeout"), id: String = "private-id") =
        engine.generateSanitizedReport(id, 1234L, topology, health, incidents)
    private suspend fun rejects(block: suspend () -> Unit) {
        try { block(); fail("Expected IllegalArgumentException") }
        catch (_: IllegalArgumentException) {}
    }
    private fun immutable(block: () -> Unit) {
        try { block(); fail("Expected immutable collection") }
        catch (_: UnsupportedOperationException) {}
    }

    @Test fun exactProductIdentity() = runBlocking<Unit> {
        assertEquals("StudioBox 3.0", STUDIOBOX_PRODUCT_NAME)
        assertEquals("Professional Engineering Edition", STUDIOBOX_EDITION_LABEL)
        assertEquals("StudioBox 3.0 — Professional Engineering Edition", engine.getProductIdentityBanner())
        assertEquals("StudioBox 3.0", report().productIdentity)
    }

    @Test fun exactAvailabilityStates() = runBlocking<Unit> {
        assertEquals(setOf("BUILTIN_READY", "AVAILABLE_VERIFIED", "MISSING_OPTIONAL",
            "UNAVAILABLE_PRIVILEGE_REQUIRED", "CHECKSUM_INVALID"),
            DependencyAvailability.values().map { it.name }.toSet())
    }

    @Test fun builtinReady() = runBlocking<Unit> {
        val s = engine.evaluateDependency("usb", "USB", "Android", builtIn = true, builtInReady = true)
        assertEquals(DependencyAvailability.BUILTIN_READY, s.availability)
        assertTrue(s.limitationNote.contains("authorization"))
        assertEquals(s, engine.dependencyStatuses.value.single())
    }

    @Test fun verifiedOptionalBytes() = runBlocking<Unit> {
        val s = engine.evaluateDependency("adb", "ADB", "Android", binaryBytes = bytes,
            expectedSha256 = digest, versionSummary = "1")
        assertEquals(DependencyAvailability.AVAILABLE_VERIFIED, s.availability)
        assertEquals("1", s.versionSummary)
        assertTrue(s.limitationNote.contains("execution not authorized"))
    }

    @Test fun missingOptionalAndUnavailableBuiltin() = runBlocking<Unit> {
        assertEquals(DependencyAvailability.MISSING_OPTIONAL,
            engine.evaluateDependency("adb", "ADB", "Android").availability)
        assertEquals(DependencyAvailability.MISSING_OPTIONAL,
            engine.evaluateDependency("usb", "USB", "Android", builtIn = true).availability)
    }

    @Test fun privilegeGateTakesPrecedence() = runBlocking<Unit> {
        assertEquals(DependencyAvailability.UNAVAILABLE_PRIVILEGE_REQUIRED,
            engine.evaluateDependency("root", "Root", "System", requiresPrivilege = true,
                binaryBytes = bytes, expectedSha256 = digest).availability)
        assertEquals(DependencyAvailability.AVAILABLE_VERIFIED,
            engine.evaluateDependency("root", "Root", "System", requiresPrivilege = true,
                privilegeAvailable = true, binaryBytes = bytes, expectedSha256 = digest).availability)
    }

    @Test fun tamperedBinaryRejected() = runBlocking<Unit> {
        assertEquals(DependencyAvailability.CHECKSUM_INVALID,
            engine.evaluateDependency("adb", "ADB", "Android", binaryBytes = byteArrayOf(0),
                expectedSha256 = digest).availability)
    }

    @Test fun absentOrMalformedChecksumRejected() = runBlocking<Unit> {
        for (checksum in listOf(null, "", "invalid")) {
            assertEquals(DependencyAvailability.CHECKSUM_INVALID,
                engine.evaluateDependency("adb", "ADB", "Android", binaryBytes = bytes,
                    expectedSha256 = checksum).availability)
        }
    }

    @Test fun duplicateIdReplacesStatus() = runBlocking<Unit> {
        engine.evaluateDependency("adb", "ADB", "Android", binaryBytes = bytes, expectedSha256 = digest)
        val replacement = engine.evaluateDependency("adb", "ADB", "Android")
        assertEquals(DependencyAvailability.MISSING_OPTIONAL, replacement.availability)
        assertEquals(listOf(replacement), engine.dependencyStatuses.value)
    }

    @Test fun boundedCapacityAndRemoval() = runBlocking<Unit> {
        val e = OperationsSupportEngine(1)
        e.evaluateDependency("a", "A", "Tools")
        rejects { e.evaluateDependency("b", "B", "Tools") }
        assertEquals("a", e.dependencyStatuses.value.single().toolId)
        e.evaluateDependency("a", "Updated", "Tools")
        assertTrue(e.removeDependency("a"))
        assertFalse(e.removeDependency("a"))
        e.evaluateDependency("b", "B", "Tools")
        assertEquals("b", e.dependencyStatuses.value.single().toolId)
        rejects { OperationsSupportEngine(0) }
        rejects { OperationsSupportEngine(1025) }
    }

    @Test fun dependencySnapshotImmutableAndHistorical() = runBlocking<Unit> {
        engine.evaluateDependency("a", "A", "Tools")
        val old = engine.dependencyStatuses.value
        immutable { (old as MutableList<ToolDependencyStatus>).clear() }
        engine.removeDependency("a")
        assertTrue(engine.dependencyStatuses.value.isEmpty())
        assertEquals("a", old.single().toolId)
    }

    @Test fun allowlistRetainsCanonicalPhrases() = runBlocking<Unit> {
        val r = report(" usb CONNECTED ", "healthy", listOf("timeout", " Permission denied "))
        assertEquals("USB connected", r.topologySummary)
        assertEquals("Healthy", r.healthSummary)
        assertEquals(listOf("Timeout", "Permission denied"), r.incidentSummaries)
        assertTrue(r.redactionApplied)
    }

    @Test fun freeFormAndPartialMatchesRedacted() = runBlocking<Unit> {
        val r = report("USB connected extra", "Healthy\nextra", listOf("", "unknown detail"))
        assertEquals("[REDACTED]", r.topologySummary)
        assertEquals("[REDACTED]", r.healthSummary)
        assertEquals(List(2) { "[REDACTED]" }, r.incidentSummaries)
    }

    @Test fun credentialsAndNoncesRedacted() = runBlocking<Unit> {
        val secrets = listOf("sessionId=abc", "sessionToken=xyz", "authorization nonce=123",
            "Authorization: Bearer secret", "api_key=secret", "unlabeled-secret")
        val r = report(secrets[0], secrets[1], secrets)
        assertEquals("[REDACTED]", r.topologySummary)
        assertEquals("[REDACTED]", r.healthSummary)
        assertEquals(List(secrets.size) { "[REDACTED]" }, r.incidentSummaries)
    }

    @Test fun serialMacAndHexPayloadsRedacted() = runBlocking<Unit> {
        val payloads = listOf("serial=ABC123", "AA:BB:CC:DD:EE:FF", "DE AD BE EF",
            "deadbeef", "TX: 01 02\nRX: 03 04")
        assertEquals(List(payloads.size) { "[REDACTED]" }, report(incidents = payloads).incidentSummaries)
    }

    @Test fun rawReportIdExcluded() = runBlocking<Unit> {
        val a = report(id = "session-secret")
        val b = report(id = "another-secret")
        assertEquals("report-1234", a.reportId)
        assertEquals(a.reportId, b.reportId)
        assertEquals(a.canonicalSha256, b.canonicalSha256)
    }

    @Test fun mandatoryRedactionFlag() = runBlocking<Unit> {
        val r = report()
        assertTrue(r.redactionApplied)
        rejects { SanitizedDiagnosticReport(r.reportId, r.productIdentity, r.generatedEpochMs,
            r.topologySummary, r.healthSummary, r.incidentSummaries, false, r.canonicalSha256) }
    }

    @Test fun deterministicCanonicalChecksum() = runBlocking<Unit> {
        val a = report()
        val b = report()
        assertEquals(a.canonicalSha256, b.canonicalSha256)
        assertTrue(a.canonicalSha256.matches(Regex("[0-9a-f]{64}")))
        assertEquals(a.canonicalSha256, a.computeCanonicalSha256())
        assertTrue(a.verifyChecksum())
    }

    @Test fun checksumTamperDetection() = runBlocking<Unit> {
        val r = report()
        val changed = SanitizedDiagnosticReport(r.reportId, r.productIdentity, r.generatedEpochMs,
            r.topologySummary, "Degraded", r.incidentSummaries, true, r.canonicalSha256)
        assertFalse(changed.verifyChecksum())
        assertNotEquals(r.canonicalSha256, changed.computeCanonicalSha256())
    }

    @Test fun reportBoundsAndDefensiveCopy() = runBlocking<Unit> {
        val input = mutableListOf("Timeout")
        val r = report(incidents = input)
        input.clear()
        assertEquals(listOf("Timeout"), r.incidentSummaries)
        immutable { (r.incidentSummaries as MutableList<String>).clear() }
        assertTrue(r.verifyChecksum())
        rejects { report(incidents = List(257) { "Timeout" }) }
        rejects { report(id = "") }
        rejects { engine.generateSanitizedReport("id", -1L, "Unknown", "Unknown", emptyList()) }
    }

    @Test fun allFiveHelpTopicsAndUsbSafety() = runBlocking<Unit> {
        val topics = engine.searchHelpTopics("")
        assertEquals(setOf("usb-otg", "cp210x", "ble", "adb-fastboot", "recovery"),
            topics.map { it.topicId }.toSet())
        assertEquals(5, topics.size)
        assertTrue(topics.all { it.steps.isNotEmpty() && it.safetyWarning.isNotBlank() })
        val usb = topics.single { it.topicId == "usb-otg" }
        assertTrue(usb.title.contains("OTG"))
        assertTrue(usb.safetyWarning.contains("write authorization"))
    }

    @Test fun bridgeIsNotDownstreamVerification() = runBlocking<Unit> {
        val t = engine.searchHelpTopics("10c4:ea60").single()
        assertEquals("cp210x", t.topicId)
        assertTrue(t.summary.contains("not the downstream target"))
        assertTrue(t.steps.any { it.contains("115200 8N1") && it.contains("candidate only") })
        assertTrue(t.steps.any { it.contains("independently verified downstream response") })
    }

    @Test fun bleAndAdbFastbootSafety() = runBlocking<Unit> {
        val ble = engine.searchHelpTopics("BLE permissions").single()
        assertEquals("ble", ble.topicId)
        assertTrue(ble.safetyWarning.contains("does not authorize writes"))
        val adb = engine.searchHelpTopics("ADB and Fastboot modes").single()
        assertEquals("adb-fastboot", adb.topicId)
        assertTrue(adb.safetyWarning.contains("explicit authorization"))
    }

    @Test fun recoveryNonRetryRules() = runBlocking<Unit> {
        val t = engine.searchHelpTopics("non-retry").single()
        assertEquals("recovery", t.topicId)
        assertTrue(t.steps.contains("Never automatically retry an uncertain write."))
        assertTrue(t.safetyWarning.contains("Never automatically rearm WriteGate"))
        assertTrue(t.steps.any { it.contains("Verify target health") })
    }

    @Test fun helpSearchFilteringAndImmutability() = runBlocking<Unit> {
        val a = engine.searchHelpTopics("  CP210X ")
        assertEquals(listOf("cp210x"), a.map { it.topicId })
        assertTrue(engine.searchHelpTopics("no-such-topic").isEmpty())
        assertEquals(5, engine.searchHelpTopics("   ").size)
        immutable { (a as MutableList<OfflineHelpTopic>).clear() }
        immutable { (a.single().steps as MutableList<String>).clear() }
        assertEquals(1, engine.searchHelpTopics("cp210x").size)
    }
}
