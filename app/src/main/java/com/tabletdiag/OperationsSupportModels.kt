package com.tabletdiag

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Collections

const val STUDIOBOX_PRODUCT_NAME = "StudioBox 3.0"
const val STUDIOBOX_EDITION_LABEL = "Professional Engineering Edition"

enum class DependencyAvailability {
    BUILTIN_READY, AVAILABLE_VERIFIED, MISSING_OPTIONAL,
    UNAVAILABLE_PRIVILEGE_REQUIRED, CHECKSUM_INVALID
}

private fun supportText(value: String): Boolean =
    value.isNotBlank() && value.none { it.isISOControl() }

data class ToolDependencyStatus(
    val toolId: String,
    val displayName: String,
    val category: String,
    val availability: DependencyAvailability,
    val versionSummary: String,
    val limitationNote: String
) {
    init {
        require(listOf(toolId, displayName, category).all(::supportText))
        require(listOf(versionSummary, limitationNote).all { it.isEmpty() || supportText(it) })
    }
}

/** Report metadata only. The producer must actually sanitize all input before construction.
 * A checksum or redaction flag alone is not proof that secrets were removed.
 */
class SanitizedDiagnosticReport(
    val reportId: String,
    val productIdentity: String,
    val generatedEpochMs: Long,
    val topologySummary: String,
    val healthSummary: String,
    incidentSummaries: List<String>,
    val redactionApplied: Boolean = true,
    val canonicalSha256: String
) {
    val incidentSummaries: List<String> = Collections.unmodifiableList(ArrayList(incidentSummaries))
    init {
        require(listOf(reportId, productIdentity).all(::supportText))
        require(generatedEpochMs >= 0)
        require(redactionApplied)
        require(canonicalSha256.matches(Regex("[0-9a-f]{64}")))
    }

    fun computeCanonicalSha256(): String = canonicalSha256(reportId, productIdentity,
        generatedEpochMs, topologySummary, healthSummary, incidentSummaries, redactionApplied)

    fun verifyChecksum(): Boolean = MessageDigest.isEqual(
        canonicalSha256.toByteArray(Charsets.US_ASCII),
        computeCanonicalSha256().toByteArray(Charsets.US_ASCII))

    companion object {
        fun canonicalSha256(reportId: String, productIdentity: String, generatedEpochMs: Long,
                            topologySummary: String, healthSummary: String,
                            incidentSummaries: List<String>, redactionApplied: Boolean = true): String {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun field(s: String) { out.writeInt(s.length); out.writeChars(s) }
                field("StudioBox.SanitizedDiagnosticReport.v1")
                field(reportId); field(productIdentity); out.writeLong(generatedEpochMs)
                field(topologySummary); field(healthSummary)
                out.writeInt(incidentSummaries.size)
                incidentSummaries.forEach { field(it) }
                out.writeBoolean(redactionApplied)
            }
            return MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        /** Accepts already sanitized summaries; performs no redaction itself. */
        fun create(reportId: String, productIdentity: String, generatedEpochMs: Long,
                   topologySummary: String, healthSummary: String,
                   incidentSummaries: List<String>): SanitizedDiagnosticReport {
            val incidents = ArrayList(incidentSummaries)
            return SanitizedDiagnosticReport(reportId, productIdentity, generatedEpochMs,
                topologySummary, healthSummary, incidents, true,
                canonicalSha256(reportId, productIdentity, generatedEpochMs,
                    topologySummary, healthSummary, incidents, true))
        }
    }
}

class OfflineHelpTopic(
    val topicId: String,
    val category: String,
    val title: String,
    val summary: String,
    steps: List<String>,
    val safetyWarning: String
) {
    val steps: List<String> = Collections.unmodifiableList(ArrayList(steps))
    init {
        require(listOf(topicId, category, title, summary, safetyWarning).all { it.isNotBlank() })
        require(this.steps.isNotEmpty() && this.steps.all { it.isNotBlank() })
    }
}
