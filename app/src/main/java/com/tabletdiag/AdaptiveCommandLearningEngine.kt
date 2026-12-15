package com.tabletdiag

import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

/** Discovery never grants authorization or executes newly learned syntax. */
class AdaptiveCommandLearningEngine(
    private val discovery: CommandDiscoveryEngine = CommandDiscoveryEngine()
) {
    private var clock: () -> Long = System::currentTimeMillis
    private var maxTemplates: Int = 128
    constructor(discovery: CommandDiscoveryEngine = CommandDiscoveryEngine(), clock: () -> Long, maxTemplates: Int = 128) : this(discovery) {
        require(maxTemplates in 1..1024)
        this.clock = clock
        this.maxTemplates = maxTemplates
        publish()
    }
    data class LearnedCommand(
        val definition: DiscoveredCommand,
        val evidence: IntelligenceEvidence
    ) {
        val automaticallyExecutable: Boolean get() = false
    }
    private val running = AtomicBoolean(false)

    /** Parse only explicit usage records. Parameter types come from the existing parser.
     * All learned definitions remain UNKNOWN regardless of the device's claims. */
    fun learn(response: ByteArray, session: UUID, transport: DiscoveryTransport,
        now: Instant = Instant.now()): List<LearnedCommand> {
        require(response.size <= 65536)
        if (response.isEmpty()) return emptyList()
        // Reject binary and control sequences rather than interpreting them as commands.
        if (response.any { val n = it.toInt() and 255; n !in 32..126 && n !in setOf(9,10,13) })
            return emptyList()
        val digest = MessageDigest.getInstance("SHA-256").digest(response)
            .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
        val evidence = IntelligenceEvidence(IntelligenceEvidenceTier.ObservedResponse,
            "Explicit device usage listing",now,session,responseSha256=digest)
        return discovery.parseUsage(response.toString(Charsets.US_ASCII),session,transport,now)
            .distinctBy { it.syntax }.take(512).map { command ->
                LearnedCommand(command.copy(effect=CommandEffect.UNKNOWN,
                    evidence=command.evidence.map { it.copy(responseDigest=digest) }),evidence)
            }
    }

    /** Native discovery delegates policy, deadline and authorization checks to the existing
     * discovery engine. Adapter must enforce the actual I/O boundary and current target.
     * No serial/BLE adapter is accepted by this path. */
    fun discoverNative(adapter: CommandDiscoveryEngine.ReadOnlyTransport,
        commands: List<DiscoveredCommand>, session: UUID,
        currentSession: () -> UUID?, limits: DiscoveryLimits = DiscoveryLimits(),
        cancelled: () -> Boolean = { false }): List<LearnedCommand> {
        require(adapter.transport in setOf(DiscoveryTransport.ADB,DiscoveryTransport.FASTBOOT))
        require(commands.size <= 512)
        check(running.compareAndSet(false,true)) { "Learning already running" }
        try {
            val stop = { cancelled() || currentSession() != session || !adapter.connected() || !adapter.authorized() }
            if (stop()) return emptyList()
            val approved = commands.filter { c ->
                c.effect == CommandEffect.READ && c.parameters.isEmpty() &&
                    c.transport == adapter.transport && when(adapter.transport) {
                    DiscoveryTransport.ADB -> c.syntax == "getprop" && SecurityPolicy.adbAllowed(c.syntax)
                    DiscoveryTransport.FASTBOOT -> c.syntax in setOf("getvar product","getvar:product") &&
                        SecurityPolicy.fastbootAllowed("getvar:product")
                    else -> false
                }
            }.distinctBy { if (adapter.transport == DiscoveryTransport.FASTBOOT) "getvar:product" else it.syntax }
            val results = discovery.probe(adapter,approved,limits,stop)
            if (stop()) return emptyList()
            return results.filter { it.completed }.flatMap { learn(it.response,session,adapter.transport) }
                .distinctBy { it.definition.syntax }.take(512)
        } finally { running.set(false) }
    }

    /** Serial discovery accepts only individually confirmed existing usage queries.
     * The coordinator owns the manager; its executeRequest path enforces WriteGate,
     * Confirmation and BluetoothAuthorization. Unknown/write commands never enter it. */
    fun discoverSerial(coordinator: StudioBox25Coordinator,
        binding: StudioBox25Coordinator.LiveBinding, target: CommandTargetBinding,
        currentTarget: () -> CommandTargetBinding?,
        probes: List<CommandDiscoveryEngine.SerialProbe>, lineEnding: CommandLineEnding,
        limits: DiscoveryLimits = DiscoveryLimits(),
        cancelled: () -> Boolean = { false }): List<LearnedCommand> {
        require(probes.size <= 512)
        require(target.connectionSession == binding.scope.sessionId)
        require(target.transport == when(binding.transport) {
            StudioBox25Coordinator.Transport.USB_SERIAL -> DiscoveryTransport.USB_SERIAL
            StudioBox25Coordinator.Transport.BLE -> DiscoveryTransport.BLE_UART
            else -> throw IllegalArgumentException("Serial transport required")
        })
        check(running.compareAndSet(false,true)) { "Learning already running" }
        try {
            val stop = { cancelled() || !coordinator.currentBinding(binding) || currentTarget() != target ||
                coordinator.state().authorization != StudioBox25Coordinator.Authorization.EXTERNAL_GATE_ARMED }
            if (stop()) return emptyList()
            val approved = probes.filter { p ->
                val c = p.command
                c.transport == target.transport && c.effect == CommandEffect.READ &&
                    c.parameters.isEmpty() && c.syntax in setOf("help","?","custom ?")
            }.distinctBy { it.command.syntax }
            val results = discovery.probeSerial(coordinator.serialManager(binding),target,
                { if (stop()) null else target },approved,lineEnding,limits,stop)
            if (stop()) return emptyList()
            return results.filter { r ->
                r.exchange.txSucceeded && !r.exchange.deliveryUncertain &&
                    r.exchange.end in setOf(SerialConsoleManager.ResponseEnd.IDLE,SerialConsoleManager.ResponseEnd.DELIMITER)
            }.flatMap { learn(it.exchange.rx,target.connectionSession,target.transport) }
                .distinctBy { it.definition.syntax }.take(512)
        } finally { running.set(false) }
    }

    private val learningMutex = kotlinx.coroutines.sync.Mutex()
    private val templates = LinkedHashMap<String, LearnedCommandTemplate>()
    private val usedExecutions = HashSet<String>()
    private var active: CentralSessionSnapshot? = null
    private var latestLifecycle: CentralSessionSnapshot? = null
    private var authorizationEpoch = 0L
    private var sequence = 0L
    private val mutableSnapshot = kotlinx.coroutines.flow.MutableStateFlow(
        CommandLearningSnapshot(emptyList(),0,0,0,null,null,clock()))
    val snapshot: kotlinx.coroutines.flow.StateFlow<CommandLearningSnapshot> = mutableSnapshot.asStateFlow()

    private fun publish() {
        val list=templates.values.toList()
        val verified=list.count { it.verificationState==CommandVerificationState.SESSION_REVALIDATED }
        val rejected=list.count { it.verificationState==CommandVerificationState.REJECTED_AMBIGUOUS }
        mutableSnapshot.value=CommandLearningSnapshot(list,verified,list.size-verified-rejected,
            rejected,active?.sessionId,active?.generation,clock())
    }
    private fun transition(t: LearnedCommandTemplate,state: CommandVerificationState,
        session: CentralSessionSnapshot?=null)=LearnedCommandTemplate(
        t.templateId,t.commandToken,t.syntaxPattern,t.parameters,t.semantics,t.riskTier,state,
        t.compatibleHardwareFamilies,t.compatibleFirmwareVersions,t.expectedResponsePattern,
        t.evidenceSourceSummary,true,true,session?.sessionId,session?.generation,t.learnedEpochMs)

    private fun demote() {
        templates.entries.forEach { entry ->
            if(entry.value.verificationState==CommandVerificationState.SESSION_REVALIDATED)
                entry.setValue(transition(entry.value,CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED))
        }
        authorizationEpoch++
        usedExecutions.clear()
    }

    /** Only authoritative central lifecycle events belong here. */
    suspend fun onSessionTransition(session: CentralSessionSnapshot): Boolean = learningMutex.withLock {
        val old=latestLifecycle
        if(session.generation<0 || (old!=null && (session.generation<old.generation ||
            (session.generation==old.generation && (session.sessionId!=old.sessionId ||
                session.targetDeviceId!=old.targetDeviceId ||
                session.lastUpdatedEpochMs<old.lastUpdatedEpochMs ||
                (old.connectionState in setOf(CentralConnectionState.DISCONNECTED,CentralConnectionState.FAULTED,
                    CentralConnectionState.DISCONNECTING) && session.connectionState==CentralConnectionState.CONNECTED)))))) return@withLock false
        val connected=session.connectionState==CentralConnectionState.CONNECTED && session.sessionId.isNotBlank()
        if(!connected || old==null || old.generation!=session.generation ||
            old.transportType!=session.transportType || old.authorizationState!=session.authorizationState ||
            session.authorizationState!=CentralAuthorizationState.ARMED ||
            session.uncertainInFlightOperationId!=null) demote()
        latestLifecycle=session
        active=if(connected) session else null
        publish()
        true
    }

    suspend fun currentAuthorizationEpoch(): Long = learningMutex.withLock { authorizationEpoch }

    private fun labels(values:Set<String>):Set<String> = values.asSequence()
        .filter { it.isNotBlank() && it.length<=128 && it.none { c->c.isISOControl() } }.take(32).toSet()

    private val tokenPattern=Regex("[A-Za-z*][A-Za-z0-9_:+*.-]{0,62}\\??")
    private fun semantics(token:String):CommandSemantics=when(token.uppercase(Locale.ROOT)) {
        "HELP","HELP?","INFO?","VERSION?","STATUS?","*IDN?"->CommandSemantics.READ_ONLY_QUERY
        "DIAG?","HEALTH?"->CommandSemantics.DIAGNOSTIC_INSPECTION
        "SET","CONFIG"->CommandSemantics.STATE_MUTATING_CONFIG
        "SAVE","WRITE","FLASH"->CommandSemantics.NON_VOLATILE_WRITE
        "ERASE","RESET","FORMAT","RESTORE"->CommandSemantics.DESTRUCTIVE_RECOVERY
        else->CommandSemantics.AMBIGUOUS_UNCLASSIFIED
    }
    private fun risk(s:CommandSemantics):OperationRiskTier=when(s) {
        CommandSemantics.READ_ONLY_QUERY,CommandSemantics.DIAGNOSTIC_INSPECTION->OperationRiskTier.READ_ONLY
        CommandSemantics.STATE_MUTATING_CONFIG->OperationRiskTier.STATE_MUTATING
        CommandSemantics.NON_VOLATILE_WRITE->OperationRiskTier.NON_VOLATILE_WRITE
        else->OperationRiskTier.DESTRUCTIVE_RECOVERY
    }
    private fun addTemplate(raw:String,documented:Boolean,families:Set<String>,versions:Set<String>):LearnedCommandTemplate {
        val valid=raw.length<=64 && tokenPattern.matches(raw)
        val s=if(valid) semantics(raw) else CommandSemantics.AMBIGUOUS_UNCLASSIFIED
        val token=if(valid) raw else "[rejected]"
        val state=when {
            s==CommandSemantics.AMBIGUOUS_UNCLASSIFIED->CommandVerificationState.REJECTED_AMBIGUOUS
            documented->CommandVerificationState.DOC_OR_HELP_PARSED
            else->CommandVerificationState.UNVERIFIED_GUESS
        }
        val t=LearnedCommandTemplate("learned-${++sequence}",token,token,emptyList(),s,risk(s),state,
            labels(families),labels(versions),"Independent backend response validation required",
            if(documented) "Caller-attested help or documentation" else "Unverified candidate",
            true,true,null,null,clock())
        templates[t.templateId]=t
        while(templates.size>maxTemplates) templates.remove(templates.keys.first())
        return t
    }

    /** Passive bounded listing parser: one literal command per line, optional tab
     * description. Unknown syntax is rejected; provenance must be established upstream.
     */
    suspend fun parseHelpOrDocumentation(output:String,trustedSource:Boolean,
        compatibleHardwareFamilies:Set<String> = emptySet(),
        compatibleFirmwareVersions:Set<String> = emptySet()):List<LearnedCommandTemplate> = learningMutex.withLock {
        if(output.length>32768) return@withLock emptyList()
        val result=output.lineSequence().take(128).map { line ->
            addTemplate(line.substringBefore('\t'),trustedSource,compatibleHardwareFamilies,compatibleFirmwareVersions)
        }.toList()
        publish()
        java.util.Collections.unmodifiableList(ArrayList(result))
    }

    suspend fun recordGuess(command:String):LearnedCommandTemplate = learningMutex.withLock {
        addTemplate(command,false,emptySet(),emptySet()).also { publish() }
    }

    private fun payloadDigest(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }

    /** Trusted guarded backend only. Hashes bind actual bytes, not producer identity.
     * No execution is initiated here. Only exact literal payloads are supported.
     */
    suspend fun recordExecutionEvidence(evidence:CommandExecutionEvidence,
        transmittedPayload:ByteArray,responseBytes:ByteArray,
        revalidateCurrentSession:Boolean=true):Boolean = learningMutex.withLock {
        val s=active ?: return@withLock false
        val t=templates[evidence.templateId] ?: return@withLock false
        if(t.verificationState !in setOf(CommandVerificationState.DOC_OR_HELP_PARSED,
            CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED,CommandVerificationState.SESSION_REVALIDATED) ||
            s.authorizationState!=CentralAuthorizationState.ARMED || s.uncertainInFlightOperationId!=null ||
            evidence.sessionId!=s.sessionId || evidence.generation!=s.generation ||
            evidence.targetDeviceId.isBlank() || evidence.targetDeviceId!=s.targetDeviceId ||
            evidence.authorizationEpoch!=authorizationEpoch ||
            evidence.hardwareFamily !in t.compatibleHardwareFamilies ||
            evidence.firmwareVersion !in t.compatibleFirmwareVersions ||
            !evidence.responseStructureValidated || evidence.executionId.isBlank() ||
            evidence.executionId.length>128 || evidence.executionId in usedExecutions ||
            usedExecutions.size>=4096 || transmittedPayload.size !in 1..256 ||
            responseBytes.size !in 1..65536) return@withLock false
        val tx=transmittedPayload.copyOf()
        val rx=responseBytes.copyOf()
        if(!tx.contentEquals(t.commandToken.toByteArray(Charsets.UTF_8))) return@withLock false
        val hash=payloadDigest(tx)
        if(!hash.equals(evidence.authorizedPayloadSha256,ignoreCase=true) ||
            !hash.equals(evidence.transmittedPayloadSha256,ignoreCase=true) ||
            !payloadDigest(rx).equals(evidence.responseSha256,ignoreCase=true)) return@withLock false
        usedExecutions.add(evidence.executionId)
        templates[t.templateId]=if(revalidateCurrentSession)
            transition(t,CommandVerificationState.SESSION_REVALIDATED,s)
        else transition(t,CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED)
        publish()
        true
    }
}

/** Attestation supplied by an independently trusted guarded execution backend. */
data class CommandExecutionEvidence(
    val templateId:String,
    val sessionId:String,
    val generation:Long,
    val targetDeviceId:String,
    val hardwareFamily:String,
    val firmwareVersion:String,
    val authorizedPayloadSha256:String,
    val transmittedPayloadSha256:String,
    val responseSha256:String,
    val responseStructureValidated:Boolean,
    val authorizationEpoch:Long,
    val executionId:String
)
