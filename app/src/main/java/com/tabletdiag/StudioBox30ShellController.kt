package com.tabletdiag

import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Non-owning shell. Host must serialize physical attachment changes with shell
 * actions and wire the central controller's revocation hooks to existing guards.
 * Suspend lifecycle methods are intended for a host-owned coroutine.
 */
class StudioBox30ShellController(
    private val sessionController: CentralSessionController,
    private val coordinator: StudioBox25Coordinator,
    private val intelligenceCoordinator: StudioBox26Coordinator,
    persistenceDir: File? = null
) {
    private val lifecycle = Mutex()
    @Volatile private var closed = false
    private var initialized = false
    private val adapters = listOf(
        UsbDetectionEngineAdapter(coordinator),
        UsbSerialEngineAdapter(coordinator),
        UartTransportEngineAdapter(coordinator),
        BleTransportEngineAdapter(coordinator),
        DeviceIntelligenceEngineAdapter(intelligenceCoordinator),
        SecurityPolicyEngineAdapter(coordinator)
    )
    private val serviceRegistry = HardwareServiceRegistry(adapters)
    internal val registeredEngineCount: Int get() = serviceRegistry.healthReports.value.keys.size
    private val healthMonitor = SystemHealthMonitor()
    private val incidentEngine = IncidentDetectionEngine(
        persistenceFile = persistenceDir?.let { File(it, "studiobox30-incidents.bin") }
    )
    private val mutableNavigation = MutableStateFlow(StudioBoxNavigationState())
    val navigationState: StateFlow<StudioBoxNavigationState> = mutableNavigation.asStateFlow()
    val sessionSnapshot: StateFlow<CentralSessionSnapshot> = sessionController.state
    val healthSnapshot: StateFlow<SystemHealthSnapshot> = healthMonitor.snapshot
    val incidentSnapshot: StateFlow<IncidentSnapshot> = incidentEngine.snapshot

    private val refreshAction = RecoveryActionType.REFRESH_DETECTION_AND_PERMISSIONS
    private val recoverySupervisor = RecoverySupervisor(
        incidents = incidentEngine,
        uncertainOperationId = { sessionSnapshot.value.uncertainInFlightOperationId ?: coordinator.transportObservation.value.uncertainWriteId },
        adapters = mapOf(refreshAction to object : SafeRecoveryAdapter {
            override suspend fun performInternalMaintenance(action: RecoveryActionType): Boolean {
                if (action != refreshAction || !recoveryAllowed()) return false
                refreshInternal()
                return recoveryAllowed()
            }
            override suspend fun verifyFreshHealth(): Boolean {
                if (!recoveryAllowed()) return false
                refreshInternal()
                // The available adapters cannot independently establish that
                // the particular incident's root cause has been repaired.
                // Never resolve an incident merely because a refresh completed.
                return false
            }
        })
    )
    val recoverySnapshot: StateFlow<RecoverySnapshot> = recoverySupervisor.snapshot

    private fun recoveryAllowed(): Boolean {
        val s = sessionSnapshot.value
        return !closed && recheckSafe(s,coordinator.transportObservation.value) &&
            coordinator.state().authorization == StudioBox25Coordinator.Authorization.LOCKED
    }

    /** Explicit suspend startup avoids blocking composition or racing shutdown. */
    suspend fun initialize() = lifecycle.withLock { initializeInternal() }

    private suspend fun initializeInternal() {
        check(!closed) { "Shell closed" }
        if (initialized) return
        healthMonitor.bindTo(sessionController, serviceRegistry)
        incidentEngine.bindTo(healthMonitor, sessionController)
        serviceRegistry.initializeAll()
        initialized = true
    }

    fun onSelectTab(tab: StudioBoxTab) = onUpdateNavigation { it.selectTab(tab) }
    fun onNavigateBack() = onUpdateNavigation { it.navigateBack() }
    /** Transform must be pure; StateFlow may retry it under contention. */
    fun onUpdateNavigation(transform: (StudioBoxNavigationState) -> StudioBoxNavigationState) {
        if (!closed) mutableNavigation.update(transform)
    }

    /**
     * Immediately revoke the gate before suspension. Do not call the existing
     * intelligence cancel(): it revokes the physical transport. Pending grants
     * cannot execute through the disarmed gate; intelligence-only cancellation
     * requires a separate backend API. Host hooks must preserve attachment.
     */
    suspend fun onDisarmRequested() {
        if (closed) return
        WriteGate.disarm()
        coordinator.disarmWrites()
        withContext(NonCancellable) {
            lifecycle.withLock {
                if (!closed) sessionController.disarmAndRevoke("user_disarm")
            }
        }
    }

    suspend fun onDisconnectRequested() {
        if (closed) return
        val generation = sessionSnapshot.value.generation
        WriteGate.disarm()
        withContext(NonCancellable) {
            lifecycle.withLock {
                if (closed || sessionSnapshot.value.generation != generation) return@withLock
                try {
                    intelligenceCoordinator.cancel()
                } finally {
                    try { coordinator.reset() }
                    finally { sessionController.onTransportDisconnected(generation, "user_disconnect") }
                }
            }
        }
    }

    private suspend fun refreshInternal() {
        // Registry exposes per-engine checks, not a bulk performHealthChecks API.
        adapters.forEach { serviceRegistry.performHealthCheck(it.engineId) }
        healthMonitor.evaluateStaleness()
    }

    suspend fun onRefreshHealthAndAdapters() = lifecycle.withLock {
        initializeInternal()
        refreshInternal()
    }

    suspend fun onTriggerSafeRecovery(incidentId: String): RecoveryAttemptRecord =
        lifecycle.withLock {
            initializeInternal()
            recoverLocked(incidentId)
        }

    internal suspend fun recheckIncident(selected: HardwareIncident): RecoveryAttemptRecord? =
        lifecycle.withLock {
            initializeInternal()
            val current = incidentSnapshot.value.incidents.firstOrNull { it.incidentId == selected.incidentId }
            if (current == null || current != selected || !recoveryAllowed() ||
                recheckBlock(current,sessionSnapshot.value,coordinator.transportObservation.value,
                    recoverySnapshot.value,System.currentTimeMillis()) != null) return@withLock null
            recoverLocked(current.incidentId)
        }

    private suspend fun recoverLocked(incidentId: String): RecoveryAttemptRecord =
        recoverySupervisor.recover(incidentId, refreshAction,
            destructiveOrStateChanging = !recoveryAllowed()).also { result ->
            if (result.outcome == RecoveryOutcome.DEFERRED_COOLDOWN)
                incidentEngine.finishUnverifiedCheck(incidentId)
        }

    /** Shared coordinators and central session controller remain host-owned. */
    suspend fun shutdown() = withContext(NonCancellable) {
        lifecycle.withLock {
            if (closed) return@withLock
            closed = true
            try { recoverySupervisor.shutdown() }
            finally {
                try { incidentEngine.shutdown() }
                finally {
                    try { healthMonitor.shutdown() }
                    finally { serviceRegistry.shutdownAll() }
                }
            }
            Unit
        }
    }
}

