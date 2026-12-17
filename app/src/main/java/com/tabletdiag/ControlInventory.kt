package com.tabletdiag

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Descriptive snapshot only. No payloads, confirmation tokens or executable handles. */
internal class ControlInventory private constructor(
    private val owner: TransportOwnerObservation, private val generation: Long,
    val total: Int, val verifiedHere: Int, val listed: Int
) {
    val summary: String get() = "Saved controls · $total  |  Verified this session · $verifiedHere  |  " +
        "Listed by live registry · $listed"

    fun current(state: CentralSessionSnapshot, live: TransportOwnerObservation): Boolean =
        generation == state.generation && owner == live && valid(state,live)

    companion object {
        private fun valid(state: CentralSessionSnapshot, live: TransportOwnerObservation) =
            matchingSerialOwner(state,live) && state.authorizationState != CentralAuthorizationState.REVOKED &&
                !state.isOperationInFlight && state.uncertainInFlightOperationId == null &&
                live.activeWriteId == null && live.uncertainWriteId == null

        suspend fun inspect(binding: String, session: String, state: CentralSessionSnapshot,
            live: TransportOwnerObservation, record: DeviceIntelligenceRecord?,
            executableIds: Set<String>): ControlInventory? {
            if (record == null || record.operations.isEmpty() || !valid(state,live) ||
                binding != live.bindingId || session != live.sessionId) return null
            val target = live.targetDeviceId ?: return null
            val runtime = record.runtimeIdentity
            val matchingRuntime = runtime == null || runtime.sessionId.toString() == session
            val verified = record.operations.filter { operation ->
                matchingRuntime && operation.transport.name == live.transportType &&
                    operation.hasExecutionEvidence && operation.firmwareSha256 == record.firmwareSha256 &&
                    operation.evidence.any { it.tier == IntelligenceEvidenceTier.ExecutionVerified &&
                        it.sessionId?.toString() == session &&
                        (it.firmwareSha256 == null || it.firmwareSha256 == record.firmwareSha256) }
            }.map { it.control.operationId }.toSet()
            val manager = VerifiedDynamicControlManager()
            try {
                manager.applySessionSnapshot(state)
                val controls = manager.syncFromLegacyControls(record, executableIds.intersect(verified), target)
                val view = manager.snapshot.value
                if (view.activeSessionId != session || view.activeGeneration != state.generation ||
                    view.controls.size != record.operations.size || view.controls.any { it.targetIdentity != target })
                    return null
                return ControlInventory(live,state.generation,view.controls.size,verified.size,
                    controls.count { it.available })
            } finally {
                withContext(NonCancellable) { manager.shutdown() }
            }
        }
    }
}
