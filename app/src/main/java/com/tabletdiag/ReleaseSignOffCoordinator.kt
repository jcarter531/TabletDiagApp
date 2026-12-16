package com.tabletdiag

import java.util.Collections

class FinalReleaseSignOffReport(
    val isApprovedForRelease: Boolean,
    val productBanner: String,
    summaryBullets: List<String>,
    blockingReasons: List<String>
) {
    val summaryBullets: List<String> = Collections.unmodifiableList(ArrayList(summaryBullets))
    val blockingReasons: List<String> = Collections.unmodifiableList(ArrayList(blockingReasons))

    init {
        require(productBanner == "$STUDIOBOX_PRODUCT_NAME — $STUDIOBOX_EDITION_LABEL")
        require(this.summaryBullets.isNotEmpty() && this.summaryBullets.all { it.isNotBlank() })
        require(this.blockingReasons.all { it.isNotBlank() })
        require(isApprovedForRelease == this.blockingReasons.isEmpty())
    }
}

/** Combines supplied release evidence; does not independently certify hardware or scan UI resources. */
class ReleaseSignOffCoordinator {
    private val product = STUDIOBOX_PRODUCT_NAME
    private val banner = "$STUDIOBOX_PRODUCT_NAME — $STUDIOBOX_EDITION_LABEL"
    private val legacy = Regex("""(?<!\d)2\.6(?!\d)""")
    private val placeholder = Regex("""\bTODO\b|\bcoming\s+soon\b|\bplaceholder\b""", RegexOption.IGNORE_CASE)
    private val brand = Regex("""\bStudioBox\s+\d+(?:\.\d+)*\b""", RegexOption.IGNORE_CASE)

    fun evaluate(
        userFacingStrings: List<String>,
        accountabilityReport: FeatureAccountabilityReport,
        securityReport: SecurityCertificationReport,
        hardeningReport: ReleaseHardeningReport
    ): FinalReleaseSignOffReport {
        val strings = userFacingStrings.toList()
        val reasons = mutableListOf<String>()
        if (strings.none { it == product })
            reasons.add("Exact StudioBox 3.0 product banner is missing.")
        strings.forEachIndexed { index, value ->
            if (value.isBlank()) reasons.add("Blank release string at index $index.")
            if (legacy.containsMatchIn(value))
                reasons.add("Legacy version branding at index $index.")
            if (placeholder.containsMatchIn(value))
                reasons.add("Placeholder release string at index $index.")
            if (brand.findAll(value).any { it.value != product })
                reasons.add("Incorrect product branding at index $index.")
        }
        val brandingPassed = reasons.isEmpty()
        if (!accountabilityReport.isReleaseReady)
            reasons.add("Feature accountability is not release ready.")
        if (!securityReport.allInvariantsPassed)
            reasons.add("Security certification has blocking invariants.")
        if (securityReport.productIdentity != product)
            reasons.add("Security certification product identity does not match.")
        if (!hardeningReport.isReleaseCompliant)
            reasons.add("Build hardening is not release compliant.")
        if (hardeningReport.evidence.productIdentity != product)
            reasons.add("Build hardening product identity does not match.")
        val summary = listOf(
            "Branding audit: " + if (brandingPassed) "PASS" else "BLOCKED",
            "Feature accountability: " + if (accountabilityReport.isReleaseReady) "PASS" else "BLOCKED",
            "Security certification: " + if (securityReport.allInvariantsPassed && securityReport.productIdentity == product) "PASS" else "BLOCKED",
            "Build hardening: " + if (hardeningReport.isReleaseCompliant && hardeningReport.evidence.productIdentity == product) "PASS" else "BLOCKED"
        )
        return FinalReleaseSignOffReport(reasons.isEmpty(), banner, summary, reasons)
    }
}
