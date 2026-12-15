package com.tabletdiag

import java.math.BigDecimal
import java.util.Collections

enum class DynamicControlKind {
    READ_QUERY_ACTION, DIAGNOSTIC_ACTION, PARAMETERIZED_CONFIG_ACTION,
    STATE_MUTATING_ACTION, NON_VOLATILE_WRITE_ACTION
}

enum class ControlAvailabilityStatus {
    READY_AUTHORIZED, LOCKED_DISARMED, LOCKED_CONFIRMATION_REQUIRED,
    INVALIDATED_SESSION_CHANGED, UNAVAILABLE_UNVERIFIED_OPERATION
}

data class DynamicControlParameterSpec(
    val name: String,
    val regex: String,
    val minimum: BigDecimal? = null,
    val maximum: BigDecimal? = null
) {
    private val pattern = Regex(regex)
    init {
        require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*")))
        require(minimum == null || maximum == null || minimum <= maximum)
    }
    fun validate(value: String): Boolean {
        if (value.length !in 1..256 || value.any { it.isISOControl() } || !pattern.matches(value)) return false
        if (minimum == null && maximum == null) return true
        val number = value.toBigDecimalOrNull() ?: return false
        return (minimum == null || number >= minimum) && (maximum == null || number <= maximum)
    }
}

class VerifiedDynamicControl(
    val controlId: String,
    val sessionId: String,
    val generation: Long,
    val authorizationEpoch: Long,
    val targetIdentity: String,
    val title: String,
    val description: String,
    val commandToken: String,
    val controlKind: DynamicControlKind,
    val riskTier: OperationRiskTier,
    parameters: List<DynamicControlParameterSpec>,
    val preExecutionSummaryTemplate: String,
    val expectedResponseSummary: String,
    val requiresExplicitConfirmation: Boolean,
    val exactAuthorizedPayloadSha256: String?,
    val availabilityStatus: ControlAvailabilityStatus
) {
    val parameters: List<DynamicControlParameterSpec> = Collections.unmodifiableList(ArrayList(parameters))
    init {
        require(listOf(controlId, sessionId, targetIdentity, title, commandToken).all { it.isNotBlank() })
        require(generation >= 0 && authorizationEpoch >= 0)
        require(this.parameters.map { it.name }.distinct().size == this.parameters.size)
        val minimumRisk = when (controlKind) {
            DynamicControlKind.READ_QUERY_ACTION, DynamicControlKind.DIAGNOSTIC_ACTION -> OperationRiskTier.READ_ONLY
            DynamicControlKind.PARAMETERIZED_CONFIG_ACTION, DynamicControlKind.STATE_MUTATING_ACTION -> OperationRiskTier.STATE_MUTATING
            DynamicControlKind.NON_VOLATILE_WRITE_ACTION -> OperationRiskTier.NON_VOLATILE_WRITE
        }
        require(riskTier.ordinal >= minimumRisk.ordinal)
        require(riskTier == OperationRiskTier.READ_ONLY || requiresExplicitConfirmation)
        require(exactAuthorizedPayloadSha256 == null || exactAuthorizedPayloadSha256.matches(Regex("[a-f0-9]{64}")))
        require(availabilityStatus != ControlAvailabilityStatus.READY_AUTHORIZED ||
            exactAuthorizedPayloadSha256 != null)
    }
}

class DynamicControlWorkspaceSnapshot(
    controls: List<VerifiedDynamicControl>,
    val activeSessionId: String?,
    val activeGeneration: Long?,
    val activeAuthorizationEpoch: Long?,
    val readyCount: Int,
    val lockedCount: Int,
    val invalidatedCount: Int,
    val generatedEpochMs: Long
) {
    val controls: List<VerifiedDynamicControl> = Collections.unmodifiableList(ArrayList(controls))
    init {
        require((activeSessionId == null) == (activeGeneration == null))
        require((activeSessionId == null) == (activeAuthorizationEpoch == null))
        require(activeSessionId == null || activeSessionId.isNotBlank())
        require(activeGeneration == null || activeGeneration >= 0)
        require(activeAuthorizationEpoch == null || activeAuthorizationEpoch >= 0)
        require(generatedEpochMs >= 0)
        require(this.controls.map { it.controlId }.distinct().size == this.controls.size)
        require(readyCount == this.controls.count { it.availabilityStatus == ControlAvailabilityStatus.READY_AUTHORIZED })
        require(invalidatedCount == this.controls.count { it.availabilityStatus == ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED })
        require(lockedCount == this.controls.size - readyCount - invalidatedCount)
        require(this.controls.filter { it.availabilityStatus != ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED }.all {
            it.sessionId == activeSessionId && it.generation == activeGeneration && it.authorizationEpoch == activeAuthorizationEpoch
        })
    }
}
