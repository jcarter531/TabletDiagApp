package com.tabletdiag

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Deterministic metadata fixtures; no physical transport is invoked. */
class AdaptiveCommandLearningEngineTest {
    private val now=100000L
    private val doc=CommandVerificationState.DOC_OR_HELP_PARSED
    private val structural=CommandVerificationState.RESPONSE_STRUCTURE_VALIDATED
    private val verified=CommandVerificationState.SESSION_REVALIDATED
    private val rejected=CommandVerificationState.REJECTED_AMBIGUOUS
    private val tx="STATUS?".toByteArray()
    private val rx="status=1".toByteArray()
    private fun session(generation:Long=7,id:String="s")=CentralSessionSnapshot(
        sessionId=id,generation=generation,connectionState=CentralConnectionState.CONNECTED,
        authorizationState=CentralAuthorizationState.ARMED,targetDeviceId="target",
        transportType="USB_SERIAL",lastUpdatedEpochMs=now)
    private fun invalid(block:()->Unit) {
        try { block(); fail("Invalid model accepted") } catch(_:IllegalArgumentException) {}
    }
    private fun template(semantics:CommandSemantics=CommandSemantics.READ_ONLY_QUERY,
        risk:OperationRiskTier=OperationRiskTier.READ_ONLY,state:CommandVerificationState=doc,
        id:String?=null,generation:Long?=null)=LearnedCommandTemplate(
        "t","STATUS?","STATUS?",emptyList(),semantics,risk,state,setOf("family"),setOf("v1"),
        "status","fixture",lastValidatedSessionId=id,lastValidatedGeneration=generation,learnedEpochMs=now)
    private fun digest(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b)
        .joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
    private suspend fun engine()=AdaptiveCommandLearningEngine(clock={now}).also {
        assertTrue(it.onSessionTransition(session()))
    }
    private suspend fun documented(e:AdaptiveCommandLearningEngine)=
        e.parseHelpOrDocumentation("STATUS?",true,setOf("family"),setOf("v1")).single()
    private suspend fun proof(e:AdaptiveCommandLearningEngine,t:LearnedCommandTemplate)=
        CommandExecutionEvidence(t.templateId,"s",7,"target","family","v1",digest(tx),digest(tx),
            digest(rx),true,e.currentAuthorizationEpoch(),"execution-1")
    private suspend fun promote(e:AdaptiveCommandLearningEngine):CommandExecutionEvidence {
        val p=proof(e,documented(e))
        assertTrue(e.recordExecutionEvidence(p,tx,rx))
        return p
    }
    private fun assertDemoted(e:AdaptiveCommandLearningEngine) {
        val t=e.snapshot.value.templates.single()
        assertEquals(structural,t.verificationState)
        assertNull(t.lastValidatedSessionId)
        assertNull(t.lastValidatedGeneration)
        assertEquals(0,e.snapshot.value.sessionRevalidatedCount)
        assertTrue(t.requiresCurrentSessionRevalidation)
    }
    @Test fun ambiguousMinimumRisk() {
        invalid { template(semantics=CommandSemantics.AMBIGUOUS_UNCLASSIFIED) }
        assertEquals(OperationRiskTier.DESTRUCTIVE_RECOVERY,template(
            semantics=CommandSemantics.AMBIGUOUS_UNCLASSIFIED,risk=OperationRiskTier.DESTRUCTIVE_RECOVERY).riskTier)
    }
    @Test fun ambiguousCannotRevalidate() = invalid {
        template(CommandSemantics.AMBIGUOUS_UNCLASSIFIED,OperationRiskTier.DESTRUCTIVE_RECOVERY,verified,"s",7)
    }
    @Test fun guessCannotCarryValidation() = invalid {
        template(state=CommandVerificationState.UNVERIFIED_GUESS,id="s",generation=7)
    }
    @Test fun revalidationRequiresSession() {
        invalid { template(state=verified) }
        invalid { template(state=verified,id="",generation=7) }
        invalid { template(state=verified,id="s",generation=-1) }
    }
    @Test fun staleSnapshotRejected() {
        val t=template(state=verified,id="s",generation=7)
        invalid { CommandLearningSnapshot(listOf(t),1,0,0,"other",7,now) }
        invalid { CommandLearningSnapshot(listOf(t),1,0,0,"s",8,now) }
    }
    @Test fun countsMatchStates() {
        val t=template()
        invalid { CommandLearningSnapshot(listOf(t),1,0,0,"s",7,now) }
        assertEquals(1,CommandLearningSnapshot(listOf(t),0,1,0,"s",7,now).candidateOrDocCount)
    }
    @Test fun documentedLiteralTokens() = runBlocking {
        val e=engine()
        val list=e.parseHelpOrDocumentation("STATUS?\tStatus\nVERSION?",true,setOf("family"),setOf("v1"))
        assertEquals(listOf("STATUS?","VERSION?"),list.map { it.commandToken })
        assertTrue(list.all { it.verificationState==doc && it.requiresCurrentSessionRevalidation })
        assertEquals(2,e.snapshot.value.candidateOrDocCount)
    }
    @Test fun blankRejected() = runBlocking {
        val t=engine().parseHelpOrDocumentation("",true).single()
        assertEquals(rejected,t.verificationState)
        assertEquals(OperationRiskTier.DESTRUCTIVE_RECOVERY,t.riskTier)
    }
    @Test fun ambiguousRejected() = runBlocking {
        val t=engine().recordGuess("UNKNOWN?")
        assertEquals(rejected,t.verificationState)
        assertEquals(OperationRiskTier.DESTRUCTIVE_RECOVERY,t.riskTier)
    }
    @Test fun injectionRejected() = runBlocking {
        val e=engine()
        for(raw in listOf("STATUS?;RESET","STATUS? && RESET","STATUS? | RESET","STATUS?\u0000","STATUS? RESET")) {
            val t=e.recordGuess(raw)
            assertEquals(rejected,t.verificationState)
            assertEquals("[rejected]",t.commandToken)
        }
    }
    @Test fun unverifiedGuessCannotPromote() = runBlocking {
        val e=engine()
        val t=e.parseHelpOrDocumentation("STATUS?",false,setOf("family"),setOf("v1")).single()
        assertEquals(CommandVerificationState.UNVERIFIED_GUESS,t.verificationState)
        assertFalse(e.recordExecutionEvidence(proof(e,t),tx,rx))
    }
    @Test fun structureOnlyPromotion() = runBlocking {
        val e=engine()
        assertTrue(e.recordExecutionEvidence(proof(e,documented(e)),tx,rx,false))
        assertDemoted(e)
        assertTrue(e.snapshot.value.templates.single().responseStructureValidatedOnly)
    }
    @Test fun sessionPromotion() = runBlocking {
        val e=engine(); promote(e)
        val t=e.snapshot.value.templates.single()
        assertEquals(verified,t.verificationState)
        assertEquals("s",t.lastValidatedSessionId)
        assertEquals(7L,t.lastValidatedGeneration)
        assertTrue(t.responseStructureValidatedOnly)
        assertTrue(t.requiresCurrentSessionRevalidation)
    }
    @Test fun wrongSessionOrGeneration() = runBlocking {
        val e=engine(); val p=proof(e,documented(e))
        assertFalse(e.recordExecutionEvidence(p.copy(sessionId="other"),tx,rx))
        assertFalse(e.recordExecutionEvidence(p.copy(generation=6),tx,rx))
        assertFalse(e.recordExecutionEvidence(p.copy(targetDeviceId="other"),tx,rx))
    }
    @Test fun wrongEpoch() = runBlocking {
        val e=engine(); val p=proof(e,documented(e))
        assertFalse(e.recordExecutionEvidence(p.copy(authorizationEpoch=p.authorizationEpoch+1),tx,rx))
    }
    @Test fun incompatibleHardwareFirmware() = runBlocking {
        val e=engine(); val p=proof(e,documented(e))
        assertFalse(e.recordExecutionEvidence(p.copy(hardwareFamily="other"),tx,rx))
        assertFalse(e.recordExecutionEvidence(p.copy(firmwareVersion="v2"),tx,rx))
    }
    @Test fun payloadHashesAndLiteralMatch() = runBlocking {
        val e=engine(); val p=proof(e,documented(e))
        assertFalse(e.recordExecutionEvidence(p.copy(authorizedPayloadSha256="0".repeat(64)),tx,rx))
        assertFalse(e.recordExecutionEvidence(p.copy(transmittedPayloadSha256="0".repeat(64)),tx,rx))
        val other="INFO?".toByteArray()
        assertFalse(e.recordExecutionEvidence(p.copy(authorizedPayloadSha256=digest(other),
            transmittedPayloadSha256=digest(other)),other,rx))
    }
    @Test fun responseEvidenceRequired() = runBlocking {
        val e=engine(); val p=proof(e,documented(e))
        assertFalse(e.recordExecutionEvidence(p.copy(responseStructureValidated=false),tx,rx))
        assertFalse(e.recordExecutionEvidence(p.copy(responseSha256="0".repeat(64)),tx,rx))
        assertFalse(e.recordExecutionEvidence(p,tx,ByteArray(0)))
    }
    @Test fun replayRejected() = runBlocking {
        val e=engine(); val p=promote(e)
        assertFalse(e.recordExecutionEvidence(p,tx,rx))
    }
    @Test fun disconnectDemotes() = runBlocking {
        val e=engine(); val p=promote(e)
        assertTrue(e.onSessionTransition(session().copy(connectionState=CentralConnectionState.DISCONNECTED)))
        assertDemoted(e)
        assertNull(e.snapshot.value.activeSessionId)
        assertFalse(e.recordExecutionEvidence(p,tx,rx))
    }
    @Test fun disarmRearmInvalidatesEpoch() = runBlocking {
        val e=engine(); val p=promote(e)
        assertTrue(e.onSessionTransition(session().copy(authorizationState=CentralAuthorizationState.DISARMED)))
        assertDemoted(e)
        assertFalse(e.recordExecutionEvidence(p,tx,rx))
        assertTrue(e.onSessionTransition(session()))
        assertNotEquals(p.authorizationEpoch,e.currentAuthorizationEpoch())
        assertFalse(e.recordExecutionEvidence(p,tx,rx))
        assertTrue(e.recordExecutionEvidence(p.copy(authorizationEpoch=e.currentAuthorizationEpoch(),
            executionId="execution-2"),tx,rx))
    }
    @Test fun generationChangeDemotes() = runBlocking {
        val e=engine(); val p=promote(e)
        assertTrue(e.onSessionTransition(session(8,"new")))
        assertDemoted(e)
        assertFalse(e.recordExecutionEvidence(p,tx,rx))
        assertFalse(e.onSessionTransition(session()))
    }
    @Test fun boundedStorageAndDefensiveCopies() = runBlocking {
        val e=AdaptiveCommandLearningEngine(clock={now},maxTemplates=2)
        val families=mutableSetOf("family")
        val first=e.parseHelpOrDocumentation("STATUS?",true,families,setOf("v1")).single()
        families.clear()
        assertEquals(setOf("family"),first.compatibleHardwareFamilies)
        val old=e.snapshot.value
        e.recordGuess("HELP"); e.recordGuess("VERSION?")
        assertEquals(2,e.snapshot.value.templates.size)
        assertFalse(e.snapshot.value.templates.any { it.templateId==first.templateId })
        assertEquals(1,old.templates.size)
    }
    @Test fun legacyConstructorAndLearnRemainAvailable() {
        val e=AdaptiveCommandLearningEngine(CommandDiscoveryEngine())
        assertTrue(e.learn(ByteArray(0),UUID(0,1),DiscoveryTransport.ADB,Instant.EPOCH).isEmpty())
        assertTrue(AdaptiveCommandLearningEngine().snapshot.value.templates.isEmpty())
    }
    @Test fun passiveNewPathHasNoTransportCalls() {
        val file=java.io.File("src/main/java/com/tabletdiag/AdaptiveCommandLearningEngine.kt")
        val source=(if(file.isFile) file else java.io.File("app/src/main/java/com/tabletdiag/AdaptiveCommandLearningEngine.kt")).readText()
        val passive=source.substringAfter("private val learningMutex")
        assertTrue(passive.contains("recordExecutionEvidence"))
        for(call in listOf("discovery.probe(","discovery.probeSerial(","executeRequest(","bulkTransfer(",
            "controlTransfer(","writeCharacteristic(","WriteGate.","sendCommand(")) assertFalse(call,passive.contains(call))
    }
}
