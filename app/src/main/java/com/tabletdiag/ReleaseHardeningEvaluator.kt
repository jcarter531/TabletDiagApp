package com.tabletdiag

import java.util.Collections

/** Recorded CI evidence, not an independent attestation or hardware authorization. */
data class BuildHardeningEvidence(
    val branchName: String,
    val productIdentity: String,
    val protectedOverlayCount: Int,
    val expectedOverlayCount: Int,
    val verifiedSecurityChecksumCount: Int,
    val expectedSecurityChecksumCount: Int,
    val passedTestCount: Int,
    val expectedTestCount: Int,
    val failedOrSkippedTestCount: Int,
    val lintErrorCount: Int,
    val apkSignatureV2Verified: Boolean,
    val artifactFileName: String
)

class ReleaseHardeningReport(
    val isReleaseCompliant: Boolean,
    blockingFindings: List<String>,
    val evidence: BuildHardeningEvidence
) {
    val blockingFindings: List<String> =
        Collections.unmodifiableList(ArrayList(blockingFindings))

    init {
        require(this.blockingFindings.all { it.isNotBlank() })
        require(isReleaseCompliant == this.blockingFindings.isEmpty())
    }
}

/** Pure fail-closed assessment of supplied build evidence; does not execute CI. */
class ReleaseHardeningEvaluator {
    fun evaluate(evidence: BuildHardeningEvidence): ReleaseHardeningReport {
        val findings = mutableListOf<String>()
        if (evidence.branchName != "3.0-dev")
            findings.add("Release branch must be 3.0-dev.")
        if (evidence.productIdentity != "StudioBox 3.0")
            findings.add("Product identity must be StudioBox 3.0.")
        if (evidence.expectedOverlayCount < 136 ||
            evidence.protectedOverlayCount < evidence.expectedOverlayCount)
            findings.add("Protected overlay requirement not satisfied.")
        if (evidence.expectedSecurityChecksumCount != 4 ||
            evidence.verifiedSecurityChecksumCount != 4)
            findings.add("All four locked security checksums must verify.")
        if (evidence.expectedTestCount < 1267 ||
            evidence.passedTestCount < evidence.expectedTestCount)
            findings.add("Mandatory regression test count not satisfied.")
        if (evidence.failedOrSkippedTestCount != 0)
            findings.add("Regression failures, errors or skipped tests are forbidden.")
        if (evidence.lintErrorCount != 0)
            findings.add("Android lint must report zero errors.")
        if (!evidence.apkSignatureV2Verified)
            findings.add("APK Signature Scheme v2 must verify.")
        if (evidence.artifactFileName != "StudioBox-Android-3.0-Dev.apk")
            findings.add("Release artifact filename does not match the required name.")
        return ReleaseHardeningReport(findings.isEmpty(), findings, evidence)
    }
}
