package com.tabletdiag

import org.junit.Test
import org.junit.After
import org.junit.Assert.*
import java.io.File
import java.time.Instant
import java.util.UUID

/** JVM behavioral fixtures only; no physical hardware certification. */
class AutonomousDiscoveryRegressionTest {
    private val root = java.nio.file.Files.createTempDirectory("intelligence-fixture").toFile()
    private val db = DeviceIntelligenceDatabase(root)
    private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val session = UUID.randomUUID()
    private val digest = "a".repeat(64)
    private val identity = DeviceIdentity.usb(1,2,"fixture",null,false,session)
    private val ev = IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,"JVM fixture",now,session,digest,responseSha256=digest)
    private val op = IntelligenceOperation(IntelligenceControlSpec("read","Read","Fixture",IntelligenceControlKind.BUTTON,IntelligenceEffect.READ_ONLY),IntelligenceTransport.USB_SERIAL,listOf(ev),digest,false)
    private val record = DeviceIntelligenceRecord(identity.folderName,digest,HardwareIntelligenceProfile(null,null,IntelligenceTarget(identity.folderName,"fixture",null,IntelligenceConfidence.Candidate),1,2),listOf(op),now)
    private val action = PayloadAction.serial("help".toByteArray())
    @After fun cleanup() { WriteGate.disarm(); root.deleteRecursively() }
    @Test fun unknownEffectBlocked() { assertFalse(op.copy(control=op.control.copy(effect=IntelligenceEffect.UNKNOWN)).hasExecutionEvidence) }
    @Test fun historicalEvidenceBlocked() { assertFalse(op.copy(needsRevalidation=true).hasExecutionEvidence) }
    @Test fun observedEvidenceBlocked() { assertFalse(op.copy(evidence=listOf(ev.copy(tier=IntelligenceEvidenceTier.ObservedResponse))).hasExecutionEvidence) }
    @Test fun verifiedEvidenceReady() { assertTrue(op.hasExecutionEvidence) }
    @Test fun registryIdRequired() { assertFalse(DynamicDeviceControlInterface.controls(record,emptySet()).single().available) }
    @Test fun verifiedControlAvailable() { assertTrue(DynamicDeviceControlInterface.controls(record,setOf("read")).single().available) }
    @Test fun unknownControlUnavailable() { assertFalse(DynamicDeviceControlInterface.controls(record.copy(operations=listOf(op.copy(control=op.control.copy(effect=IntelligenceEffect.UNKNOWN)))),setOf("read")).single().available) }
    @Test fun staleControlUnavailable() { assertFalse(DynamicDeviceControlInterface.controls(record.copy(operations=listOf(op.copy(needsRevalidation=true))),setOf("read")).single().available) }
    @Test fun changedFirmware() { assertFalse(record.forFirmware("b".repeat(64),now).operations.single().hasExecutionEvidence) }
    @Test fun missingFirmware() { assertFalse(record.forFirmware(null,now).operations.single().hasExecutionEvidence) }
    @Test fun sameFirmware() { assertTrue(record.forFirmware(digest,now).operations.single().hasExecutionEvidence) }
    @Test fun restartRequiresRevalidation() { db.save(identity,DeviceIntelligenceDatabase.Snapshot(record,"1")); assertTrue(DeviceIntelligenceDatabase(root).load(identity)!!.record.operations.single().needsRevalidation) }
    @Test fun missingProfile() { assertNull(db.load(identity)) }
    @Test fun firmwareReconcile() { db.save(identity,DeviceIntelligenceDatabase.Snapshot(record,"1")); assertTrue(db.reconcile(identity,"2","b".repeat(64))!!.record.operations.single().needsRevalidation) }
    @Test fun emptyLearning() { assertTrue(AdaptiveCommandLearningEngine().learn(byteArrayOf(),session,DiscoveryTransport.USB_SERIAL).isEmpty()) }
    @Test fun binaryLearningRejected() { assertTrue(AdaptiveCommandLearningEngine().learn(byteArrayOf(0,1),session,DiscoveryTransport.USB_SERIAL).isEmpty()) }
    @Test fun oversizedLearningRejected() { assertTrue(runCatching { AdaptiveCommandLearningEngine().learn(ByteArray(65537),session,DiscoveryTransport.USB_SERIAL) }.isFailure) }
    @Test fun learningNeverExecutable() { assertTrue(AdaptiveCommandLearningEngine().learn("Usage: help\n".toByteArray(),session,DiscoveryTransport.USB_SERIAL).all { !it.automaticallyExecutable && it.definition.effect == CommandEffect.UNKNOWN }) }
    @Test fun decodedField() { assertEquals("21",AutomaticResponseDecoder().decode("Temp: 21 C".toByteArray()).record.fields.single().value) }
    @Test fun decodedUnit() { assertEquals("C",AutomaticResponseDecoder().decode("Temp: 21 C".toByteArray()).record.fields.single().unit) }
    @Test fun sensitiveSuppressed() { assertTrue(AutomaticResponseDecoder().decode("token: abc".toByteArray()).rawViewSuppressed) }
    @Test fun binaryUnknown() { assertEquals(AutomaticResponseDecoder.Format.UNKNOWN,AutomaticResponseDecoder().decode(byteArrayOf(0)).format) }
    @Test fun truncatedNotRecognized() { assertNotEquals(IntelligenceDecodeState.Recognized,AutomaticResponseDecoder().decode("Temp: 21".toByteArray(),truncated=true).record.state) }
    @Test fun emptyResponseNotSuccess() { assertEquals(IntelligenceDecodeState.Unknown,AutomaticResponseDecoder().decode(byteArrayOf()).record.state) }
    @Test fun missingToken() { WriteGate.arm("fixture"); assertFalse(Confirmation.consume("missing","fixture",action)) }
    @Test fun singleUse() { WriteGate.arm("fixture"); val t=Confirmation.issue("fixture",action); assertTrue(Confirmation.consume(t,"fixture",action)); assertFalse(Confirmation.consume(t,"fixture",action)) }
    @Test fun wrongPayload() { WriteGate.arm("fixture"); val t=Confirmation.issue("fixture",action); assertFalse(Confirmation.consume(t,"fixture",PayloadAction.serial(byteArrayOf(1)))) }
    @Test fun wrongTarget() { WriteGate.arm("fixture"); val t=Confirmation.issue("fixture",action); assertFalse(Confirmation.consume(t,"other",action)) }
    @Test fun disconnectRevokes() { WriteGate.arm("fixture"); val t=Confirmation.issue("fixture",action); WriteGate.disarm(); assertFalse(Confirmation.consume(t,"fixture",action)) }
    @Test fun rearmRevokes() { WriteGate.arm("fixture"); val t=Confirmation.issue("fixture",action); WriteGate.arm("fixture"); assertFalse(Confirmation.consume(t,"fixture",action)) }
    @Test fun unarmedIssueRejected() { assertTrue(runCatching { Confirmation.issue("fixture",action) }.isFailure) }
    @Test fun lineEndingChangesAction() { assertNotEquals(action,PayloadAction.serial("help\r\n".toByteArray())) }
    @Test fun outcomesDistinct() { assertEquals(3,StudioBox26Coordinator.HardwareVerificationResult.values().toSet().size) }
    private inner class Fixture : GuardedTransportSession {
        override val sessionId = session
        override val protocol = DiscoveryTransport.USB_SERIAL
        private val bluetooth = BluetoothAuthorization()
        private val engine = SerialBleConnectionEngine(bluetooth)
        private val core = GuardedSerialTransportCore(engine, bluetooth)
        private val generation = engine.detectUsbSerial("fixture")
        private var active = true
        private val listeners = mutableListOf<() -> Unit>()
        private val framing = SerialBleConnectionEngine.Framing(115200,8,SerialBleConnectionEngine.Parity.NONE,1)
        var writes = 0
        var reply = "Usage: help\n".toByteArray()
        var decoded: AutomaticResponseDecoder.Result? = null
        private val adapter = SerialByteExchangeAdapter { _, _ -> writes++; reply.copyOf() }
        init {
            check(engine.permission(generation))
            check(engine.connecting(generation))
            check(engine.markUsbSerialTransportReady(generation))
            WriteGate.arm("fixture")
        }
        override fun activeDeviceIdentity() = identity.takeIf { active }
        override fun isSessionActive() = active
        override fun activePortFraming() = framing.takeIf { active }
        override fun candidateFraming(): SerialFramingCandidate? = null
        override fun activeIntelligenceProfile() = record.hardware.copy(
            framing=IntelligenceFraming(framing,IntelligenceConfidence.Verified,listOf(ev),emptyList())
        ).takeIf { active }
        override fun isAuthorized(expectedIdentity: String) =
            expectedIdentity == "fixture" && WriteGate.allowed(expectedIdentity,active)
        override fun confirmedSerialRequest(expectedIdentity: String,payload: ByteArray,token: String,
            timeoutMillis: Long,maxRxBytes: Int,usageQuery: Boolean,sensitivePayload: Boolean,
            cancelled: () -> Boolean,observed: (SerialConsoleManager.IntelligenceObservation) -> Unit
        ): SerialConsoleManager.ExchangeResult {
            check(!cancelled() && isAuthorized(expectedIdentity))
            val rx = core.exchangeUsb(generation,expectedIdentity,
                GuardedSerialTransportCore.AppliedFraming(framing,null),payload,token,
                System.nanoTime()+timeoutMillis*1_000_000L,{ active && !cancelled() },adapter)
            check(rx.size <= maxRxBytes)
            val result = AutomaticResponseDecoder().decode(rx,sensitivePayload=sensitivePayload)
            decoded = result
            observed(SerialConsoleManager.IntelligenceObservation(result,emptyList()))
            return SerialConsoleManager.ExchangeResult(payload.size,rx,true,SerialConsoleManager.ResponseEnd.IDLE,false)
        }
        override fun addRevocationListener(listener: () -> Unit): AutoCloseable {
            listeners.add(listener)
            return AutoCloseable { listeners.remove(listener) }
        }
        override fun revoke() {
            active=false
            core.disconnect(generation)
            listeners.toList().forEach { it() }
        }
        override fun close() = revoke()
    }
    private fun exchange(f: Fixture, token: String, bytes: ByteArray = "help".toByteArray()) =
        f.confirmedSerialRequest("fixture",bytes,token,1000,65536,false,false,{false}) {}
    @Test fun guardedExchangeReturnsActualAdapterBytes() {
        Fixture().use { f ->
            val result=exchange(f,Confirmation.issue("fixture",action))
            assertArrayEquals(f.reply,result.rx)
            assertEquals(1,f.writes)
            assertNotNull(ProtocolResponseValidator().validate("help",result.rx,f.protocol))
        }
    }
    @Test fun guardedExchangeRejectsReplay() {
        Fixture().use { f ->
            val token=Confirmation.issue("fixture",action)
            exchange(f,token)
            assertTrue(runCatching { exchange(f,token) }.isFailure)
            assertEquals(1,f.writes)
        }
    }
    @Test fun guardedExchangeRejectsWrongPayload() {
        Fixture().use { f ->
            assertTrue(runCatching { exchange(f,Confirmation.issue("fixture",action),byteArrayOf(1)) }.isFailure)
            assertEquals(0,f.writes)
        }
    }
    @Test fun registryWithoutRecordHasNoOperations() {
        Fixture().use { f ->
            val registry=VerifiedOperationRegistry({f}) { null }
            assertTrue(registry.executableIds().isEmpty())
        }
    }
    @Test fun coordinatorCannotConfirmUnknownOperation() {
        Fixture().use { f ->
            StudioBox26Coordinator({f},root).use { c ->
                assertTrue(runCatching { c.prepareOperationConfirmation("unknown") }.isFailure)
                assertEquals(0,f.writes)
            }
        }
    }
    @Test fun coordinatorCannotExecuteWithoutPendingConfirmation() {
        Fixture().use { f ->
            StudioBox26Coordinator({f},root).use { c ->
                assertTrue(runCatching { c.requestOperationExecution("read",confirmationToken="missing") {} }.isFailure)
                assertEquals(0,f.writes)
            }
        }
    }
    @Test fun guardedResponseUsesProductionDecoder() {
        Fixture().use { f ->
            f.reply="Temp: 21 C".toByteArray()
            exchange(f,Confirmation.issue("fixture",action))
            assertEquals("21",f.decoded!!.record.fields.single().value)
        }
    }
    @Test fun disconnectedSessionClearsCoordinatorAvailability() {
        Fixture().use { f ->
            StudioBox26Coordinator({f},root).use { c ->
                c.refresh()
                f.revoke()
                assertNull(c.refresh())
                assertTrue(c.executableOperationIds().isEmpty())
                assertNull(f.activeIntelligenceProfile())
            }
        }
    }
    @Test fun historicalDatabaseDoesNotAuthorizeCoordinator() {
        db.save(identity,DeviceIntelligenceDatabase.Snapshot(record,"1"))
        Fixture().use { f ->
            StudioBox26Coordinator({f},root).use { c ->
                assertTrue(c.refresh()!!.record.operations.single().needsRevalidation)
                assertTrue(c.executableOperationIds().isEmpty())
                assertEquals(0,f.writes)
            }
        }
    }
}
