package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test

class ReleasePackagingCertificationTest {
    private val coordinator = ReleaseSignOffCoordinator()
    private val product = "StudioBox 3.0"
    private val edition = "StudioBox 3.0 — Professional Engineering Edition"
    private fun accountability(ready: Boolean = true): FeatureAccountabilityReport =
        FeatureAccountabilityReport.create(product, listOf(FeatureAuditEntry(
            "fixture", "37", "Fixture", "Owner",
            if (ready) FeatureWiringStatus.WIRED_OPERATIONAL else FeatureWiringStatus.UNWIRED_STUB_FORBIDDEN,
            OperationRiskTier.READ_ONLY, false, false, "Fixture limitation", "Fixture evidence"
        )), 42L)
    private fun security(passed: Boolean = true, identity: String = product): SecurityCertificationReport =
        SecurityCertificationReport(identity, passed, 1, if (passed) 1 else 0,
            if (passed) 0 else 1, listOf(SecurityInvariantResult("fixture",
                SecurityInvariantCategory.SESSION_AND_REVOCATION, "Fixture", passed, "Evidence")), 42L)
    private fun hardening(passed: Boolean = true, identity: String = product): ReleaseHardeningReport =
        ReleaseHardeningEvaluator().evaluate(BuildHardeningEvidence(
            "3.0-dev", identity, 140, 140, 4, 4, 1317, 1317,
            0, 0, passed, "StudioBox-Android-3.0-Dev.apk"))
    private fun evaluate(strings: List<String> = listOf(product, edition),
        a: FeatureAccountabilityReport = accountability(),
        s: SecurityCertificationReport = security(),
        h: ReleaseHardeningReport = hardening()) = coordinator.evaluate(strings, a, s, h)
    private fun blocked(report: FinalReleaseSignOffReport, reason: String) {
        assertFalse(report.isApprovedForRelease)
        assertTrue(report.blockingReasons.contains(reason))
    }
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected invalid report rejection") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun compliantRelease() {
        val report = evaluate()
        assertTrue(report.isApprovedForRelease)
        assertTrue(report.blockingReasons.isEmpty())
        assertEquals(edition, report.productBanner)
        assertEquals(listOf("Branding audit: PASS", "Feature accountability: PASS",
            "Security certification: PASS", "Build hardening: PASS"), report.summaryBullets)
    }
    @Test fun editionCopyAcceptedAndBannerIncludesEdition() {
        assertTrue(evaluate(listOf(product, edition)).isApprovedForRelease)
        assertEquals(edition, evaluate().productBanner)
        blocked(evaluate(listOf(edition)), "Exact StudioBox 3.0 product banner is missing.")
    }
    @Test fun legacyVersionRejected() = blocked(evaluate(listOf(product, "2.6")),
        "Legacy version branding at index 1.")
    @Test fun legacyBrandRejected() {
        val report = evaluate(listOf(product, "StudioBox 2.6"))
        blocked(report, "Legacy version branding at index 1.")
        blocked(report, "Incorrect product branding at index 1.")
    }
    @Test fun missingProductRejected() = blocked(evaluate(listOf("Engineering tools")),
        "Exact StudioBox 3.0 product banner is missing.")
    @Test fun emptyCopyRejected() = blocked(evaluate(emptyList()),
        "Exact StudioBox 3.0 product banner is missing.")
    @Test fun wrongProductRejected() = blocked(evaluate(listOf(product, "StudioBox 2.5")),
        "Incorrect product branding at index 1.")
    @Test fun wrongCaseRejected() = blocked(evaluate(listOf(product, "studiobox 3.0")),
        "Incorrect product branding at index 1.")
    @Test fun todoRejected() {
        for (copy in listOf("TODO", "todo: finish"))
            blocked(evaluate(listOf(product, copy)), "Placeholder release string at index 1.")
    }
    @Test fun comingSoonRejected() {
        for (copy in listOf("coming soon", "Coming Soon", "coming   soon"))
            blocked(evaluate(listOf(product, copy)), "Placeholder release string at index 1.")
    }
    @Test fun literalPlaceholderRejected() {
        for (copy in listOf("placeholder", "PLACEHOLDER", "Placeholder text"))
            blocked(evaluate(listOf(product, copy)), "Placeholder release string at index 1.")
    }
    @Test fun blankCopyRejected() {
        for (copy in listOf("", " ", "\t"))
            blocked(evaluate(listOf(product, copy)), "Blank release string at index 1.")
    }
    @Test fun accountabilityFailureBlocks() {
        val report = evaluate(a = accountability(false))
        blocked(report, "Feature accountability is not release ready.")
        assertEquals(1, report.blockingReasons.size)
    }
    @Test fun securityFailureBlocks() {
        val report = evaluate(s = security(false))
        blocked(report, "Security certification has blocking invariants.")
        assertEquals(1, report.blockingReasons.size)
    }
    @Test fun hardeningFailureBlocks() {
        val report = evaluate(h = hardening(false))
        blocked(report, "Build hardening is not release compliant.")
        assertEquals(1, report.blockingReasons.size)
    }
    @Test fun securityIdentityMismatchBlocks() = blocked(evaluate(s = security(identity = "StudioBox 2.6")),
        "Security certification product identity does not match.")
    @Test fun hardeningIdentityMismatchBlocks() = blocked(evaluate(h = hardening(identity = "StudioBox 2.6")),
        "Build hardening product identity does not match.")
    @Test fun allGatesAggregate() {
        val report = evaluate(listOf(product, "TODO"), accountability(false), security(false), hardening(false))
        assertFalse(report.isApprovedForRelease)
        assertEquals(listOf("Placeholder release string at index 1.",
            "Feature accountability is not release ready.", "Security certification has blocking invariants.",
            "Build hardening is not release compliant."), report.blockingReasons)
        assertTrue(report.summaryBullets.all { it.endsWith("BLOCKED") })
    }
    @Test fun deterministicEvaluation() {
        val first = evaluate(listOf(product, "TODO", "2.6"))
        val second = evaluate(listOf(product, "TODO", "2.6"))
        assertEquals(first.blockingReasons, second.blockingReasons)
        assertEquals(first.summaryBullets, second.summaryBullets)
    }
    @Test fun inconsistentApprovalRejected() {
        rejects { FinalReleaseSignOffReport(true, edition, listOf("Summary"), listOf("Blocked")) }
        rejects { FinalReleaseSignOffReport(false, edition, listOf("Summary"), emptyList()) }
    }
    @Test fun invalidBannerRejected() {
        for (banner in listOf("", "StudioBox 2.6", product))
            rejects { FinalReleaseSignOffReport(true, banner, listOf("Summary"), emptyList()) }
    }
    @Test fun invalidSummaryRejected() {
        rejects { FinalReleaseSignOffReport(true, edition, emptyList(), emptyList()) }
        rejects { FinalReleaseSignOffReport(true, edition, listOf(" "), emptyList()) }
    }
    @Test fun blankReasonRejected() {
        rejects { FinalReleaseSignOffReport(false, edition, listOf("Summary"), listOf(" ")) }
    }
    @Test fun defensiveCopies() {
        val summary = mutableListOf("Summary")
        val reasons = mutableListOf("Blocked")
        val report = FinalReleaseSignOffReport(false, edition, summary, reasons)
        summary.clear(); reasons.clear()
        assertEquals(listOf("Summary"), report.summaryBullets)
        assertEquals(listOf("Blocked"), report.blockingReasons)
    }
    @Test fun unmodifiableCollections() {
        val report = FinalReleaseSignOffReport(false, edition, listOf("Summary"), listOf("Blocked"))
        for (items in listOf(report.summaryBullets, report.blockingReasons)) {
            try { (items as MutableList<String>).clear(); fail("Expected immutable list") }
            catch (_: UnsupportedOperationException) {}
        }
        assertEquals(listOf("Summary"), report.summaryBullets)
        assertEquals(listOf("Blocked"), report.blockingReasons)
    }
}
