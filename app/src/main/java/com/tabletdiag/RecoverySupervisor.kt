package com.tabletdiag

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only trusted internal maintenance adapters may implement this contract.
 * No command replay, hardware writes, authorization changes or configuration restoration.
 * Verification must obtain fresh independent evidence, not reuse the action result.
 */
interface SafeRecoveryAdapter {
    suspend fun performInternalMaintenance(action: RecoveryActionType): Boolean
    suspend fun verifyFreshHealth(): Boolean
}

class RecoverySupervisor(
    private val incidents: IncidentDetectionEngine,
    private val uncertainOperationId: () -> String?,
    private val adapters: Map<RecoveryActionType, SafeRecoveryAdapter>,
    private val policy: RecoveryPolicy = RecoveryPolicy(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sentinel: CrashRecoverySentinel? = null
) {
    private val mutex = Mutex()
    private val trustedAdapters = adapters.toMap()
    private val attempts = mutableListOf<RecoveryAttemptRecord>()
    private val counts = linkedMapOf<String, Int>()
    private val eligible = linkedMapOf<String, Long>()
    private val escalated = linkedSetOf<String>()
    private var closed = false
    private val mutableSnapshot = MutableStateFlow(RecoverySnapshot(crashSessionMarker = sentinel?.marker))
    val snapshot = mutableSnapshot.asStateFlow()

    private fun deadline(now: Long, delay: Long): Long =
        if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay

    private fun backoff(attempt: Int): Long {
        var delay = policy.baseBackoffMs
        repeat((attempt - 1).coerceAtLeast(0)) {
            delay = if (delay > policy.maxBackoffMs / 2) policy.maxBackoffMs else delay * 2
        }
        return delay.coerceAtMost(policy.maxBackoffMs)
    }

    private fun publish(uncertain: String?) {
        mutableSnapshot.value = RecoverySnapshot(attempts, counts, eligible, escalated,
            sentinel?.marker, uncertain?.let { "pending" })
    }

    suspend fun recover(
        incidentId: String,
        action: RecoveryActionType,
        destructiveOrStateChanging: Boolean = false,
        requestsRearm: Boolean = false,
        restoresUnsafeConfiguration: Boolean = false
    ): RecoveryAttemptRecord = mutex.withLock {
        val start = clock()
        val incident = incidents.snapshot.value.incidents.firstOrNull { it.incidentId == incidentId }
        val safeId = incident?.incidentId ?: "unknown"
        var count = counts[safeId] ?: 0
        var uncertain: String? = null
        fun pending(): Boolean {
            uncertain = try { uncertainOperationId() } catch (_: Exception) { "unknown" }
            return uncertain != null
        }
        fun record(outcome: RecoveryOutcome, verified: Boolean = false): RecoveryAttemptRecord {
            val value = RecoveryAttemptRecord(safeId, action, outcome, count, start,
                maxOf(start, clock()), eligible[safeId], verified, outcome.name)
            attempts.add(value)
            if (attempts.size > 500) attempts.removeAt(0)
            publish(uncertain)
            return value
        }
        suspend fun escalate(reason: String) {
            if (incident != null) {
                escalated.add(safeId)
                incidents.escalateManual(safeId, reason)
            }
        }
        if (pending()) {
            escalate("Uncertain delivery requires manual review")
            return@withLock record(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING)
        }
        val adapter = trustedAdapters[action]
        if (closed || incident == null || destructiveOrStateChanging || requestsRearm ||
            restoresUnsafeConfiguration || adapter == null ||
            incident.resolutionState == IncidentResolutionState.RESOLVED) {
            return@withLock record(RecoveryOutcome.BLOCKED_UNSAFE_OR_DESTRUCTIVE)
        }
        if (count >= policy.maxRetriesPerIncident) {
            escalate("Recovery retry limit reached")
            return@withLock record(RecoveryOutcome.BLOCKED_MAX_RETRIES)
        }
        if (safeId in escalated || incident.resolutionState == IncidentResolutionState.ESCALATED_MANUAL) {
            return@withLock record(RecoveryOutcome.FAILED_ESCALATED_MANUAL)
        }
        if (start < (eligible[safeId] ?: Long.MIN_VALUE)) {
            return@withLock record(RecoveryOutcome.DEFERRED_COOLDOWN)
        }
        count++
        counts[safeId] = count
        incidents.markRecovering(safeId, "Internal maintenance")
        try {
            if (pending()) {
                escalate("Uncertain delivery requires manual review")
                return@withLock record(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING)
            }
            val performed = adapter.performInternalMaintenance(action)
            val verified = performed && !pending() && adapter.verifyFreshHealth()
            if (pending()) {
                escalate("Uncertain delivery requires manual review")
                return@withLock record(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING)
            }
            val current = incidents.snapshot.value.incidents.firstOrNull { it.incidentId == safeId }
            if (verified && current?.resolutionState == IncidentResolutionState.RECOVERING &&
                current.occurrenceCount == incident.occurrenceCount &&
                current.lastSeenEpochMs == incident.lastSeenEpochMs) {
                incidents.resolveIncident(safeId, "Fresh independent health verification")
                eligible[safeId] = deadline(clock(), policy.cooldownWindowMs)
                return@withLock record(RecoveryOutcome.SUCCEEDED_VERIFIED, true)
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                escalate("Recovery interrupted; manual review required")
                record(RecoveryOutcome.FAILED_ESCALATED_MANUAL)
            }
            throw cancelled
        } catch (_: Exception) {
            // Never publish raw exception text or command payloads.
        }
        if (pending()) {
            escalate("Uncertain delivery requires manual review")
            return@withLock record(RecoveryOutcome.BLOCKED_UNCERTAIN_WRITE_PENDING)
        }
        eligible[safeId] = deadline(clock(), backoff(count))
        if (count >= policy.maxRetriesPerIncident) {
            escalate("Recovery retry limit reached without verified health")
            record(RecoveryOutcome.FAILED_ESCALATED_MANUAL)
        } else {
            record(RecoveryOutcome.DEFERRED_COOLDOWN)
        }
    }

    suspend fun shutdown() = mutex.withLock {
        if (!closed) {
            closed = true
            sentinel?.shutdown()
            publish(null)
        }
    }
}

/** Startup inspection detects incomplete prior sessions, not proof of a crash.
 * No claim of monitoring after process termination. Use one owner per marker file.
 */
class CrashRecoverySentinel(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Volatile var persistenceAvailable = false
        private set
    @Volatile var marker: CrashSessionMarker
        private set

    init {
        var unreadable = false
        val prior = try {
            if (!file.exists()) null else {
                require(file.length() <= 4096)
                java.io.DataInputStream(file.inputStream().buffered()).use { input ->
                    require(input.readInt() == 1)
                    val id = UUID.fromString(input.readUTF()).toString()
                    val started = input.readLong()
                    val clean = if (input.readBoolean()) input.readLong() else null
                    require(clean == null || clean >= started)
                    require(input.read() == -1)
                    CrashSessionMarker(id, started, clean)
                }
            }
        } catch (_: Exception) { unreadable = true; null }
        val incomplete = prior != null && prior.cleanShutdownEpochMs == null
        marker = CrashSessionMarker(UUID.randomUUID().toString(), clock(),
            wasIncompletePriorSession = incomplete,
            crashSummarySanitized = when {
                unreadable -> "Prior marker unreadable; session status unknown"
                incomplete -> "Prior session incomplete; cause unconfirmed"
                else -> null
            })
        persist()
    }

    @Synchronized fun markStage(stage: RecoveryActionType) {
        if (marker.cleanShutdownEpochMs == null) marker = marker.copy(lastActiveStage = stage.name)
    }

    @Synchronized fun shutdown() {
        if (marker.cleanShutdownEpochMs == null) {
            marker = marker.copy(cleanShutdownEpochMs = maxOf(clock(), marker.startedEpochMs))
        }
        persist()
    }

    private fun persist() {
        var temp: File? = null
        try {
            val parent = file.absoluteFile.parentFile ?: error("Missing parent")
            require(parent.isDirectory || parent.mkdirs())
            val staging = File.createTempFile("recovery-", ".tmp", parent)
            temp = staging
            java.io.DataOutputStream(staging.outputStream().buffered()).use { out ->
                out.writeInt(1)
                out.writeUTF(marker.sessionId)
                out.writeLong(marker.startedEpochMs)
                out.writeBoolean(marker.cleanShutdownEpochMs != null)
                marker.cleanShutdownEpochMs?.let { out.writeLong(it) }
            }
            java.nio.file.Files.move(staging.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            persistenceAvailable = true
        } catch (_: Exception) { persistenceAvailable = false }
        finally { temp?.delete() }
    }
}
