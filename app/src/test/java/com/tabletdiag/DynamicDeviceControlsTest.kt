package com.tabletdiag
import org.junit.Test
import org.junit.Assert.*
import java.time.Instant
import java.util.UUID
import java.io.File

/** Pure control-model tests plus Compose source contracts; not instrumentation tests. */
class DynamicDeviceControlsTest {
 private val ui=DynamicDeviceControlInterface
 private val sha="a".repeat(64)
 private val session=UUID.randomUUID()
 private fun op(id:String="read",kind:IntelligenceControlKind=IntelligenceControlKind.BUTTON,
  effect:IntelligenceEffect=IntelligenceEffect.READ_ONLY,stale:Boolean=false,
  tier:IntelligenceEvidenceTier=IntelligenceEvidenceTier.ExecutionVerified):IntelligenceOperation {
  val choices=if(kind==IntelligenceControlKind.BUTTON) emptyList() else listOf(IntelligenceChoice("off","Off"),IntelligenceChoice("on","On"))
  return IntelligenceOperation(IntelligenceControlSpec(id,"Read firmware","Fixture",kind,effect,choices),
   IntelligenceTransport.USB_SERIAL,listOf(IntelligenceEvidence(tier,"Fixture",Instant.EPOCH,session,sha,responseSha256=sha)),sha,stale)
 }
 private fun record(ops:List<IntelligenceOperation>)=DeviceIntelligenceRecord("fixture",sha,
  HardwareIntelligenceProfile(null,null,IntelligenceTarget("fixture","Fixture",null,IntelligenceConfidence.Observed),1,2),ops,Instant.EPOCH)
 private fun control(operation:IntelligenceOperation=op(),ids:Set<String> = setOf("read"))=ui.controls(record(listOf(operation)),ids).single()
 private fun source():String {
  val p="src/main/java/com/tabletdiag/DynamicDeviceControlInterface.kt"
  return listOf(File(p),File("app",p)).first { it.isFile }.readText()
 }
 @Test fun noRecord() { assertTrue(ui.controls(null,setOf("read")).isEmpty()) }
 @Test fun emptyRecord() { assertTrue(ui.controls(record(emptyList()),emptySet()).isEmpty()) }
 @Test fun namedButton() { assertEquals("Read firmware",control().operation.control.label) }
 @Test fun buttonKind() { assertEquals(IntelligenceControlKind.BUTTON,control().operation.control.kind) }
 @Test fun buttonNoChoices() { assertTrue(control().operation.control.choices.isEmpty()) }
 @Test fun verifiedAvailable() { assertTrue(control().available) }
 @Test fun missingRegistry() { assertFalse(control(ids=emptySet()).available) }
 @Test fun wrongRegistry() { assertFalse(control(ids=setOf("other")).available) }
 @Test fun stale() { assertFalse(control(op(stale=true)).available) }
 @Test fun staleNotice() { assertTrue(control(op(stale=true)).notice.contains("revalidation")) }
 @Test fun unknownEffect() { assertFalse(control(op(effect=IntelligenceEffect.UNKNOWN)).available) }
 @Test fun writeConfirmation() { assertTrue(control(op(effect=IntelligenceEffect.MODIFICATION)).notice.contains("confirmation")) }
 @Test fun readNotice() { assertTrue(control().notice.contains("guards")) }
 @Test fun unavailableNotice() { assertTrue(control(ids=emptySet()).notice.contains("unavailable")) }
 @Test fun dropdownKind() { assertEquals(IntelligenceControlKind.DROPDOWN,control(op(kind=IntelligenceControlKind.DROPDOWN)).operation.control.kind) }
 @Test fun dropdownChoices() { assertEquals(listOf("off","on"),control(op(kind=IntelligenceControlKind.DROPDOWN)).operation.control.choices.map { it.id }) }
 @Test fun switchKind() { assertEquals(IntelligenceControlKind.SWITCH,control(op(kind=IntelligenceControlKind.SWITCH)).operation.control.kind) }
 @Test fun switchLabels() { assertEquals(listOf("Off","On"),control(op(kind=IntelligenceControlKind.SWITCH)).operation.control.choices.map { it.label }) }
 @Test fun opaqueSelection() { assertEquals("read",DynamicDeviceControlInterface.Selection("read").operationId) }
 @Test fun choiceSelection() { assertEquals("on",DynamicDeviceControlInterface.Selection("read","on").choiceId) }
 @Test fun noChoiceDefault() { assertNull(DynamicDeviceControlInterface.Selection("read").choiceId) }
 @Test fun mixedControls() { val a=op(); val b=op(id="other",stale=true); val c=ui.controls(record(listOf(a,b)),setOf("read","other")); assertEquals(listOf(true,false),c.map { it.available }) }
 @Test fun orderPreserved() { assertEquals(listOf("other","read"),ui.controls(record(listOf(op(id="other"),op())),emptySet()).map { it.operation.control.operationId }) }
 @Test fun firmwareChange() { assertFalse(ui.controls(record(listOf(op())).forFirmware("b".repeat(64),Instant.EPOCH),setOf("read")).single().available) }
 @Test fun firmwareUnknown() { assertFalse(ui.controls(record(listOf(op())).forFirmware(null,Instant.EPOCH),setOf("read")).single().available) }
 @Test fun tierDocumented() { val c=control(op(tier=IntelligenceEvidenceTier.Documented)); assertFalse(c.available); assertTrue(c.notice.contains("unverified")) }
 @Test fun tierPassiveStringMatch() { val c=control(op(tier=IntelligenceEvidenceTier.PassiveStringMatch)); assertFalse(c.available); assertTrue(c.notice.contains("unverified")) }
 @Test fun tierObservedResponse() { val c=control(op(tier=IntelligenceEvidenceTier.ObservedResponse)); assertFalse(c.available); assertTrue(c.notice.contains("unverified")) }
 @Test fun tierUnverifiedCandidate() { val c=control(op(tier=IntelligenceEvidenceTier.UnverifiedCandidate)); assertFalse(c.available); assertTrue(c.notice.contains("unverified")) }
 @Test fun noManualInput() { assertFalse(source().contains("OutlinedTextField")) }
 @Test fun noRawInput() { assertFalse(source().contains("TextField(")) }
 @Test fun namedAction() { assertTrue(source().contains("Text(spec.label)")) }
 @Test fun dropdownWidget() { assertTrue(source().contains("DropdownMenu(")) }
 @Test fun switchWidget() { assertTrue(source().contains("Switch(")) }
 @Test fun busyGuard() { assertTrue(source().contains("entry.available && !busy")) }
 @Test fun refreshGuard() { assertTrue(source().contains("coordinator.refresh()")) }
 @Test fun identityGuard() { assertTrue(source().contains("current?.deviceFolder==snapshot?.record?.deviceFolder")) }
 @Test fun firmwareGuard() { assertTrue(source().contains("current?.firmwareSha256==snapshot?.record?.firmwareSha256")) }
 @Test fun choiceGuard() { assertTrue(source().contains("spec.choices.any { it.id==choice }")) }
 @Test fun opaqueRouting() { assertTrue(source().contains("onRequest(Selection(spec.operationId,choice))")) }
}
