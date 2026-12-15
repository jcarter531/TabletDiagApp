package com.tabletdiag
import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.util.UUID
import java.security.MessageDigest

class CommandLearningAndDecoderTest {
 @get:Rule val temp=TemporaryFolder()
 private val session=UUID.randomUUID()
 private val learning=AdaptiveCommandLearningEngine()
 private val decoder=AutomaticResponseDecoder()
 private val sha="a".repeat(64)
 private val id=DeviceIdentity.usb(1,2,"Device","one",true,session)
 private val other=DeviceIdentity.usb(1,2,"Device","two",true,session)
 private val db get()=DeviceIntelligenceDatabase(temp.root)
 private fun hash(b:ByteArray)=MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 255) }
 private fun reject(block:()->Unit) { try { block(); fail("Expected rejection") } catch (_:IllegalArgumentException) {} }
 private fun learn(s:String)=learning.learn(s.toByteArray(),session,DiscoveryTransport.ADB)
 private fun command(s:String,e:CommandEffect)=CommandDiscoveryEngine().parseUsage("Usage: "+s,session,DiscoveryTransport.ADB).single().copy(effect=e)
 private class Adapter:CommandDiscoveryEngine.ReadOnlyTransport {
  override val transport=DiscoveryTransport.ADB
  var allowed=true; var online=true; var complete=true; var calls=0; var deadline=0L; var ceiling=0
  var payload="Usage: help".toByteArray()
  override fun connected()=online
  override fun authorized()=allowed
  override fun query(command:String,deadlineNanos:Long,maxBytes:Int,cancelled:()->Boolean):CommandDiscoveryEngine.ProbeResult {
   calls++; deadline=deadlineNanos; ceiling=maxBytes
   return CommandDiscoveryEngine.ProbeResult(payload,complete)
  }
 }
 private fun decode(s:String)=decoder.decode(s.toByteArray())
 private fun schema(little:Boolean)=AutomaticResponseDecoder.BinarySchema("Fixture",4,listOf(9),little,listOf(
  AutomaticResponseDecoder.BinaryField("Value",1,AutomaticResponseDecoder.NumberType.U16)))
 private fun binary(little:Boolean)=decoder.decode(byteArrayOf(9,1,2,3),schema(little))
 private fun snapshot(version:String="1"):DeviceIntelligenceDatabase.Snapshot {
  val e=IntelligenceEvidence(IntelligenceEvidenceTier.ExecutionVerified,"Fixture",Instant.EPOCH,session,sha,responseSha256=sha)
  val h=HardwareIntelligenceProfile(null,null,IntelligenceTarget(id.folderName,"Device",id.serialFingerprint,IntelligenceConfidence.Observed),1,2,
   transportCandidates=setOf(IntelligenceTransport.USB_SERIAL),framing=IntelligenceFraming(SerialBleConnectionEngine.Framing(),IntelligenceConfidence.Verified,listOf(e)))
  val o=IntelligenceOperation(IntelligenceControlSpec("read","Read","Fixture",IntelligenceControlKind.BUTTON,IntelligenceEffect.READ_ONLY),IntelligenceTransport.USB_SERIAL,listOf(e),sha,false)
  return DeviceIntelligenceDatabase.Snapshot(DeviceIntelligenceRecord(id.folderName,sha,h,listOf(o),Instant.EPOCH),version)
 }
 private fun save()=db.save(id,snapshot())
 @Test fun parameter0() { assertEquals(ParameterType.UINT8,learn("Usage: set <uint8>").single().definition.parameters.single().type) }
 @Test fun parameter1() { assertEquals(ParameterType.UINT16,learn("Usage: set <uint16>").single().definition.parameters.single().type) }
 @Test fun parameter2() { assertEquals(ParameterType.UINT32,learn("Usage: set <uint32>").single().definition.parameters.single().type) }
 @Test fun parameter3() { assertEquals(ParameterType.INT8,learn("Usage: set <int8>").single().definition.parameters.single().type) }
 @Test fun parameter4() { assertEquals(ParameterType.INT16,learn("Usage: set <int16>").single().definition.parameters.single().type) }
 @Test fun parameter5() { assertEquals(ParameterType.INT32,learn("Usage: set <int32>").single().definition.parameters.single().type) }
 @Test fun parameter6() { assertEquals(ParameterType.STRING,learn("Usage: set <string>").single().definition.parameters.single().type) }
 @Test fun parameter7() { assertEquals(ParameterType.BOOLEAN,learn("Usage: set <bool>").single().definition.parameters.single().type) }
 @Test fun parameter8() { assertEquals(ParameterType.HEX,learn("Usage: set <hex>").single().definition.parameters.single().type) }
 @Test fun parameter9() { assertEquals(ParameterType.UNKNOWN,learn("Usage: set <other>").single().definition.parameters.single().type) }
 @Test fun empty() { assertEquals(0,learn("").size) }
 @Test fun plain() { assertEquals(0,learn("help").size) }
 @Test fun usage() { assertEquals(1,learn("Usage: help").size) }
 @Test fun case() { assertEquals(1,learn("usage: help").size) }
 @Test fun duplicate() { assertEquals(1,learn("Usage: help\nUsage: help").size) }
 @Test fun two() { assertEquals(2,learn("Usage: help\nUsage: info").size) }
 @Test fun injection() { assertEquals(0,learn("Usage: help; reboot").size) }
 @Test fun binary() { assertEquals(0,learn("Usage: help\u0000").size) }
 @Test fun escape() { assertEquals(0,learn("Usage: help\u001b").size) }
 @Test fun trim() { assertEquals(1,learn("  Usage: help  ").size) }
 @Test fun unknownEffect() { assertEquals(CommandEffect.UNKNOWN,learn("Usage: erase").single().definition.effect) }
 @Test fun notExecutable() { assertFalse(learn("Usage: help").single().automaticallyExecutable) }
 @Test fun observedTier() { assertEquals(IntelligenceEvidenceTier.ObservedResponse,learn("Usage: help").single().evidence.tier) }
 @Test fun sessionEvidence() { assertEquals(session,learn("Usage: help").single().evidence.sessionId) }
 @Test fun digestEvidence() { assertEquals(hash("Usage: help".toByteArray()),learn("Usage: help").single().evidence.responseSha256) }
 @Test fun boundedDefinitions() { assertEquals(512,learn((0..600).joinToString("\n") { "Usage: cmd"+it }).size) }
 @Test fun oversize() { reject { learn("x".repeat(65537)) } }
 @Test fun approved() { val a=Adapter(); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(1,a.calls) }
 @Test fun denied() { val a=Adapter(); a.allowed=false; val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun disconnected() { val a=Adapter(); a.online=false; val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun policyDenied() { val a=Adapter(); val c=command("reboot",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun writeEffect() { val a=Adapter(); val c=command("getprop",CommandEffect.WRITE); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun unknownEffectProbe() { val a=Adapter(); val c=command("getprop",CommandEffect.UNKNOWN); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun parameterProbe() { val a=Adapter(); val c=command("getprop <uint8>",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun staleSession() { val a=Adapter(); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ null },cancelled={false}); assertEquals(0,a.calls) }
 @Test fun cancelProbe() { val a=Adapter(); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={true}); assertEquals(0,a.calls) }
 @Test fun duplicateProbe() { val a=Adapter(); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c,c),session,{ session },cancelled={false}); assertEquals(1,a.calls) }
 @Test fun incomplete() { val a=Adapter(); a.complete=false; val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(1,a.calls); assertTrue(r.isEmpty()) }
 @Test fun oversizeProbe() { val a=Adapter(); a.payload=ByteArray(65537); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(1,a.calls); assertTrue(r.isEmpty()) }
 @Test fun deadline() { val a=Adapter(); val c=command("getprop",CommandEffect.READ); val r=learning.discoverNative(a,listOf(c),session,{ session },cancelled={false}); assertEquals(1,a.calls); assertTrue(a.deadline>0); assertTrue(a.ceiling in 1..65536) }
 @Test fun kv() { assertEquals(AutomaticResponseDecoder.Format.KEY_VALUE,decode("Temp: 23.5 C").format) }
 @Test fun numeric() { assertEquals("23.5",decode("Temp: 23.5 C").record.fields.single().value) }
 @Test fun unit() { assertEquals("C",decode("Temp: 23.5 C").record.fields.single().unit) }
 @Test fun negative() { assertEquals("-4",decode("Temp=-4 C").record.fields.single().value) }
 @Test fun exponent() { assertEquals("1e3",decode("Value: 1e3 V").record.fields.single().value) }
 @Test fun twoFields() { assertEquals(2,decode("A: 1\nB: 2").record.fields.size) }
 @Test fun partial() { assertEquals(IntelligenceDecodeState.Partial,decode("A: 1\nunknown").record.state) }
 @Test fun unknownCount() { assertEquals(7L,decode("A: 1\nunknown").record.unknownBytes) }
 @Test fun ascii() { assertEquals(AutomaticResponseDecoder.Format.ASCII,decode("hello").format) }
 @Test fun asciiUnknown() { assertEquals(5L,decode("hello").record.unknownBytes) }
 @Test fun emptyDecode() { assertEquals(IntelligenceDecodeState.Unknown,decode("").record.state) }
 @Test fun json() { assertEquals(AutomaticResponseDecoder.Format.JSON,decode("{\"temp\":23}").format) }
 @Test fun jsonBoolean() { assertEquals("true",decode("{\"on\":true}").record.fields.single().value) }
 @Test fun nestedJson() { assertEquals(IntelligenceDecodeState.Unknown,decode("{\"a\":{\"b\":1}}").record.state) }
 @Test fun badJson() { assertEquals(IntelligenceDecodeState.Unknown,decode("{").record.state) }
 @Test fun binaryUnknown() { assertEquals(2L,decoder.decode(byteArrayOf(0,1)).record.unknownBytes) }
 @Test fun rawHex() { assertEquals("00 FF",decoder.decode(byteArrayOf(0,-1)).rawHex()) }
 @Test fun rawCopy() { val r=decoder.decode(byteArrayOf(0,1)); r.rawBytes()[0]=9; assertEquals(0,r.rawBytes()[0].toInt()) }
 @Test fun sensitive() { assertTrue(decode("password: abc").rawViewSuppressed) }
 @Test fun sensitiveFlag() { assertTrue(decoder.decode(byteArrayOf(1),sensitivePayload=true).rawBytes().isEmpty()) }
 @Test fun truncated() { assertEquals(IntelligenceDecodeState.Partial,decoder.decode("A: 1".toByteArray(),truncated=true).record.state) }
 @Test fun binaryU16() { assertEquals("258",binary(false).record.fields.single().value) }
 @Test fun binaryLittle() { assertEquals("513",binary(true).record.fields.single().value) }
 @Test fun binaryUnknownTail() { assertEquals(1L,binary(false).record.unknownBytes) }
 @Test fun binaryFormat() { assertEquals(AutomaticResponseDecoder.Format.DOCUMENTED_BINARY,binary(false).format) }
 @Test fun wrongMagic() { assertEquals(IntelligenceDecodeState.Unknown,decoder.decode(byteArrayOf(0,1,2,3),schema(false)).record.state) }
 @Test fun wrongLength() { assertEquals(IntelligenceDecodeState.Unknown,decoder.decode(byteArrayOf(9,1),schema(false)).record.state) }
 @Test fun binaryTruncated() { assertEquals(IntelligenceDecodeState.Unknown,decoder.decode(byteArrayOf(9,1,2,3),schema(false),true).record.state) }
 @Test fun decodeDigest() { assertEquals(hash("A: 1".toByteArray()),decode("A: 1").record.responseSha256) }
 @Test fun decodeBound() { reject { decoder.decode(ByteArray(65537)) } }
 @Test fun missing() { assertNull(db.load(id)) }
 @Test fun filename() { assertEquals("Device_Intelligence.json",save().name) }
 @Test fun folder() { assertEquals(id.folderName,save().parentFile!!.name) }
 @Test fun restart() { save(); assertEquals(id.folderName,DeviceIntelligenceDatabase(temp.root).load(id)!!.record.deviceFolder) }
 @Test fun version() { save(); assertEquals("1",db.load(id)!!.firmwareVersion) }
 @Test fun checksum() { save(); assertEquals(sha,db.load(id)!!.record.firmwareSha256) }
 @Test fun schemaVersion() { save(); assertEquals(1,db.load(id)!!.record.schemaVersion) }
 @Test fun operation() { save(); assertEquals("read",db.load(id)!!.record.operations.single().control.operationId) }
 @Test fun evidenceTier() { save(); assertEquals(IntelligenceEvidenceTier.ExecutionVerified,db.load(id)!!.record.operations.single().evidence.single().tier) }
 @Test fun evidenceSession() { save(); assertEquals(session,db.load(id)!!.record.operations.single().evidence.single().sessionId) }
 @Test fun reloadRevalidation() { save(); assertTrue(db.load(id)!!.record.operations.single().needsRevalidation) }
 @Test fun reloadNotReady() { save(); assertFalse(db.load(id)!!.record.operations.single().hasExecutionEvidence) }
 @Test fun framing() { save(); assertEquals(115200,db.load(id)!!.record.hardware.framing.framing!!.baud) }
 @Test fun framingConfidence() { save(); assertEquals(IntelligenceConfidence.Verified,db.load(id)!!.record.hardware.framing.confidence) }
 @Test fun vid() { save(); assertEquals(1,db.load(id)!!.record.hardware.vendorId) }
 @Test fun target() { save(); assertEquals(id.folderName,db.load(id)!!.record.hardware.directDevice!!.storageFolder) }
 @Test fun transport() { save(); assertEquals(setOf(IntelligenceTransport.USB_SERIAL),db.load(id)!!.record.hardware.transportCandidates) }
 @Test fun replace() { save(); db.save(id,snapshot("2")); assertEquals("2",db.load(id)!!.firmwareVersion) }
 @Test fun noTemp() { val f=save(); assertEquals(listOf(f.name),f.parentFile!!.list()!!.toList()) }
 @Test fun versionChange() { save(); assertNull(db.reconcile(id,"2",sha)!!.record.hardware.framing.framing) }
 @Test fun checksumChange() { save(); assertNull(db.reconcile(id,"1","c".repeat(64))!!.record.hardware.framing.framing) }
 @Test fun unknownVersion() { save(); assertNull(db.reconcile(id,null,sha)!!.record.hardware.framing.framing) }
 @Test fun unknownChecksum() { save(); assertNull(db.reconcile(id,"1",null)!!.record.hardware.framing.framing) }
 @Test fun unchanged() { save(); assertNotNull(db.reconcile(id,"1",sha)!!.record.hardware.framing.framing) }
 @Test fun persistInvalidation() { save(); db.reconcile(id,"2",sha); assertNull(DeviceIntelligenceDatabase(temp.root).load(id)!!.record.hardware.framing.framing) }
 @Test fun wrongIdentity() { reject { db.save(other,snapshot()) } }
 @Test fun separateIdentity() { save(); assertNull(db.load(other)) }
 @Test fun badVersion() { reject { db.save(id,snapshot("\n")) } }
 @Test fun badChecksum() { save(); reject { db.reconcile(id,"1","bad") } }
 @Test fun schemaReject() { val f=save(); val j=org.json.JSONObject(f.readText()); j.put("schemaVersion",99); f.writeText(j.toString()); reject { db.load(id) } }
}
