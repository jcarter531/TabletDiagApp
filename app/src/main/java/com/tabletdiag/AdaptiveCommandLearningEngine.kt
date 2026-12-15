package com.tabletdiag

import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Discovery never grants authorization or executes newly learned syntax. */
class AdaptiveCommandLearningEngine(
    private val discovery: CommandDiscoveryEngine = CommandDiscoveryEngine()
) {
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
}
