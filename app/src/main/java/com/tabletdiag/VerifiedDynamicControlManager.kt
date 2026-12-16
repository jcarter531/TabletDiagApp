package com.tabletdiag

import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class VerifiedDynamicControlManager(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val writeGateCheck: (String) -> Boolean = { target -> WriteGate.allowed(target, true) }
) {
    data class ValidatedExecutionPreview(
        val controlId: String, val sessionId: String, val generation: Long,
        val authorizationEpoch: Long, val targetIdentity: String,
        val renderedPayload: String, val exactPayloadSha256: String,
        val riskTier: OperationRiskTier, val requiresExplicitConfirmation: Boolean,
        val preExecutionSummary: String
    )
    private val mutex = Mutex()
    private val stateGuard = Any()
    private val bindingSequence = AtomicLong()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val entries = LinkedHashMap<String, VerifiedDynamicControl>()
    private val formatters = LinkedHashMap<String, (String, Map<String, String>) -> String>()
    private val opaqueLegacyIds = LinkedHashSet<String>()
    private var activeSessionId: String? = null
    private var activeGeneration: Long? = null
    private var activeEpoch: Long? = null
    private var epoch = 0L
    private var activeTarget: String? = null
    private var lastArmed = false
    private var boundController: CentralSessionController? = null
    private var collectorJob: Job? = null
    private var revocationListener: (() -> Unit)? = null
    private var closed = false
    private val _snapshot = MutableStateFlow(buildSnapshotLocked())
    val snapshot: StateFlow<DynamicControlWorkspaceSnapshot> = _snapshot.asStateFlow()

    suspend fun bindToSession(sessionController: CentralSessionController) = mutex.withLock {
        check(!closed)
        detachLocked()
        val token = bindingSequence.incrementAndGet()
        val listener: () -> Unit = {
            synchronized(stateGuard) {
                if (bindingSequence.get() == token) applyLocked(sessionController.state.value)
            }
        }
        withContext(NonCancellable) {
            require(sessionController.addRevocationListener(listener))
            synchronized(stateGuard) {
                boundController = sessionController
                revocationListener = listener
                applyLocked(sessionController.state.value)
            }
            collectorJob = scope.launch {
                sessionController.state.collect {
                    synchronized(stateGuard) {
                        if (bindingSequence.get() == token) applyLocked(sessionController.state.value)
                    }
                }
            }
        }
    }

    private suspend fun detachLocked() {
        val old = synchronized(stateGuard) {
            bindingSequence.incrementAndGet()
            val pair = boundController to revocationListener
            boundController = null
            revocationListener = null
            invalidateForSessionTransition(null, null)
            pair
        }
        collectorJob?.cancel()
        collectorJob = null
        withContext(NonCancellable) {
            old.first?.let { controller -> old.second?.let { controller.removeRevocationListener(it) } }
        }
    }

    suspend fun unbindSession() = mutex.withLock { detachLocked() }

    suspend fun applySessionSnapshot(snap: CentralSessionSnapshot) = mutex.withLock {
        synchronized(stateGuard) {
            check(!closed)
            applyLocked(boundController?.state?.value ?: snap)
        }
    }

    private fun applyLocked(snap: CentralSessionSnapshot) {
        val connected = snap.connectionState == CentralConnectionState.CONNECTED &&
            snap.authorizationState != CentralAuthorizationState.REVOKED
        invalidateForSessionTransition(
            snap.sessionId.takeIf { connected }, snap.generation.takeIf { connected },
            snap.targetDeviceId.takeIf { connected },
            connected && snap.authorizationState == CentralAuthorizationState.ARMED &&
                snap.uncertainInFlightOperationId == null
        )
    }

    fun invalidateForSessionTransition(newSessionId: String?, newGeneration: Long?,
        newTargetIdentity: String? = null, isArmed: Boolean = false, forceInvalidate: Boolean = false) {
        synchronized(stateGuard) {
            val valid = !closed && !newSessionId.isNullOrBlank() && newGeneration != null &&
                newGeneration >= 0 && !newTargetIdentity.isNullOrBlank()
            val sid = newSessionId.takeIf { valid }
            val gen = newGeneration.takeIf { valid }
            val target = newTargetIdentity.takeIf { valid }
            val armed = valid && isArmed
            if (sid != activeSessionId || gen != activeGeneration || target != activeTarget ||
                (lastArmed && !armed) || forceInvalidate) {
                epoch = Math.addExact(epoch, 1L)
                activeSessionId = sid
                activeGeneration = gen
                activeTarget = target
                activeEpoch = epoch.takeIf { valid }
                entries.replaceAll { _, c -> copyCtrl(c, null, ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED) }
                formatters.clear()
            }
            lastArmed = armed
            refreshLocked()
        }
    }

    suspend fun registerVerifiedControl(
        template: LearnedCommandTemplate, controlId: String, targetIdentity: String,
        title: String, description: String, controlKind: DynamicControlKind,
        riskTier: OperationRiskTier, parameters: List<DynamicControlParameterSpec>,
        preExecutionSummaryTemplate: String, expectedResponseSummary: String,
        payloadFormatter: (String, Map<String, String>) -> String,
        defaultPayloadForHash: String? = null
    ): VerifiedDynamicControl = mutex.withLock {
        synchronized(stateGuard) {
            check(!closed)
            boundController?.let { applyLocked(it.state.value) }
            require(template.verificationState == CommandVerificationState.SESSION_REVALIDATED)
            require(riskTier.ordinal >= template.riskTier.ordinal)
            val sid = requireNotNull(activeSessionId)
            val gen = requireNotNull(activeGeneration)
            val ep = requireNotNull(activeEpoch)
            require(targetIdentity == activeTarget)
            require(template.lastValidatedSessionId == sid && template.lastValidatedGeneration == gen)
            require(template.compatibleHardwareFamilies.isEmpty() || targetIdentity in template.compatibleHardwareFamilies)
            require(parameters.map { it.name }.toSet() == template.parameters.map { it.name }.toSet())
            val digest = defaultPayloadForHash?.let {
                require(parameters.isEmpty() && it.isNotBlank())
                require(payloadFormatter(template.commandToken, emptyMap()) == it)
                sha256Hex(it)
            }
            val base = VerifiedDynamicControl(controlId, sid, gen, ep, targetIdentity, title,
                description, template.commandToken, controlKind, riskTier, parameters,
                preExecutionSummaryTemplate, expectedResponseSummary, riskTier != OperationRiskTier.READ_ONLY,
                digest, ControlAvailabilityStatus.LOCKED_DISARMED)
            opaqueLegacyIds.remove(controlId)
            val result = copyCtrl(base, digest, evaluateStatus(base))
            entries[controlId] = result
            formatters[controlId] = payloadFormatter
            _snapshot.value = buildSnapshotLocked()
            result
        }
    }

    suspend fun prepareValidatedControlExecution(controlId: String,
        parameterValues: Map<String, String>): ValidatedExecutionPreview = mutex.withLock {
        synchronized(stateGuard) {
            check(!closed)
            boundController?.let { applyLocked(it.state.value) }
            val cur = requireNotNull(entries[controlId])
            require(controlId !in opaqueLegacyIds &&
                cur.availabilityStatus != ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED)
            val fmt = requireNotNull(formatters[controlId])
            require(cur.sessionId == activeSessionId && cur.generation == activeGeneration &&
                cur.authorizationEpoch == activeEpoch && cur.targetIdentity == activeTarget)
            val values = LinkedHashMap(parameterValues)
            require(values.keys == cur.parameters.map { it.name }.toSet())
            cur.parameters.forEach { require(it.validate(values.getValue(it.name))) }
            val rendered = fmt(cur.commandToken, values)
            require(rendered.isNotBlank())
            val digest = sha256Hex(rendered)
            boundController?.let { applyLocked(it.state.value) }
            require(cur.sessionId == activeSessionId && cur.generation == activeGeneration &&
                cur.authorizationEpoch == activeEpoch && cur.targetIdentity == activeTarget)
            val updated = copyCtrl(cur, digest, evaluateStatus(cur, digest))
            entries[controlId] = updated
            _snapshot.value = buildSnapshotLocked()
            ValidatedExecutionPreview(controlId, cur.sessionId, cur.generation, cur.authorizationEpoch,
                cur.targetIdentity, rendered, digest, cur.riskTier, cur.requiresExplicitConfirmation,
                cur.preExecutionSummaryTemplate + " -> " + rendered)
        }
    }

    suspend fun syncFromLegacyControls(record: DeviceIntelligenceRecord?, executableIds: Set<String>,
        targetIdentity: String): List<DynamicDeviceControlInterface.Control> = mutex.withLock {
        val legacy = DynamicDeviceControlInterface.controls(record, executableIds)
        synchronized(stateGuard) {
            check(!closed)
            boundController?.let { applyLocked(it.state.value) }
            val sid = activeSessionId
            val gen = activeGeneration
            val ep = activeEpoch
            if (sid != null && gen != null && ep != null && targetIdentity == activeTarget) {
                opaqueLegacyIds.forEach { entries.remove(it); formatters.remove(it) }
                opaqueLegacyIds.clear()
                for (item in legacy) {
                    val spec = item.operation.control
                    val id = spec.operationId
                    val read = spec.effect == IntelligenceEffect.READ_ONLY && !spec.requiresConfirmation
                    val risk = if (read) OperationRiskTier.READ_ONLY else OperationRiskTier.DESTRUCTIVE_RECOVERY
                    val kind = if (read) DynamicControlKind.DIAGNOSTIC_ACTION else DynamicControlKind.STATE_MUTATING_ACTION
                    opaqueLegacyIds.add(id)
                    formatters.remove(id)
                    entries[id] = VerifiedDynamicControl(id, sid, gen, ep, targetIdentity,
                        spec.label, spec.description, id, kind, risk, emptyList(), spec.label,
                        item.notice, !read, null, ControlAvailabilityStatus.UNAVAILABLE_UNVERIFIED_OPERATION)
                }
                _snapshot.value = buildSnapshotLocked()
            }
        }
        legacy
    }

    suspend fun refreshAuthorizationStatuses() = mutex.withLock {
        synchronized(stateGuard) {
            boundController?.let { applyLocked(it.state.value) }
            refreshLocked()
        }
    }
    private fun refreshLocked() {
        entries.replaceAll { _, c ->
            if (c.availabilityStatus == ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED) c
            else copyCtrl(c, c.exactAuthorizedPayloadSha256, evaluateStatus(c))
        }
        _snapshot.value = buildSnapshotLocked()
    }
    suspend fun clearAll() = mutex.withLock {
        synchronized(stateGuard) { clearLocked() }
    }
    private fun clearLocked() {
        entries.clear()
        formatters.clear()
        opaqueLegacyIds.clear()
        _snapshot.value = buildSnapshotLocked()
    }
    suspend fun shutdown() = mutex.withLock {
        synchronized(stateGuard) { closed = true }
        detachLocked()
        scope.cancel()
        synchronized(stateGuard) { clearLocked() }
    }
    // UI readiness is not a transport authorization or a confirmation token.
    private fun evaluateStatus(c: VerifiedDynamicControl, digest: String? = c.exactAuthorizedPayloadSha256):
        ControlAvailabilityStatus = when {
        c.controlId in opaqueLegacyIds -> ControlAvailabilityStatus.UNAVAILABLE_UNVERIFIED_OPERATION
        !lastArmed || !writeGateCheck(c.targetIdentity) -> ControlAvailabilityStatus.LOCKED_DISARMED
        c.riskTier != OperationRiskTier.READ_ONLY || c.requiresExplicitConfirmation ->
            ControlAvailabilityStatus.LOCKED_CONFIRMATION_REQUIRED
        digest != null && digest.matches(Regex("[0-9a-f]{64}")) -> ControlAvailabilityStatus.READY_AUTHORIZED
        else -> ControlAvailabilityStatus.UNAVAILABLE_UNVERIFIED_OPERATION
    }
    private fun copyCtrl(c: VerifiedDynamicControl, d: String?, st: ControlAvailabilityStatus) =
        VerifiedDynamicControl(c.controlId, c.sessionId, c.generation, c.authorizationEpoch,
            c.targetIdentity, c.title, c.description, c.commandToken, c.controlKind, c.riskTier,
            c.parameters, c.preExecutionSummaryTemplate, c.expectedResponseSummary,
            c.requiresExplicitConfirmation, d, st)
    private fun buildSnapshotLocked(): DynamicControlWorkspaceSnapshot {
        val list = entries.values.toList()
        val ready = list.count { it.availabilityStatus == ControlAvailabilityStatus.READY_AUTHORIZED }
        val inv = list.count { it.availabilityStatus == ControlAvailabilityStatus.INVALIDATED_SESSION_CHANGED }
        return DynamicControlWorkspaceSnapshot(list, activeSessionId, activeGeneration, activeEpoch,
            ready, list.size - ready - inv, inv, clockMs().coerceAtLeast(0L))
    }
    private fun sha256Hex(s: String): String = MessageDigest.getInstance("SHA-256")
        .digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
}
