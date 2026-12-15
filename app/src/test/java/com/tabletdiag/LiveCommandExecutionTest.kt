package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import java.util.UUID
import java.io.File

class LiveCommandExecutionTest {
    private val discovery=CommandDiscoveryEngine()
    private val center=CommandCenterEngine()
    private val thermostat=W960ThermostatEngine()
    private val session=UUID.randomUUID()
    private fun binding()=CommandTargetBinding("test","usb:test",session,DiscoveryTransport.USB_SERIAL)
    private fun candidate()=W960Target(binding(),0x10c4,0xea60,W960TargetState.SERIAL_BRIDGE_ONLY)
    private fun confirmed()=W960Target(binding(),0x10c4,0xea60,W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE,
        "W960T MG12 Zigbee","test",listOf(W960Evidence(W960EvidenceTier.EXECUTION_VERIFIED,"fixture",
        java.time.Instant.now(),session,"a".repeat(64))))
    private fun exchange(raw:ByteArray,end:SerialConsoleManager.ResponseEnd)=
        SerialConsoleManager.ExchangeResult(5,raw,true,end,false)
    private fun display(raw:ByteArray,end:SerialConsoleManager.ResponseEnd):CommandCenterEngine.SerialCommandResult {
        val now=java.time.Instant.now()
        val response=CommandDeviceResponse(UUID.randomUUID(),binding(),now,now,
            if(end==SerialConsoleManager.ResponseEnd.TIMEOUT) CommandResponseState.TIMED_OUT else CommandResponseState.COMPLETED,raw.size)
        return CommandCenterEngine.SerialCommandResult(response,5,true,false,end,raw)
    }
    private fun source(name:String):String {
        val relative="src/main/java/com/tabletdiag/"+name+".kt"
        return listOf(File(relative),File("app",relative)).first { it.isFile }.readText()
    }
    @Test fun framingDefault(){ val f=SerialBleConnectionEngine.Framing().validate();assertEquals(115200,f.baud);assertEquals(8,f.bits);assertEquals(1,f.stops) }
    @Test fun framingLf(){assertArrayEquals(byteArrayOf(104,10),CommandPayloadPreview.fromAscii("h",CommandLineEnding.LF).bytes())}
    @Test fun framingCrlf(){assertArrayEquals(byteArrayOf(104,13,10),CommandPayloadPreview.fromAscii("h",CommandLineEnding.CRLF).bytes())}
    @Test fun fragmentedUsageFixture(){val raw=listOf("Us","age: custom ","read <uint8_t>\n").joinToString("");assertEquals(ParameterType.UINT8,discovery.parseUsage(raw,session,DiscoveryTransport.USB_SERIAL).single().parameters.single().type)}
    @Test fun usbUsage(){assertEquals(DiscoveryTransport.USB_SERIAL,discovery.parseUsage("Usage: custom read",session,DiscoveryTransport.USB_SERIAL).single().transport)}
    @Test fun bleUsage(){assertEquals(DiscoveryTransport.BLE_UART,discovery.parseUsage("Usage: custom read",session,DiscoveryTransport.BLE_UART).single().transport)}
    @Test fun usageUnknownEffect(){assertEquals(CommandEffect.UNKNOWN,discovery.parseUsage("Usage: custom read",session,DiscoveryTransport.BLE_UART).single().effect)}
    @Test fun usageNoise(){assertTrue(discovery.parseUsage("Temperature: 21 C",session,DiscoveryTransport.USB_SERIAL).isEmpty())}
    @Test fun usageDedup(){assertEquals(1,discovery.parseUsage("Usage: help\nUsage: help",session,DiscoveryTransport.USB_SERIAL).size)}
    @Test fun usageGroups(){assertEquals(listOf("custom"),discovery.parseUsage("Usage: custom read",session,DiscoveryTransport.USB_SERIAL).single().groupPath)}
    @Test fun timeoutEmpty(){assertEquals(0,exchange(byteArrayOf(),SerialConsoleManager.ResponseEnd.TIMEOUT).rxBytes)}
    @Test fun timeoutPartial(){assertEquals(2,display(byteArrayOf(65,66),SerialConsoleManager.ResponseEnd.TIMEOUT).receivedByteCount)}
    @Test fun cancellationResult(){assertEquals(SerialConsoleManager.ResponseEnd.CANCELLED,exchange(byteArrayOf(65),SerialConsoleManager.ResponseEnd.CANCELLED).end)}
    @Test fun disconnectResult(){assertEquals(1,exchange(byteArrayOf(65),SerialConsoleManager.ResponseEnd.DISCONNECTED).rxBytes)}
    @Test fun asciiDisplay(){assertEquals("A.\n",display(byteArrayOf(65,0,10),SerialConsoleManager.ResponseEnd.IDLE).ascii)}
    @Test fun hexDisplay(){assertEquals("41 00 FF",display(byteArrayOf(65,0,-1),SerialConsoleManager.ResponseEnd.IDLE).hex)}
    @Test fun exactCounts(){val r=display(byteArrayOf(1,2,3),SerialConsoleManager.ResponseEnd.IDLE);assertEquals(5,r.transmittedByteCount);assertEquals(3,r.receivedByteCount);assertEquals(3,r.response.receivedByteCount)}
    @Test fun defensiveRx(){val b=byteArrayOf(65);val r=display(b,SerialConsoleManager.ResponseEnd.IDLE);b[0]=0;r.rxBytes()[0]=0;assertEquals("A",r.ascii)}
    @Test fun bridgeNotThermostat(){assertTrue(candidate().isCp210xBridge);assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,candidate().state)}
    @Test fun bridgeNoReadings(){assertTrue(thermostat.parseTelemetry(candidate(),"Temperature: 21 C".toByteArray(),true).readings.isEmpty())}
    @Test fun missingReadings(){assertTrue(thermostat.parseTelemetry(confirmed(),byteArrayOf(),true).readings.isEmpty())}
    @Test fun disconnectedReadings(){assertTrue(thermostat.parseTelemetry(confirmed(),"Temperature: 21 C".toByteArray(),false).readings.isEmpty())}
    @Test fun genuineLabelFixture(){assertEquals(21.5,thermostat.parseTelemetry(confirmed(),"Temperature: 21.5 C".toByteArray(),true).reading(W960TelemetryKind.TEMPERATURE)!!.value,0.0)}
    @Test fun humidityFixture(){assertEquals(42.0,thermostat.parseTelemetry(confirmed(),"Humidity: 42 %RH".toByteArray(),true).reading(W960TelemetryKind.HUMIDITY)!!.value,0.0)}
    @Test fun invalidHumidity(){assertTrue(thermostat.parseTelemetry(confirmed(),"Humidity: 101 %RH".toByteArray(),true).readings.isEmpty())}
    @Test fun duplicateReading(){assertTrue(thermostat.parseTelemetry(confirmed(),"Temperature: 21 C\nTemperature: 22 C".toByteArray(),true).readings.isEmpty())}
    @Test fun setpointBlocked(){assertEquals(W960ConfigDecision.BLOCKED,thermostat.setpointDecision(confirmed(),W960SetpointProposal(20.0,24.0,W960Unit.CELSIUS),null))}
    @Test fun compressorBlocked(){assertFalse(W960CompressorProtection.configurationWritable)}
    @Test fun diagnosticPreparation(){for(c in listOf("CheckVersion","usbConfigGet","readSN","CheckSHTC3")) assertEquals("custom "+c+"\n",thermostat.prepareDiagnostic(confirmed(),"custom "+c).preview.ascii)}
    @Test(expected=IllegalArgumentException::class) fun unknownDiagnosticBlocked(){thermostat.prepareDiagnostic(confirmed(),"custom setTemperature")}
    // Structural checks complement JVM fixtures; these do not execute Android hardware APIs.
    @Test fun permissionSource(){val s=source("SerialConsoleManager");assertFalse(s.contains("@SuppressLint(\"MissingPermission\")"));assertTrue(s.contains("ContextCompat.checkSelfPermission"));assertTrue(s.contains("SecurityException"))}
    @Test fun confirmationSource(){val s=source("SerialConsoleManager");val core=source("GuardedSerialTransportCore");assertTrue(s.contains("guardedCore.exchangeUsb"));assertTrue(s.contains("guardedCore.enqueueBle"));assertTrue(core.contains("Confirmation.consume"));assertTrue(core.contains("WriteGate.allowed"));assertTrue(core.contains("bluetooth.withAuthorized"))}
    @Test fun discoveryAllowlistSource(){val s=source("CommandDiscoveryEngine");assertTrue(s.contains("c.effect != CommandEffect.READ"));assertTrue(s.contains("probe.confirmationToken"));assertTrue(s.contains("manager.executeRequest"))}
    @Test fun cp210xClassificationSource(){val s=source("UsbHardwareManager");assertTrue(s.contains("0x10c4",true));assertTrue(s.contains("0xea60",true));assertTrue(s.indexOf("dedicatedBridge ->") in 0 until s.indexOf("InterfaceCapability.ADB",s.indexOf("dedicatedBridge ->")))}
}
