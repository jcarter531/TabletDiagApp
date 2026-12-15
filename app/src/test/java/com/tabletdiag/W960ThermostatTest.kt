package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.util.UUID

class W960ThermostatTest {
    @get:Rule val temp=TemporaryFolder()
    private val engine=W960ThermostatEngine()
    private val now=Instant.parse("2026-01-01T00:00:00Z")
    private val session=UUID.randomUUID()
    private val binding=CommandTargetBinding("Device_A","usb:1",session,DiscoveryTransport.USB_SERIAL)
    private fun evidence(tier:W960EvidenceTier=W960EvidenceTier.EXECUTION_VERIFIED)=W960Evidence(tier,"Test fixture",now,session,"a".repeat(64))
    private fun bridge()=W960Target(binding,0x10C4,0xEA60,W960TargetState.SERIAL_BRIDGE_ONLY)
    private fun confirmed()=W960Target(binding,0x10C4,0xEA60,W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE,"W960T MG12 Zigbee","fixture",listOf(evidence()))
    // Synthetic bounds exercise validation only; not real W960 operating limits.
    private fun bounds()=W960OperatingBounds(W960Unit.CELSIUS,10.0,25.0,20.0,35.0,3.0,"fixture",evidence())
    private fun parse(s:String,connected:Boolean=true,target:W960Target=confirmed())=engine.parseTelemetry(target,s.toByteArray(),connected,now)
    private fun reject(block:()->Unit) { try { block();fail("Expected rejection") } catch(e:IllegalArgumentException) {} }
    @Test fun bridgeRecognized() { assertTrue(bridge().isCp210xBridge) }
    @Test fun bridgeNotThermostat() { assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,bridge().state);assertNull(bridge().downstreamModel) }
    @Test fun otherAdapterNotCp210x() { assertFalse(bridge().copy(vendorId=1).isCp210xBridge) }
    @Test fun confirmedRequiresEvidence() { reject { confirmed().copy(evidence=emptyList()) } }
    @Test fun confirmedRequiresSameSession() { reject { confirmed().copy(binding=binding.copy(connectionSession=UUID.randomUUID())) } }
    @Test fun confirmedRequiresModel() { reject { confirmed().copy(downstreamModel="unknown") } }
    @Test fun disconnectedDefault() { assertNull(W960Target().binding);assertTrue(W960Telemetry(W960Target()).readings.isEmpty()) }
    @Test fun disconnectedSuppressesReadings() { assertTrue(parse("Temperature: 22 C",false).readings.isEmpty()) }
    @Test fun bridgeSuppressesReadings() { assertTrue(parse("Temperature: 22 C",target=bridge()).readings.isEmpty()) }
    @Test fun temperatureCelsius() { val r=parse("Temperature: 22.5 C").reading(W960TelemetryKind.TEMPERATURE)!!;assertEquals(22.5,r.value,0.0);assertEquals(W960Unit.CELSIUS,r.unit) }
    @Test fun temperatureFahrenheit() { assertEquals(W960Unit.FAHRENHEIT,parse("Temperature: 72 F").readings.single().unit) }
    @Test fun humidity() { assertEquals(45.0,parse("Humidity: 45 %RH").readings.single().value,0.0) }
    @Test fun heatingSetpoint() { assertEquals(W960TelemetryKind.HEATING_SETPOINT,parse("Heating setpoint: 20 C").readings.single().kind) }
    @Test fun coolingSetpoint() { assertEquals(W960TelemetryKind.COOLING_SETPOINT,parse("Cooling setpoint: 25 C").readings.single().kind) }
    @Test fun missingUnitsIgnored() { assertTrue(parse("Temperature: 22").readings.isEmpty()) }
    @Test fun invalidHumidityIgnored() { assertTrue(parse("Humidity: 101 %RH").readings.isEmpty()) }
    @Test fun duplicateReadingIgnored() { assertTrue(parse("Temperature: 22 C\nTemperature: 23 C").readings.isEmpty()) }
    @Test fun unknownOutputIgnored() { assertTrue(parse("OK\nW960T_MG12_ZB_app>").readings.isEmpty()) }
    @Test fun oversizedResponseRejected() { reject { engine.parseTelemetry(confirmed(),ByteArray(65537),true,now) } }
    @Test fun parsedEvidenceObserved() { val e=parse("Temperature: 22 C").readings.single().evidence;assertEquals(W960EvidenceTier.OBSERVED,e.tier);assertEquals(session,e.session);assertEquals(64,e.responseDigest!!.length) }
    @Test fun observedRequiresSession() { reject { W960Evidence(W960EvidenceTier.OBSERVED,"fixture",now) } }
    @Test fun verifiedRequiresDigest() { reject { W960Evidence(W960EvidenceTier.EXECUTION_VERIFIED,"fixture",now,session) } }
    @Test fun researchCannotSupplyReading() { reject { W960Reading(W960TelemetryKind.TEMPERATURE,22.0,W960Unit.CELSIUS,now,evidence(W960EvidenceTier.UNVERIFIED_RESEARCH)) } }
    @Test fun documentedCannotSupplyBounds() { reject { bounds().copy(evidence=evidence(W960EvidenceTier.DOCUMENTED)) } }
    @Test fun validProposalEligible() { assertEquals(W960ConfigDecision.ELIGIBLE_FOR_CONFIRMATION,engine.setpointDecision(confirmed(),W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS),bounds())) }
    @Test fun missingBoundsBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS).assess(confirmed(),null)) }
    @Test fun wrongUnitBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(20.0,25.0,W960Unit.FAHRENHEIT).assess(confirmed(),bounds())) }
    @Test fun outOfRangeBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(9.0,25.0,W960Unit.CELSIUS).assess(confirmed(),bounds())) }
    @Test fun deadbandBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(23.0,24.0,W960Unit.CELSIUS).assess(confirmed(),bounds())) }
    @Test fun wrongFirmwareBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS).assess(confirmed(),bounds().copy(firmwareVersion="other"))) }
    @Test fun wrongBoundsSessionBlocked() { assertEquals(W960ConfigDecision.BLOCKED,W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS).assess(confirmed(),bounds().copy(evidence=evidence().copy(session=UUID.randomUUID())))) }
    @Test fun compressorNotWritable() { assertFalse(W960CompressorProtection.configurationWritable);reject { engine.prepareDiagnostic(confirmed(),"custom setHvacCompressorShortCycle 0") } }
    @Test fun diagnosticExactPayload() { val p=engine.prepareDiagnostic(confirmed(),"custom CheckVersion");assertEquals("custom CheckVersion\n",p.preview.ascii);assertEquals(PayloadAction.serial(p.preview.bytes()),p.action) }
    @Test fun bridgePreparationBlocked() { reject { engine.prepareDiagnostic(bridge(),"custom CheckVersion") } }
    @Test fun unknownCommandBlocked() { reject { engine.prepareDiagnostic(confirmed(),"custom CheckVersion\nreset") } }
    @Test fun writeGateDisconnect() { try { WriteGate.arm("fixture");assertFalse(WriteGate.allowed("fixture",false));assertFalse(WriteGate.allowed("fixture",true)) } finally { WriteGate.disarm() } }
    @Test fun confirmationPayloadBound() { try { WriteGate.arm("fixture");val p=engine.prepareDiagnostic(confirmed(),"custom CheckVersion");val token=Confirmation.issue("fixture",p.action);assertFalse(Confirmation.consume(token,"fixture",PayloadAction.serial(byteArrayOf(0))));assertFalse(Confirmation.consume(token,"fixture",p.action)) } finally { WriteGate.disarm() } }
    @Test fun confirmationRevoked() { try { WriteGate.arm("fixture");val token=Confirmation.issue("fixture","action");WriteGate.disarm();assertFalse(Confirmation.consume(token,"fixture","action")) } finally { WriteGate.disarm() } }
    @Test fun nativeSerialNotAuthorized() { assertFalse(SecurityPolicy.nativeAllowed("serial",listOf("custom CheckVersion"))) }
    @Test fun persistentJournal() { val j=PersistentLoggingEngine(temp.root,"fixture",session);assertTrue(j.operation("W960 test fixture"));assertTrue(j.transfer(PersistentLoggingEngine.Direction.TX,byteArrayOf(65),1));assertTrue(j.transfer(PersistentLoggingEngine.Direction.RX,byteArrayOf(66),1));assertTrue(java.io.File(j.directory,"Raw_TX_RX.bin").length()>0) }
}
