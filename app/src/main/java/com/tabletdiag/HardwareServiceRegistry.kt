package com.tabletdiag

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

/**
 * Owns independent engine workers. Adapters must use cooperative cancellation
 * and existing authorization gates. No operation is automatically replayed.
 */
class HardwareServiceRegistry(
    engines: Collection<ManagedHardwareEngine>,
    private val maxQueueDepth: Int = 16,
    private val timeoutMs: Long = 5000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifecycle = Mutex()
    private val monitor = Any()
    private val buses = PhysicalBusId.values().associateWith { Semaphore(1) }
    private val byId = engines.associateBy { it.engineId }
    private val dependencies = byId.mapValues { it.value.dependencies.toSet() }
    private val requiredBuses = byId.mapValues { it.value.requiredBuses.toSet() }
    private val order: List<EngineId>
    private val generation = byId.keys.associateWith { 0L }.toMutableMap()
    private val initialized = mutableSetOf<EngineId>()
    private val attempted = mutableSetOf<EngineId>()
    private var started = false
    private var closed = false
    private val recovering = mutableSetOf<EngineId>()
    private val engineLocks = byId.keys.associateWith { Mutex() }
    private data class Request(
        val generation: Long,
        val reply: CompletableDeferred<EngineOperationResult>,
        val action: suspend (ManagedHardwareEngine) -> EngineOperationResult
    )
    private val queues: Map<EngineId, Channel<Request>>
    private val workers: List<Job>
    private val mutableHealth = MutableStateFlow<Map<EngineId, EngineHealthReport>>(emptyMap())
    val healthReports: StateFlow<Map<EngineId, EngineHealthReport>> = mutableHealth.asStateFlow()

    init {
        require(maxQueueDepth > 0 && timeoutMs > 0)
        require(byId.size == engines.size) { "Duplicate engine ID" }
        require(PhysicalBusId.values().map { it.lockPriority }.distinct().size == PhysicalBusId.values().size)
        val visiting = mutableSetOf<EngineId>()
        val visited = mutableSetOf<EngineId>()
        val sorted = mutableListOf<EngineId>()
        fun visit(id: EngineId) {
            require(id in byId) { "Missing dependency: $id" }
            if (id in visited) return
            require(visiting.add(id)) { "Circular dependency: $id" }
            dependencies.getValue(id).sortedBy { it.name }.forEach { visit(it) }
            visiting.remove(id)
            visited.add(id)
            sorted.add(id)
        }
        byId.keys.sortedBy { it.name }.forEach { visit(it) }
        order = sorted.toList()
        mutableHealth.value = byId.keys.associateWith {
            EngineHealthReport(it, EngineHealthState.UNKNOWN, null, "Not initialized", null, false, clock())
        }
        queues = byId.keys.associateWith { id ->
            Channel<Request>(maxQueueDepth, onUndeliveredElement = { request ->
                request.reply.complete(rejected(id, "Queue closed"))
            })
        }
        workers = order.map { id ->
            scope.launch {
                for (request in queues.getValue(id)) {
                    try {
                        if (!request.reply.isActive || !current(id, request.generation)) {
                            request.reply.complete(rejected(id, "Stale or cancelled request"))
                            continue
                        }
                        val result = bounded(id, rejected(id, "Operation timeout", EngineHealthState.NOT_RESPONDING)) {
                            if (!request.reply.isActive || !current(id, request.generation) || !ready(id))
                                rejected(id, "Session or dependency unavailable")
                            else request.action(byId.getValue(id))
                        }
                        val accepted = synchronized(monitor) {
                            if (!currentLocked(id, request.generation)) rejected(id, "Stale operation result")
                            else if (result.engineId != id) rejected(id, "Backend returned wrong engine ID")
                            else result
                        }
                        request.reply.complete(accepted)
                    } catch (e: CancellationException) {
                        request.reply.complete(rejected(id, "Operation cancelled; outcome may be uncertain"))
                        if (!currentCoroutineContext().isActive) throw e
                    } catch (e: Exception) {
                        request.reply.complete(rejected(id, "Backend failure: ${e.javaClass.simpleName}", EngineHealthState.FAILED))
                    } finally {
                        request.reply.complete(rejected(id, "Operation interrupted"))
                    }
                }
            }
        }
    }

    private fun rejected(id: EngineId, reason: String, status: EngineHealthState = EngineHealthState.OFFLINE) =
        EngineOperationResult(id, false, status, reason)

    private fun currentLocked(id: EngineId, token: Long) = !closed && generation[id] == token
    private fun current(id: EngineId, token: Long) = synchronized(monitor) { currentLocked(id, token) }
    private fun ready(id: EngineId) = synchronized(monitor) {
        !closed && id in initialized && id !in recovering &&
            dependencies.getValue(id).all { it in initialized && it !in recovering &&
                mutableHealth.value[it]?.status in availableStates }
    }

    private val availableStates = setOf(EngineHealthState.OPERATIONAL, EngineHealthState.ONLINE, EngineHealthState.STANDBY)

    private suspend fun <T> bounded(id: EngineId, fallback: T, block: suspend () -> T): T =
        withTimeoutOrNull(timeoutMs) {
            engineLocks.getValue(id).withLock {
                val acquired = mutableListOf<Semaphore>()
                try {
                    for (bus in requiredBuses.getValue(id).sortedBy { it.lockPriority }) {
                        val permit = buses.getValue(bus)
                        permit.acquire()
                        acquired.add(permit)
                    }
                    block()
                } finally {
                    acquired.asReversed().forEach { it.release() }
                }
            }
        } ?: fallback

    private fun report(id: EngineId, status: EngineHealthState, reason: String?, dependency: String,
                       eligible: Boolean = false, success: Boolean = false): EngineHealthReport =
        EngineHealthReport(id, status, reason, dependency,
            if (success) clock() else mutableHealth.value[id]?.lastSuccessEpochMs, eligible, clock())

    private fun publishLocked(value: EngineHealthReport) {
        mutableHealth.value = mutableHealth.value + (value.engineId to value)
    }

    private fun publish(id: EngineId, token: Long, value: EngineHealthReport): Boolean =
        synchronized(monitor) {
            if (!currentLocked(id, token) || value.engineId != id) false
            else { publishLocked(value); true }
        }

    private suspend fun <T> isolated(fallback: (String) -> T, action: suspend () -> T): T =
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { fallback("Backend failure: ${e.javaClass.simpleName}") }

    suspend fun initializeAll(): Map<EngineId, EngineHealthReport> = lifecycle.withLock {
        if (closed || started) return@withLock healthReports.value
        for (id in order) {
            val token = synchronized(monitor) { generation.getValue(id) }
            val missing = synchronized(monitor) { dependencies.getValue(id).filter { it !in initialized } }
            if (missing.isNotEmpty()) {
                publish(id, token, report(id, EngineHealthState.OFFLINE, "Dependency initialization failed", missing.joinToString()))
                continue
            }
            synchronized(monitor) { attempted.add(id) }
            val result = isolated({ rejected(id, it, EngineHealthState.FAILED) }) {
                bounded(id, rejected(id, "Initialization timeout", EngineHealthState.NOT_RESPONDING)) {
                    byId.getValue(id).initialize()
                }
            }
            synchronized(monitor) {
                if (currentLocked(id, token)) {
                    val valid = result.engineId == id
                    if (valid && result.success) initialized.add(id)
                    publishLocked(report(id, if (valid) result.status else EngineHealthState.FAILED,
                        if (valid) result.failureReason else "Wrong engine ID", "Dependencies initialized",
                        success = valid && result.success))
                }
            }
        }
        started = true
        healthReports.value
    }

    suspend fun performHealthCheck(engineId: EngineId): EngineHealthReport {
        val id = engineId
        require(id in byId)
        val token = synchronized(monitor) { generation.getValue(id) }
        if (!ready(id)) return healthReports.value.getValue(id)
        val value = isolated({ report(id, EngineHealthState.FAILED, it, "Health check failed") }) {
            bounded(id, report(id, EngineHealthState.NOT_RESPONDING, "Health check timeout", "Unknown")) {
                if (!current(id, token) || !ready(id)) healthReports.value.getValue(id)
                else byId.getValue(id).performHealthCheck()
            }
        }
        publish(id, token, if (value.engineId == id) value else report(id, EngineHealthState.FAILED, "Wrong engine ID", "Unknown"))
        return healthReports.value.getValue(id)
    }

    suspend fun enqueueOperation(engineId: EngineId, action: suspend (ManagedHardwareEngine) -> EngineOperationResult): EngineOperationResult {
        val id = engineId
        val reply = CompletableDeferred<EngineOperationResult>()
        synchronized(monitor) {
            if (id !in byId || !started || !ready(id)) return rejected(id, "Engine unavailable")
            val sent = queues.getValue(id).trySend(Request(generation.getValue(id), reply, action))
            if (sent.isFailure) return rejected(id, if (sent.isClosed) "Queue closed" else "Queue overflow", EngineHealthState.DEGRADED)
        }
        return try { reply.await() } finally { reply.cancel() }
    }

    suspend fun safeRecover(engineId: EngineId): RecoveryAttemptResult = lifecycle.withLock {
        val id = engineId
        require(id in byId)
        val token = synchronized(monitor) {
            val previous = mutableHealth.value.getValue(id)
            if (closed || id !in initialized || !previous.recoveryEligible || !ready(id))
                return@withLock RecoveryAttemptResult(id, false, false, previous.status, "Recovery not eligible")
            recovering.add(id)
            val next = generation.getValue(id) + 1
            generation[id] = next
            publishLocked(report(id, EngineHealthState.RECOVERING, null, "Recovery in progress"))
            next
        }
        try {
            val result = isolated({ RecoveryAttemptResult(id, true, false, EngineHealthState.FAILED, it) }) {
                bounded(id, RecoveryAttemptResult(id, true, false, EngineHealthState.NOT_RESPONDING, "Recovery timeout")) {
                    byId.getValue(id).safeRecover()
                }
            }
            val valid = if (result.engineId == id) result else RecoveryAttemptResult(id, true, false, EngineHealthState.FAILED, "Wrong engine ID")
            publish(id, token, report(id, valid.status, valid.failureReason, "Recovery completed", success = valid.recovered))
            valid
        } finally {
            synchronized(monitor) {
                recovering.remove(id)
                if (currentLocked(id, token) && mutableHealth.value[id]?.status == EngineHealthState.RECOVERING)
                    publishLocked(report(id, EngineHealthState.UNVERIFIED, "Recovery interrupted", "Unknown"))
            }
        }
    }

    suspend fun shutdownAll(): Map<EngineId, EngineHealthReport> = lifecycle.withLock {
        synchronized(monitor) {
            if (closed) return@withLock healthReports.value
            closed = true
            generation.keys.toList().forEach { generation[it] = generation.getValue(it) + 1 }
            queues.values.forEach { it.cancel() }
        }
        withContext(NonCancellable) {
            workers.forEach { it.cancel() }
            try {
                for (id in order.asReversed()) {
                    val result = if (id in attempted) isolated({ rejected(id, it, EngineHealthState.FAILED) }) {
                        bounded(id, rejected(id, "Shutdown timeout", EngineHealthState.NOT_RESPONDING)) {
                            byId.getValue(id).shutdown()
                        }
                    } else EngineOperationResult(id, true, EngineHealthState.OFFLINE)
                    synchronized(monitor) {
                        initialized.remove(id)
                        publishLocked(report(id, if (result.success && result.engineId == id) EngineHealthState.OFFLINE
                            else if (result.engineId == id) result.status else EngineHealthState.FAILED,
                            result.failureReason, "Registry closed"))
                    }
                }
            } finally { scope.cancel() }
        }
        healthReports.value
    }
}
