package com.tabletdiag

import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Observational diagnostics only. Never authorizes, retries or writes to hardware. */
class IncidentDetectionEngine(
    private val persistenceFile: File? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class SerialStage {
        ADAPTER_DETECTION, PERMISSION, PORT_OPENING, FRAMING, AUTHORIZATION,
        TX_ATTEMPT, TX_RESULT, RX_TIMEOUT, VALIDATION, DOWNSTREAM_IDENTITY
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val records = linkedMapOf<String, HardwareIncident>()
    private var generation = 0L
    private var closed = false
    private var collectors = emptyList<Job>()
    private val mutableSnapshot = MutableStateFlow(IncidentSnapshot(emptyList(), 0, 0, 0, 0, 0L))
    val snapshot: StateFlow<IncidentSnapshot> = mutableSnapshot.asStateFlow()
    private val maxRecords = 200
    private val maxTimestamps = 50
    private val shutdownComplete = CompletableDeferred<Unit>()
    private var loaded = false

    // Closed vocabulary: arbitrary caller text is never persisted or published.
    // Normalize only recognized diagnostic concepts, not raw payloads or identities.
    private fun normalizedReason(reason: String?): String {
        val s = reason.orEmpty().take(4096).lowercase(Locale.ROOT)
        return when {
            "timeout" in s || "timed out" in s -> "Timeout"
            "permission" in s -> "Permission unavailable"
            "revok" in s || "disarm" in s -> "Authorization revoked"
            "overflow" in s || "queue full" in s -> "Queue overflow"
            "stale" in s || "invalid session" in s -> "Invalid or stale session"
            "missing" in s || "not found" in s -> "Required resource missing"
            "disconnect" in s -> "Unexpected disconnect"
            "nonresponse" in s || "no response" in s -> "No response"
            "exception" in s || "crash" in s -> "Service exception"
            "denied" in s -> "Access denied"
            else -> "Reported fault; cause unconfirmed"
        }
    }
    private fun <T> frozen(values: Collection<T>): List<T> =
        Collections.unmodifiableList(ArrayList(values))
    private fun stageAction(stage: SerialStage?): String = when (stage) {
        SerialStage.ADAPTER_DETECTION -> "Inspect USB adapter detection and cable"
        SerialStage.PERMISSION -> "Inspect USB permission state"
        SerialStage.PORT_OPENING -> "Inspect serial driver and port availability"
        SerialStage.FRAMING -> "Verify candidate baud rate, parity and stop bits"
        SerialStage.AUTHORIZATION -> "Inspect target-specific authorization; do not rearm automatically"
        SerialStage.TX_ATTEMPT, SerialStage.TX_RESULT -> "Inspect guarded TX result; do not replay uncertain writes"
        SerialStage.RX_TIMEOUT -> "Inspect RX wiring, framing and target response"
        SerialStage.VALIDATION -> "Inspect response framing and protocol validation"
        SerialStage.DOWNSTREAM_IDENTITY -> "Verify downstream identity independently of adapter identity"
        null -> "Inspect component diagnostics and obtain fresh evidence"
    }
    private fun stageCauses(stage: SerialStage?): List<String> = when (stage) {
        SerialStage.ADAPTER_DETECTION -> listOf("Adapter absent", "Cable or USB host issue")
        SerialStage.PERMISSION -> listOf("USB permission unavailable")
        SerialStage.PORT_OPENING -> listOf("Driver unavailable", "Port busy")
        SerialStage.FRAMING -> listOf("Framing mismatch")
        SerialStage.AUTHORIZATION -> listOf("Authorization unavailable or revoked")
        SerialStage.TX_ATTEMPT, SerialStage.TX_RESULT -> listOf("Transport interruption", "Delivery uncertain")
        SerialStage.RX_TIMEOUT -> listOf("RX wiring issue", "Framing mismatch", "Target not responding")
        SerialStage.VALIDATION -> listOf("Unexpected response format", "Protocol mismatch")
        SerialStage.DOWNSTREAM_IDENTITY -> listOf("Identity not independently verified")
        null -> emptyList()
    }
    private fun publish(now: Long) {
        val list = frozen(records.values.sortedByDescending { it.lastSeenEpochMs })
        val active = list.filter { it.resolutionState != IncidentResolutionState.RESOLVED }
        mutableSnapshot.value = IncidentSnapshot(list, active.size,
            active.count { it.severity == IncidentSeverity.CRITICAL },
            active.count { it.severity == IncidentSeverity.WARNING },
            list.size - active.size, now)
    }
    private fun add(category: IncidentCategory, componentId: MonitoredComponentId,
                    sessionId: String?, severity: IncidentSeverity, reason: String?,
                    stage: SerialStage?, now: Long): HardwareIncident {
        val normalized = normalizedReason(reason)
        val key = "${category.name}:${componentId.name}:$normalized"
        val old = records[key]
        val safeSession = sessionId?.let { runCatching { UUID.fromString(it).toString() }.getOrNull() }
        val value = HardwareIncident(old?.incidentId ?: UUID.randomUUID().toString(), key,
            category, componentId, safeSession, old?.firstSeenEpochMs ?: now,
            maxOf(old?.lastSeenEpochMs ?: now, now),
            ((old?.occurrenceCount ?: 0).toLong() + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            maxOf(old?.severity ?: severity, severity),
            if (stage == null) "Observed ${category.name}" else "Observed fault at ${stage.name}",
            normalized, frozen(stageCauses(stage)), "No automatic recovery performed",
            IncidentResolutionState.OPEN, stageAction(stage),
            frozen(((old?.occurrenceTimestamps ?: emptyList()) + now).takeLast(maxTimestamps)))
        records.remove(key)
        records[key] = value
        while (records.size > maxRecords) {
            val victim = records.entries.firstOrNull { it.value.resolutionState == IncidentResolutionState.RESOLVED }
                ?: records.entries.first()
            records.remove(victim.key)
        }
        return value
    }
    // Versioned, bounded binary metadata. No arbitrary strings from callers are written.
    // A corrupt or inaccessible file is ignored; diagnostics remain available in memory.
    @Volatile var persistenceAvailable: Boolean = persistenceFile == null
        private set
    private fun load() {
        if (loaded) return
        loaded = true
        val file = persistenceFile ?: return
        try {
            if (!file.exists()) { persistenceAvailable = true; return }
            require(file.length() <= 2_000_000L)
            val restored = linkedMapOf<String, HardwareIncident>()
            java.io.DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == 1)
                val count = input.readInt()
                require(count in 0..maxRecords)
                repeat(count) {
                    val incidentId = UUID.fromString(input.readUTF()).toString()
                    val category = IncidentCategory.valueOf(input.readUTF())
                    val component = MonitoredComponentId.valueOf(input.readUTF())
                    val session = input.readUTF().takeIf { it.isNotEmpty() }?.let { UUID.fromString(it).toString() }
                    val first = input.readLong()
                    val last = input.readLong()
                    val occurrences = input.readInt()
                    require(occurrences > 0 && last >= first)
                    val severity = IncidentSeverity.valueOf(input.readUTF())
                    val reason = normalizedReason(input.readUTF())
                    val stage = input.readUTF().takeIf { it.isNotEmpty() }?.let { SerialStage.valueOf(it) }
                    val state = IncidentResolutionState.valueOf(input.readUTF())
                    val n = input.readInt()
                    require(n in 1..maxTimestamps && n <= occurrences)
                    val times = List(n) { input.readLong() }
                    val key = "${category.name}:${component.name}:$reason"
                    restored[key] = HardwareIncident(incidentId, key, category, component, session,
                        first, last, occurrences, severity,
                        if (stage == null) "Observed ${category.name}" else "Observed fault at ${stage.name}",
                        reason, frozen(stageCauses(stage)), "Restored diagnostic state", state,
                        stageAction(stage), frozen(times))
                }
                require(input.read() == -1)
            }
            records.putAll(restored)
            persistenceAvailable = true
        } catch (_: Exception) { persistenceAvailable = false }
    }
    private fun persist() {
        val file = persistenceFile ?: return
        var temp: File? = null
        try {
            val parent = file.absoluteFile.parentFile ?: error("No parent")
            if (!parent.exists()) require(parent.mkdirs())
            val staging = File.createTempFile("incident-", ".tmp", parent)
            temp = staging
            java.io.DataOutputStream(staging.outputStream().buffered()).use { out ->
                out.writeInt(1); out.writeInt(records.size)
                for (r in records.values) {
                    out.writeUTF(r.incidentId); out.writeUTF(r.category.name); out.writeUTF(r.componentId.name)
                    out.writeUTF(r.sessionId.orEmpty()); out.writeLong(r.firstSeenEpochMs)
                    out.writeLong(r.lastSeenEpochMs); out.writeInt(r.occurrenceCount)
                    out.writeUTF(r.severity.name); out.writeUTF(r.knownReason.orEmpty())
                    out.writeUTF(SerialStage.values().firstOrNull { r.evidenceSummary == "Observed fault at ${it.name}" }?.name.orEmpty())
                    out.writeUTF(r.resolutionState.name); out.writeInt(r.occurrenceTimestamps.size)
                    r.occurrenceTimestamps.forEach { out.writeLong(it) }
                }
            }
            java.nio.file.Files.move(staging.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            persistenceAvailable = true
        } catch (_: Exception) { persistenceAvailable = false }
        finally { runCatching { temp?.delete() } }
    }
    private suspend fun mutate(token: Long? = null, action: (Long) -> Unit) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed || (token != null && token != generation)) return@withLock
                load()
                val now = clock()
                action(now)
                publish(now)
                persist()
            }
        }

    /** Explicit fault event; caller must establish actual failure, not mere detection. */
    suspend fun reportIncident(category: IncidentCategory, componentId: MonitoredComponentId,
                               severity: IncidentSeverity, evidenceSummary: String,
                               knownReason: String? = null, sessionId: String? = null,
                               serialStage: SerialStage? = null) {
        if (evidenceSummary.isBlank()) return
        mutate { now -> add(category, componentId, sessionId, severity,
            knownReason ?: evidenceSummary, serialStage, now) }
    }
    private suspend fun transition(id: String, state: IncidentResolutionState, detail: String) =
        mutate { _ ->
            val entry = records.entries.firstOrNull { it.value.incidentId == id }
            if (entry != null && detail.isNotBlank()) {
                entry.setValue(entry.value.copy(resolutionState = state,
                    recoveryStatus = when (state) {
                        IncidentResolutionState.RECOVERING -> "Recovery reported in progress"
                        IncidentResolutionState.RESOLVED -> "Resolution reported by caller"
                        IncidentResolutionState.ESCALATED_MANUAL -> "Manual intervention requested"
                        IncidentResolutionState.OPEN -> "Open"
                    }))
            }
        }
    /** A passive recheck has finished without proof of resolution. Preserve newer transitions. */
    internal suspend fun finishUnverifiedCheck(id: String) = mutate { _ ->
        val entry = records.entries.firstOrNull { it.value.incidentId == id }
        if (entry != null && entry.value.resolutionState == IncidentResolutionState.RECOVERING) {
            entry.setValue(entry.value.copy(resolutionState = IncidentResolutionState.OPEN,
                recoveryStatus = "Service recheck ended without verification"))
        }
    }

    suspend fun markRecovering(incidentId: String, detail: String) =
        transition(incidentId, IncidentResolutionState.RECOVERING, detail)
    suspend fun resolveIncident(incidentId: String, resolutionDetail: String) =
        transition(incidentId, IncidentResolutionState.RESOLVED, resolutionDetail)
    suspend fun escalateManual(incidentId: String, reason: String) =
        transition(incidentId, IncidentResolutionState.ESCALATED_MANUAL, reason)

    private fun category(r: MonitoredComponentRecord): IncidentCategory {
        val reason = normalizedReason(r.failureReason)
        return when {
            r.componentId in setOf(MonitoredComponentId.HEALTH_MONITOR, MonitoredComponentId.HEALTH_MONITOR_SELF) -> IncidentCategory.MONITOR_SELF_FAILURE
            reason == "Authorization revoked" -> IncidentCategory.AUTHORIZATION_REVOCATION
            reason == "Invalid or stale session" -> IncidentCategory.INVALID_OR_STALE_SESSION
            r.componentId == MonitoredComponentId.NATIVE_BINARIES -> IncidentCategory.MISSING_BINARY_OR_LIBRARY
            r.componentId == MonitoredComponentId.BACKGROUND_QUEUES -> IncidentCategory.BACKGROUND_QUEUE_TIMEOUT_OR_OVERFLOW
            r.componentId in setOf(MonitoredComponentId.INTELLIGENCE_DATABASE, MonitoredComponentId.OFFLINE_STORAGE, MonitoredComponentId.PERSISTENT_LOGGER) -> IncidentCategory.DATABASE_OR_STORAGE_FAILURE
            r.componentId in setOf(MonitoredComponentId.BLUETOOTH_ADAPTER_STATE) -> IncidentCategory.BLUETOOTH_ADAPTER_OR_SCAN_FAILURE
            r.componentId in setOf(MonitoredComponentId.BLE_TRANSPORT, MonitoredComponentId.NORDIC_UART, MonitoredComponentId.BLE_NOTIFICATION_SUBSCRIPTIONS) -> IncidentCategory.BLE_CONNECTION_OR_SUBSCRIPTION_FAILURE
            r.componentId in setOf(MonitoredComponentId.USB_DETECTION, MonitoredComponentId.USB_PERMISSION_GATE) -> IncidentCategory.USB_DETECTION_OR_PERMISSION_FAILURE
            r.componentId in setOf(MonitoredComponentId.ADB_BRIDGE, MonitoredComponentId.FASTBOOT_BRIDGE) -> IncidentCategory.ADB_OR_FASTBOOT_INIT_FAILURE
            r.componentId in setOf(MonitoredComponentId.SERIAL_RX_PATH, MonitoredComponentId.PROTOCOL_ANALYZER, MonitoredComponentId.PROTOCOL_DECODER) && r.status == EngineHealthState.NOT_RESPONDING -> IncidentCategory.DOWNSTREAM_TARGET_NONRESPONSE
            stage(r.componentId) != null -> IncidentCategory.SERIAL_OPEN_OR_IO_TIMEOUT
            reason == "Service exception" -> IncidentCategory.SERVICE_CRASH_OR_EXCEPTION
            else -> IncidentCategory.UNCLASSIFIED_HARDWARE_FAULT
        }
    }
    private fun stage(id: MonitoredComponentId): SerialStage? = when (id) {
        MonitoredComponentId.USB_DETECTION -> SerialStage.ADAPTER_DETECTION
        MonitoredComponentId.USB_PERMISSION_GATE -> SerialStage.PERMISSION
        MonitoredComponentId.USB_SERIAL, MonitoredComponentId.UART_TRANSPORT -> SerialStage.PORT_OPENING
        MonitoredComponentId.UART_FRAMING_CONFIG -> SerialStage.FRAMING
        MonitoredComponentId.CONFIRMATION_GATE -> SerialStage.AUTHORIZATION
        MonitoredComponentId.SERIAL_TX_PATH -> SerialStage.TX_RESULT
        MonitoredComponentId.SERIAL_RX_PATH -> SerialStage.RX_TIMEOUT
        MonitoredComponentId.PROTOCOL_DECODER -> SerialStage.VALIDATION
        MonitoredComponentId.PROTOCOL_ANALYZER -> SerialStage.DOWNSTREAM_IDENTITY
        else -> null
    }
    private fun isFault(r: MonitoredComponentRecord): Boolean = when (r.status) {
        EngineHealthState.FAILED, EngineHealthState.NOT_RESPONDING, EngineHealthState.DEGRADED -> true
        EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED -> !r.failureReason.isNullOrBlank()
        else -> false
    }

    suspend fun bindTo(healthMonitor: SystemHealthMonitor, sessionController: CentralSessionController) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (closed) return@withLock
                load(); publish(clock())
                collectors.forEach { it.cancel() }
                val token = ++generation
                collectors = listOf(scope.launch {
                    var previous = emptyMap<MonitoredComponentId, MonitoredComponentRecord>()
                    healthMonitor.snapshot.collect { health ->
                        mutate(token) { now ->
                            for ((id, r) in health.records) {
                                val old = previous[id]
                                val changed = old == null || old.status != r.status ||
                                    old.failureReason != r.failureReason || old.errorCode != r.errorCode ||
                                    old.lastObservedEpochMs != r.lastObservedEpochMs
                                if (changed && isFault(r)) {
                                    val cat = category(r)
                                    add(cat, id, sessionController.state.value.sessionId,
                                        if (cat == IncidentCategory.MONITOR_SELF_FAILURE) IncidentSeverity.CRITICAL
                                        else if (r.status == EngineHealthState.FAILED) IncidentSeverity.ERROR
                                        else IncidentSeverity.WARNING,
                                        r.failureReason ?: r.status.name, stage(id), now)
                                }
                            }
                            previous = health.records
                        }
                    }
                }, scope.launch {
                    var previous: CentralSessionSnapshot? = null
                    sessionController.state.collect { s ->
                        mutate(token) { now ->
                            val old = previous
                            if (s.authorizationState == CentralAuthorizationState.REVOKED &&
                                (old?.authorizationState != s.authorizationState || old.generation != s.generation) &&
                                s.sessionId.isNotBlank()) {
                                add(IncidentCategory.AUTHORIZATION_REVOCATION, MonitoredComponentId.CONFIRMATION_GATE,
                                    s.sessionId, IncidentSeverity.INFO, "Authorization revoked", SerialStage.AUTHORIZATION, now)
                            }
                            if (s.uncertainInFlightOperationId != null &&
                                old?.uncertainInFlightOperationId != s.uncertainInFlightOperationId) {
                                add(IncidentCategory.INVALID_OR_STALE_SESSION, MonitoredComponentId.CENTRAL_SESSION_CONTROLLER,
                                    s.sessionId, IncidentSeverity.ERROR, "Invalid session", null, now)
                            }
                            previous = s
                        }
                    }
                })
            }
        }
    }

    suspend fun shutdown() {
        withContext(NonCancellable) {
            val owner = mutex.withLock {
                if (closed) false else { closed = true; generation++; true }
            }
            if (owner) {
                try { scope.coroutineContext[Job]?.cancelAndJoin() }
                finally { shutdownComplete.complete(Unit) }
            } else shutdownComplete.await()
        }
    }
}
