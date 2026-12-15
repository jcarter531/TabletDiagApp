package com.tabletdiag

import java.util.Collections

enum class CommandSemantics {
    READ_ONLY_QUERY, DIAGNOSTIC_INSPECTION, STATE_MUTATING_CONFIG,
    NON_VOLATILE_WRITE, DESTRUCTIVE_RECOVERY, AMBIGUOUS_UNCLASSIFIED
}

enum class CommandVerificationState {
    UNVERIFIED_GUESS, DOC_OR_HELP_PARSED, RESPONSE_STRUCTURE_VALIDATED,
    SESSION_REVALIDATED, REJECTED_AMBIGUOUS
}

data class LearnedCommandParameter(
    val name: String,
    val typeHint: String,
    val constraintsSummary: String,
    val required: Boolean
) {
    init { require(name.isNotBlank()) }
}

/** Immutable learning evidence, not an executable command or authorization grant.
 * A trusted producer must independently establish provenance and current-session
 * response correlation before assigning SESSION_REVALIDATED.
 */
class LearnedCommandTemplate(
    val templateId: String,
    val commandToken: String,
    val syntaxPattern: String,
    parameters: List<LearnedCommandParameter>,
    val semantics: CommandSemantics,
    val riskTier: OperationRiskTier,
    val verificationState: CommandVerificationState,
    compatibleHardwareFamilies: Set<String>,
    compatibleFirmwareVersions: Set<String>,
    val expectedResponsePattern: String,
    val evidenceSourceSummary: String,
    val responseStructureValidatedOnly: Boolean = true,
    val requiresCurrentSessionRevalidation: Boolean = true,
    val lastValidatedSessionId: String? = null,
    val lastValidatedGeneration: Long? = null,
    val learnedEpochMs: Long
) {
    val parameters: List<LearnedCommandParameter> =
        Collections.unmodifiableList(ArrayList(parameters))
    val compatibleHardwareFamilies: Set<String> =
        Collections.unmodifiableSet(LinkedHashSet(compatibleHardwareFamilies))
    val compatibleFirmwareVersions: Set<String> =
        Collections.unmodifiableSet(LinkedHashSet(compatibleFirmwareVersions))

    init {
        require(templateId.isNotBlank() && commandToken.isNotBlank())
        require(learnedEpochMs >= 0)
        require(this.parameters.map { it.name }.distinct().size == this.parameters.size)
        require((lastValidatedSessionId == null) == (lastValidatedGeneration == null))
        require(lastValidatedSessionId == null || lastValidatedSessionId.isNotBlank())
        require(lastValidatedGeneration == null || lastValidatedGeneration >= 0)
        require(verificationState != CommandVerificationState.SESSION_REVALIDATED ||
            (semantics != CommandSemantics.AMBIGUOUS_UNCLASSIFIED &&
                !lastValidatedSessionId.isNullOrBlank() && lastValidatedGeneration != null))
        require(verificationState != CommandVerificationState.UNVERIFIED_GUESS ||
            lastValidatedSessionId == null)
        // Classification must never understate the minimum risk of known semantics.
        val minimumRisk = when (semantics) {
            CommandSemantics.READ_ONLY_QUERY, CommandSemantics.DIAGNOSTIC_INSPECTION -> OperationRiskTier.READ_ONLY
            CommandSemantics.STATE_MUTATING_CONFIG -> OperationRiskTier.STATE_MUTATING
            CommandSemantics.NON_VOLATILE_WRITE -> OperationRiskTier.NON_VOLATILE_WRITE
            CommandSemantics.DESTRUCTIVE_RECOVERY, CommandSemantics.AMBIGUOUS_UNCLASSIFIED -> OperationRiskTier.DESTRUCTIVE_RECOVERY
        }
        require(riskTier.ordinal >= minimumRisk.ordinal)
    }
}

/** Immutable publication; session-revalidated entries must match the active session.
 * Counts partition templates by their current verification state.
 */
class CommandLearningSnapshot(
    templates: List<LearnedCommandTemplate>,
    val sessionRevalidatedCount: Int,
    val candidateOrDocCount: Int,
    val rejectedAmbiguousCount: Int,
    val activeSessionId: String?,
    val activeGeneration: Long?,
    val generatedEpochMs: Long
) {
    val templates: List<LearnedCommandTemplate> =
        Collections.unmodifiableList(ArrayList(templates))

    init {
        require((activeSessionId == null) == (activeGeneration == null))
        require(activeSessionId == null || activeSessionId.isNotBlank())
        require(activeGeneration == null || activeGeneration >= 0)
        require(generatedEpochMs >= 0)
        require(this.templates.map { it.templateId }.distinct().size == this.templates.size)
        val revalidated = this.templates.filter {
            it.verificationState == CommandVerificationState.SESSION_REVALIDATED
        }
        require(revalidated.all {
            activeSessionId != null && it.lastValidatedSessionId == activeSessionId &&
                it.lastValidatedGeneration == activeGeneration
        })
        require(sessionRevalidatedCount == revalidated.size)
        require(candidateOrDocCount == this.templates.count {
            it.verificationState in setOf(CommandVerificationState.UNVERIFIED_GUESS,
                CommandVerificationState.DOC_OR_HELP_PARSED,
                CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED)
        })
        require(rejectedAmbiguousCount == this.templates.count {
            it.verificationState == CommandVerificationState.REJECTED_AMBIGUOUS
        })
    }
}