internal fun recheckSafe(state: CentralSessionSnapshot, owner: TransportOwnerObservation): Boolean =
    !state.isOperationInFlight && state.uncertainInFlightOperationId == null &&
        state.authorizationState != CentralAuthorizationState.ARMED &&
        !owner.gateArmed && owner.activeWriteId == null && owner.uncertainWriteId == null

internal fun recheckBlock(incident: HardwareIncident, state: CentralSessionSnapshot,
    owner: TransportOwnerObservation, recovery: RecoverySnapshot, now: Long): String? = when {
    incident.resolutionState == IncidentResolutionState.RESOLVED -> "Already resolved."
    incident.resolutionState == IncidentResolutionState.ESCALATED_MANUAL ||
        incident.incidentId in recovery.manualEscalationIncidentIds -> "Manual review required."
    incident.sessionId != null && incident.sessionId != state.sessionId -> "Incident belongs to another session."
    !recheckSafe(state,owner) -> "Disarm writes and verify any pending delivery first."
    now < (recovery.nextEligibleEpochMs[incident.incidentId] ?: 0L) -> "Waiting for the retry cooldown."
    else -> null
}

internal fun RecoveryAttemptRecord.checkMessage(): String = when (outcome) {
    RecoveryOutcome.SUCCEEDED_VERIFIED -> "Fresh health verification passed."
    RecoveryOutcome.DEFERRED_COOLDOWN -> "Attempt $attemptNumber. Resolution unverified. No automatic retry."
    RecoveryOutcome.BLOCKED_MAX_RETRIES -> "Retry limit reached. Review manually."
    RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE -> "Recheck blocked by safety checks."
    RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING -> "Delivery uncertain. Verify manually before continuing."
    RecoveryOutcome.FAILED_ESCALATED_MANUAL -> "Resolution unverified. Manual review required."
}
