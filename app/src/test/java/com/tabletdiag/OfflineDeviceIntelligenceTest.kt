package com.tabletdiag

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class OfflineDeviceIntelligenceTest {
    @get:Rule val temp=TemporaryFolder()
    private val now=100000L
    private val rx="status=1".toByteArray()
    private val valid=IntelligenceIntegrityStatus.VALID_VERIFIED
    private val bad=IntelligenceIntegrityStatus.QUARANTINED_CHECKSUM_MISMATCH
    private val future=IntelligenceIntegrityStatus.REJECTED_SCHEMA_UNSUPPORTED
    private val migrated=IntelligenceIntegrityStatus.MIGRATED_LEGACY
    private fun db()=DeviceIntelligenceDatabase(temp.root)
    private fun file()=File(temp.root,"Offline_Intelligence_v3.json")
    private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun record(id:String="private-id",schema:Int=3,revalidate:Boolean=true,
        commands:Set<String> = linkedSetOf("a","b"), checksum:String?=null,
        adapter:String?="private-adapter",family:String?="family",
        errors:List<String> = listOf("private error")):DeviceFingerprintRecord {
        fun build(h:String)=DeviceFingerprintRecord(id,schema,"10C4:EA60",adapter,family,"v1","ASCII",
            "115200 8N1","115200 8N1",commands,setOf("private capability"),errors,
            listOf("private recovery"),"private provenance",listOf("private limitation"),h,now,revalidate)
        return build(checksum ?: build("").computeCanonicalSha256())
    }
    private fun invalid(block:()->Unit) {
        try { block(); fail("Expected rejection") } catch(_:IllegalArgumentException) {}
    }
    private suspend fun invalidSuspend(block:suspend ()->Unit) {
        try { block(); fail("Expected rejection") } catch(_:IllegalArgumentException) {}
    }
    private fun session()=CentralSessionSnapshot(sessionId="s",generation=7,
        connectionState=CentralConnectionState.CONNECTED,authorizationState=CentralAuthorizationState.ARMED,
        targetDeviceId="target",transportType="USB_SERIAL",lastUpdatedEpochMs=now)
    private fun evidence()=DeviceIntelligenceDatabase.OfflineRevalidationEvidence("private-id","s",7,2,
        "target","10C4:EA60","private-adapter","family","v1","ASCII","115200 8N1",
        setOf("a","b"),hash(rx),true,now)
    private suspend fun ready()=db().also {
        assertEquals(valid,it.saveFingerprint(record()))
        assertTrue(it.onOfflineSessionTransition(session(),2))
    }
    @Test fun blankIdRejected()=invalid { record(id=" ") }
    @Test fun revalidationCannotBeDisabled()=invalid { record(revalidate=false) }
    @Test fun profileNeverGrantsWrite() {
        invalid { SessionRevalidatedProfile(record(),"s",7,2,now,true) }
        assertFalse(SessionRevalidatedProfile(record(),"s",7,2,now).grantsWriteAuthorization)
    }
    @Test fun canonicalDeterminism() {
        assertEquals(record().recordSha256,record(commands=linkedSetOf("b","a")).recordSha256)
        assertEquals(64,record().recordSha256.length)
        assertNotEquals(record(adapter="ab",family="c").recordSha256,record(adapter="a",family="bc").recordSha256)
        assertNotEquals(record(adapter=null).recordSha256,record(adapter="").recordSha256)
    }
    @Test fun defensiveCollections() {
        val commands=mutableSetOf("a")
        val r=record(commands=commands)
        commands.add("b")
        assertEquals(setOf("a"),r.verifiedCommandIds)
        assertEquals(r.recordSha256,r.computeCanonicalSha256())
    }
    @Test fun separatePersistence()=runBlocking {
        val d=db()
        assertEquals(valid,d.saveFingerprint(record()))
        assertTrue(file().isFile)
        val reopened=db()
        assertEquals(listOf(valid),reopened.loadOfflineRecords())
        assertEquals(record().recordSha256,reopened.intelligenceSnapshot.value.records.single().recordSha256)
        assertNull(reopened.intelligenceSnapshot.value.activeRevalidatedProfile)
    }
    @Test fun legacyLoadApiUnaffected()=runBlocking {
        val d=db()
        val id=DeviceIdentity.usb(1,2,"Device",null,false,java.util.UUID(0,1))
        assertNull(d.load(id))
        assertEquals(valid,d.saveFingerprint(record()))
        assertNull(d.load(id))
        assertNull(d.reconcile(id,null,null))
    }
    @Test fun recordCountBoundOnLoad()=runBlocking {
        file().writeText(JSONObject().put("schemaVersion",3).put("records",JSONArray(List(501){JSONObject()})).toString())
        val d=db()
        assertEquals(listOf(bad),d.loadOfflineRecords())
        assertTrue(d.intelligenceSnapshot.value.records.isEmpty())
        invalidSuspend { d.saveFingerprint(record()) }
    }
    @Test fun fileSizeBoundOnLoad()=runBlocking {
        file().writeBytes(ByteArray(5*1024*1024+1))
        val d=db()
        assertEquals(listOf(bad),d.loadOfflineRecords())
        assertEquals(5*1024*1024+1L,file().length())
        invalidSuspend { d.saveFingerprint(record()) }
    }
    @Test fun oversizedFieldRejected()=runBlocking {
        val d=db()
        assertEquals(bad,d.saveFingerprint(record(errors=listOf("x".repeat(513)))))
        assertTrue(d.intelligenceSnapshot.value.records.isEmpty())
    }
    @Test fun legacyMigration()=runBlocking {
        val d=db()
        for(v in 1..2) assertEquals(migrated,d.saveFingerprint(record(id="legacy"+v,schema=v)))
        val reopened=db()
        assertEquals(listOf(valid,valid),reopened.loadOfflineRecords())
        for(r in reopened.intelligenceSnapshot.value.records) {
            assertEquals(3,r.schemaVersion)
            assertNull(r.verifiedProtocolName)
            assertNull(r.verifiedFraming)
            assertTrue(r.verifiedCommandIds.isEmpty())
            assertEquals("115200 8N1",r.candidateFraming)
            assertEquals(r.computeCanonicalSha256(),r.recordSha256)
        }
    }
    @Test fun legacyBadChecksumRejected()=runBlocking {
        assertEquals(bad,db().saveFingerprint(record(schema=2,checksum="0".repeat(64))))
    }
    @Test fun futureSchemaRejected()=runBlocking {
        val d=db()
        assertEquals(future,d.saveFingerprint(record(schema=4)))
        file().writeText("""{"schemaVersion":4,"records":[]}""")
        val reopened=db()
        assertEquals(listOf(future),reopened.loadOfflineRecords())
        invalidSuspend { reopened.saveFingerprint(record()) }
    }
    @Test fun tamperedRecordQuarantined()=runBlocking {
        val d=db()
        d.saveFingerprint(record())
        d.saveFingerprint(record(id="good"))
        val j=JSONObject(file().readText())
        j.getJSONArray("records").getJSONObject(0).put("firmwareVersion","tampered")
        file().writeText(j.toString())
        val reopened=db()
        assertEquals(listOf(bad,valid),reopened.loadOfflineRecords())
        assertEquals(listOf("good"),reopened.intelligenceSnapshot.value.records.map { it.fingerprintId })
        assertEquals(1,reopened.intelligenceSnapshot.value.quarantinedCount)
    }
    @Test fun quarantinePreservesBytesAndBlocksWrites()=runBlocking {
        file().writeText("not json")
        val before=file().readBytes()
        val d=db()
        assertEquals(listOf(bad),d.loadOfflineRecords())
        invalidSuspend { d.saveFingerprint(record()) }
        assertArrayEquals(before,file().readBytes())
    }
    @Test fun sanitizedProjection()=runBlocking {
        val d=ready()
        val b=d.exportSanitizedBackup(now)
        val r=b.records.single()
        assertTrue(b.sanitized)
        assertEquals("backup-"+hash("private-id".toByteArray()),r.fingerprintId)
        assertEquals("10C4:EA60",r.vidPid)
        assertEquals("115200 8N1",r.candidateFraming)
        assertNull(r.adapterIdentity); assertNull(r.downstreamTargetFamily); assertNull(r.firmwareVersion)
        assertNull(r.verifiedProtocolName); assertNull(r.verifiedFraming)
        assertTrue(r.verifiedCommandIds.isEmpty() && r.capabilities.isEmpty() &&
            r.knownErrorSignatures.isEmpty() && r.recoveryProcedures.isEmpty())
        assertEquals("Sanitized offline backup",r.evidenceProvenance)
        assertEquals(listOf("Fresh hardware and response evidence required"),r.limitations)
    }
    @Test fun validatedRestore()=runBlocking {
        val b=ready().exportSanitizedBackup(now)
        val target=DeviceIntelligenceDatabase(temp.newFolder("restore"))
        assertTrue(target.importValidatedBackup(b))
        assertEquals(b.records.single().recordSha256,target.intelligenceSnapshot.value.records.single().recordSha256)
        assertNull(target.intelligenceSnapshot.value.activeRevalidatedProfile)
    }
    @Test fun backupChecksumAndSchemaRejected()=runBlocking {
        val d=ready(); val b=d.exportSanitizedBackup(now)
        assertFalse(d.importValidatedBackup(IntelligenceBackupBundle(3,now,b.records,"0".repeat(64))))
        assertFalse(d.importValidatedBackup(IntelligenceBackupBundle(4,now,b.records,b.bundleSha256)))
        assertFalse(d.importValidatedBackup(IntelligenceBackupBundle(3,now,b.records,b.bundleSha256,false)))
    }
    @Test fun backupRecordChecksumRejected()=runBlocking {
        val d=ready(); val b=d.exportSanitizedBackup(now); val r=b.records.single()
        val corrupt=DeviceFingerprintRecord(r.fingerprintId,3,r.vidPid,null,null,null,null,r.candidateFraming,
            null,emptySet(),emptySet(),emptyList(),emptyList(),r.evidenceProvenance,r.limitations,"0".repeat(64),now)
        assertEquals(r.computeCanonicalSha256(),corrupt.computeCanonicalSha256())
        assertFalse(d.importValidatedBackup(IntelligenceBackupBundle(3,now,listOf(corrupt),b.bundleSha256)))
    }
    @Test fun freshEvidenceRevalidatesWithoutAuthorization()=runBlocking {
        val d=ready()
        val p=d.revalidateForSession(evidence(),rx,now+30000)!!
        assertFalse(p.grantsWriteAuthorization)
        assertEquals("s",p.sessionId); assertEquals(7L,p.generation); assertEquals(2L,p.authorizationEpoch)
        assertSame(p,d.intelligenceSnapshot.value.activeRevalidatedProfile)
    }
    @Test fun staleOrFutureEvidenceRejected()=runBlocking {
        val d=ready()
        assertNull(d.revalidateForSession(evidence(),rx,now+30001))
        assertNull(d.revalidateForSession(evidence(),rx,now-1))
    }
    @Test fun sessionAndEpochMismatchRejected()=runBlocking {
        val d=ready(); val e=evidence()
        assertNull(d.revalidateForSession(e.copy(sessionId="other"),rx,now))
        assertNull(d.revalidateForSession(e.copy(generation=8),rx,now))
        assertNull(d.revalidateForSession(e.copy(authorizationEpoch=3),rx,now))
    }
    @Test fun hardwareAndResponseMismatchRejected()=runBlocking {
        val d=ready(); val e=evidence()
        assertNull(d.revalidateForSession(e.copy(firmwareVersion="v2"),rx,now))
        assertNull(d.revalidateForSession(e.copy(adapterIdentity="other"),rx,now))
        assertNull(d.revalidateForSession(e.copy(responseStructureValidated=false),rx,now))
        assertNull(d.revalidateForSession(e,byteArrayOf(1),now))
        assertNull(d.revalidateForSession(e.copy(verifiedCommandIds=emptySet()),rx,now))
    }
    @Test fun disconnectInvalidates()=runBlocking {
        val d=ready()
        assertNotNull(d.revalidateForSession(evidence(),rx,now))
        assertTrue(d.onOfflineSessionTransition(session().copy(connectionState=CentralConnectionState.DISCONNECTED),3))
        assertNull(d.intelligenceSnapshot.value.activeRevalidatedProfile)
        assertNull(d.revalidateForSession(evidence(),rx,now))
    }
    @Test fun disarmAndEpochChangeInvalidate()=runBlocking {
        val d=ready()
        assertNotNull(d.revalidateForSession(evidence(),rx,now))
        assertTrue(d.onOfflineSessionTransition(session().copy(authorizationState=CentralAuthorizationState.DISARMED),3))
        assertNull(d.intelligenceSnapshot.value.activeRevalidatedProfile)
        assertTrue(d.onOfflineSessionTransition(session(),4))
        assertNull(d.revalidateForSession(evidence(),rx,now))
        assertNotNull(d.revalidateForSession(evidence().copy(authorizationEpoch=4),rx,now))
        assertTrue(d.onOfflineSessionTransition(session().copy(generation=8),5))
        assertNull(d.intelligenceSnapshot.value.activeRevalidatedProfile)
    }
}
