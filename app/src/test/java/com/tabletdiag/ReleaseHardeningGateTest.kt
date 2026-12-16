package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test

class ReleaseHardeningGateTest {
    private val evaluator = ReleaseHardeningEvaluator()
    private val baseline = BuildHardeningEvidence(
        branchName = "3.0-dev", productIdentity = "StudioBox 3.0",
        protectedOverlayCount = 138, expectedOverlayCount = 138,
        verifiedSecurityChecksumCount = 4, expectedSecurityChecksumCount = 4,
        passedTestCount = 1292, expectedTestCount = 1292,
        failedOrSkippedTestCount = 0, lintErrorCount = 0,
        apkSignatureV2Verified = true,
        artifactFileName = "StudioBox-Android-3.0-Dev.apk"
    )

    private fun blocked(evidence: BuildHardeningEvidence, finding: String) {
        val report = evaluator.evaluate(evidence)
        assertFalse(report.isReleaseCompliant)
        assertEquals(listOf(finding), report.blockingFindings)
        assertEquals(evidence, report.evidence)
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected invalid report rejection") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun compliantRelease() {
        val report = evaluator.evaluate(baseline)
        assertTrue(report.isReleaseCompliant)
        assertTrue(report.blockingFindings.isEmpty())
        assertEquals(baseline, report.evidence)
    }

    @Test fun mainRejected() = blocked(baseline.copy(branchName = "main"),
        "Release branch must be 3.0-dev.")
    @Test fun recoveryRejected() = blocked(baseline.copy(branchName = "recovery-2.0"),
        "Release branch must be 3.0-dev.")
    @Test fun beta25Rejected() = blocked(baseline.copy(branchName = "2.5-beta"),
        "Release branch must be 3.0-dev.")
    @Test fun beta26Rejected() = blocked(baseline.copy(branchName = "2.6-beta"),
        "Release branch must be 3.0-dev.")
    @Test fun blankBranchRejected() {
        for (branch in listOf("", " ", "3.0-dev ", "3.0-DEV"))
            blocked(baseline.copy(branchName = branch), "Release branch must be 3.0-dev.")
    }

    @Test fun legacyProductRejected() {
        for (product in listOf("2.6", "StudioBox 2.6"))
            blocked(baseline.copy(productIdentity = product), "Product identity must be StudioBox 3.0.")
    }
    @Test fun placeholderProductRejected() {
        for (product in listOf("TODO", "", " ", "StudioBox 3.0 "))
            blocked(baseline.copy(productIdentity = product), "Product identity must be StudioBox 3.0.")
    }
    @Test fun wrongArtifactRejected() {
        for (name in listOf("app-debug.apk", "StudioBox-Android-2.6-Beta.apk", "StudioBox-Android-3.0-Dev.zip", "", "StudioBox-Android-3.0-Dev.apk "))
            blocked(baseline.copy(artifactFileName = name), "Release artifact filename does not match the required name.")
    }
    @Test fun missingOverlayRejected() = blocked(baseline.copy(protectedOverlayCount = 137),
        "Protected overlay requirement not satisfied.")
    @Test fun extraOverlaysAccepted() {
        assertTrue(evaluator.evaluate(baseline.copy(protectedOverlayCount = 139)).isReleaseCompliant)
    }
    @Test fun loweredOverlayBaselineRejected() = blocked(
        baseline.copy(protectedOverlayCount = 135, expectedOverlayCount = 135),
        "Protected overlay requirement not satisfied.")
    @Test fun missingChecksumRejected() {
        for (count in 0..3)
            blocked(baseline.copy(verifiedSecurityChecksumCount = count), "All four locked security checksums must verify.")
    }
    @Test fun excessOrNegativeChecksumRejected() {
        for (count in listOf(-1, 5))
            blocked(baseline.copy(verifiedSecurityChecksumCount = count), "All four locked security checksums must verify.")
    }
    @Test fun changedExpectedChecksumRejected() {
        for (count in listOf(0, 3, 5))
            blocked(baseline.copy(expectedSecurityChecksumCount = count), "All four locked security checksums must verify.")
    }
    @Test fun missingRegressionRejected() = blocked(baseline.copy(passedTestCount = 1291),
        "Mandatory regression test count not satisfied.")
    @Test fun extraRegressionAccepted() {
        assertTrue(evaluator.evaluate(baseline.copy(passedTestCount = 1293)).isReleaseCompliant)
    }
    @Test fun loweredRegressionBaselineRejected() = blocked(
        baseline.copy(passedTestCount = 1266, expectedTestCount = 1266),
        "Mandatory regression test count not satisfied.")
    @Test fun failedOrSkippedRejected() {
        for (count in listOf(-1, 1, 2))
            blocked(baseline.copy(failedOrSkippedTestCount = count), "Regression failures, errors or skipped tests are forbidden.")
    }
    @Test fun lintErrorsRejected() {
        for (count in listOf(-1, 1, 2))
            blocked(baseline.copy(lintErrorCount = count), "Android lint must report zero errors.")
    }
    @Test fun missingV2SignatureRejected() = blocked(baseline.copy(apkSignatureV2Verified = false),
        "APK Signature Scheme v2 must verify.")
    @Test fun allBlockingFindingsCollected() {
        val evidence = baseline.copy(branchName = "main", productIdentity = "TODO",
            protectedOverlayCount = 0, verifiedSecurityChecksumCount = 0,
            passedTestCount = 0, failedOrSkippedTestCount = 1, lintErrorCount = 1,
            apkSignatureV2Verified = false, artifactFileName = "wrong.apk")
        val report = evaluator.evaluate(evidence)
        assertFalse(report.isReleaseCompliant)
        assertEquals(listOf(
            "Release branch must be 3.0-dev.",
            "Product identity must be StudioBox 3.0.",
            "Protected overlay requirement not satisfied.",
            "All four locked security checksums must verify.",
            "Mandatory regression test count not satisfied.",
            "Regression failures, errors or skipped tests are forbidden.",
            "Android lint must report zero errors.",
            "APK Signature Scheme v2 must verify.",
            "Release artifact filename does not match the required name."
        ), report.blockingFindings)
        assertEquals(report.blockingFindings, evaluator.evaluate(evidence).blockingFindings)
    }
    @Test fun inconsistentReportRejected() {
        rejects { ReleaseHardeningReport(true, listOf("Blocked"), baseline) }
        rejects { ReleaseHardeningReport(false, emptyList(), baseline) }
    }
    @Test fun blankFindingRejected() {
        for (finding in listOf("", " ", "\t"))
            rejects { ReleaseHardeningReport(false, listOf(finding), baseline) }
    }
    @Test fun findingsDefensivelyCopiedAndUnmodifiable() {
        val source = mutableListOf("Blocked")
        val report = ReleaseHardeningReport(false, source, baseline)
        source.clear()
        assertEquals(listOf("Blocked"), report.blockingFindings)
        try {
            (report.blockingFindings as MutableList<String>).clear()
            fail("Expected immutable findings")
        } catch (_: UnsupportedOperationException) {}
        assertEquals(listOf("Blocked"), report.blockingFindings)
        assertFalse(report.isReleaseCompliant)
        assertEquals(baseline, report.evidence)
    }
}
