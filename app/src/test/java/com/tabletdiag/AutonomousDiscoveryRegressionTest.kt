package com.tabletdiag

import org.junit.Test
import org.junit.After
import org.junit.Assert.*
import java.io.File
import java.time.Instant
import java.util.UUID

/** JVM software fixtures and static source contracts only; no physical hardware certification. */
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
    private fun source(name: String): String {
        val relative = "src/main/java/com/tabletdiag/" + name
        return listOf(File(relative),File("app",relative)).first { it.isFile }.readText()
    }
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
    @Test fun missingVerifierSourceContract() { assertTrue(source("StudioBox26Coordinator.kt").contains("verifier == null")) }
    @Test fun actualExchangeSourceContract() { assertTrue(source("StudioBox26Coordinator.kt").contains("val result = confirmedSerialRequest")) }
    @Test fun boundedProbeSourceContract() { assertTrue(source("StudioBox26Coordinator.kt").contains("command.syntax in setOf(\"help\",\"?\",\"custom ?\")")) }
    @Test fun registrySourceContract() { assertTrue(source("StudioBox26Coordinator.kt").contains("registry.register(item.selection,item.template)")) }
    @Test fun workspaceConfirmationSourceContract() { assertTrue(source("IntelligenceWorkspaceScreen.kt").contains("coordinator.prepareOperationConfirmation")) }
    @Test fun workspaceExecutionSourceContract() { assertTrue(source("IntelligenceWorkspaceScreen.kt").contains("coordinator.requestOperationExecution")) }
    @Test fun workspaceDecodedRenderSourceContract() { val s=source("IntelligenceWorkspaceScreen.kt"); assertTrue(s.contains("response = observation?.decoded")); assertTrue(s.contains("DynamicDeviceControlInterface.Render")) }
}
