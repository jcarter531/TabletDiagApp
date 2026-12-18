package com.tabletdiag

import org.junit.Test
import org.junit.Assert.*
import java.time.Instant
import java.util.UUID

/** JVM regression contracts. Synthetic responses are not hardware certification. */
class BackendHardwareReadinessTest {
    private fun candidate(): W960Target = W960Target(
        CommandTargetBinding("test_bridge","test_usb",UUID.randomUUID(),DiscoveryTransport.USB_SERIAL),
        0x10C4,0xEA60,W960TargetState.SERIAL_BRIDGE_ONLY)

    private fun exchange(t:W960Target, raw:String, state:CommandResponseState, tx:Boolean,
        uncertain:Boolean,end:SerialConsoleManager.ResponseEnd):CommandCenterEngine.SerialCommandResult {
        val bytes=raw.toByteArray(Charsets.US_ASCII)
        val now=Instant.now()
        val response=CommandDeviceResponse(UUID.randomUUID(),requireNotNull(t.binding),now,now,state,bytes.size)
        return CommandCenterEngine.SerialCommandResult(response,if(tx) 1 else 0,tx,uncertain,end,bytes)
    }

    @Test fun coordinatorExposesUSBSERIAL() {
        assertTrue(StudioBox25Coordinator.Transport.values().contains(StudioBox25Coordinator.Transport.USB_SERIAL))
    }

    @Test fun coordinatorExposesBLE() {
        assertTrue(StudioBox25Coordinator.Transport.values().contains(StudioBox25Coordinator.Transport.BLE))
    }

    @Test fun coordinatorExposesADB() {
        assertTrue(StudioBox25Coordinator.Transport.values().contains(StudioBox25Coordinator.Transport.ADB))
    }

    @Test fun coordinatorExposesFASTBOOT() {
        assertTrue(StudioBox25Coordinator.Transport.values().contains(StudioBox25Coordinator.Transport.FASTBOOT))
    }

    @Test fun coordinatorExposesROOT() {
        assertTrue(StudioBox25Coordinator.Transport.values().contains(StudioBox25Coordinator.Transport.ROOT))
    }

    @Test fun usbDisconnectRejectsOldGeneration() {
        val e=SerialBleConnectionEngine(BluetoothAuthorization()); val g=e.detectUsbSerial("usb"); assertTrue(e.permission(g)); assertTrue(e.connecting(g)); assertTrue(e.markUsbSerialTransportReady(g)); e.disconnect(); assertFalse(e.markUsbSerialTransportReady(g)); assertEquals(SerialBleConnectionEngine.State.Disconnected,e.currentState())
    }

    @Test fun usbRevocationRemovesAuthorization() {
        val e=SerialBleConnectionEngine(BluetoothAuthorization()); val g=e.detectUsbSerial("usb"); e.permission(g); e.connecting(g); e.markUsbSerialTransportReady(g); assertTrue(e.authorizeUsbSerial(g,true)); e.revokeUsbSerial(g); assertEquals(SerialBleConnectionEngine.State.TransportReady,e.currentState())
    }

    @Test fun usbPermissionCannotBeSkipped() {
        val e=SerialBleConnectionEngine(BluetoothAuthorization()); val g=e.detectUsbSerial("usb"); assertFalse(e.connecting(g)); assertFalse(e.markUsbSerialTransportReady(g))
    }

    @Test fun deadlineResultDoesNotInventBytes() {
        val r=SerialConsoleManager.ExchangeResult(0,byteArrayOf(),false,SerialConsoleManager.ResponseEnd.TIMEOUT,true); assertEquals(0,r.rxBytes); assertFalse(r.txSucceeded); assertTrue(r.deliveryUncertain); assertEquals(SerialConsoleManager.ResponseEnd.TIMEOUT,r.end)
    }

    @Test fun cancelResultDoesNotInventBytes() {
        val r=SerialConsoleManager.ExchangeResult(0,byteArrayOf(),false,SerialConsoleManager.ResponseEnd.CANCELLED,true); assertEquals(0,r.rxBytes); assertFalse(r.txSucceeded); assertTrue(r.deliveryUncertain); assertEquals(SerialConsoleManager.ResponseEnd.CANCELLED,r.end)
    }

    @Test fun permissionLossResultDoesNotInventBytes() {
        val r=SerialConsoleManager.ExchangeResult(0,byteArrayOf(),false,SerialConsoleManager.ResponseEnd.DISCONNECTED,true); assertEquals(0,r.rxBytes); assertFalse(r.txSucceeded); assertTrue(r.deliveryUncertain); assertEquals(SerialConsoleManager.ResponseEnd.DISCONNECTED,r.end)
    }

    @Test fun bleInvalidationRejectsLateCallback() {
        val e=SerialBleConnectionEngine(BluetoothAuthorization()); val g=e.detect("00:11:22:33:44:55"); assertTrue(e.invalidateOutstandingWrites(g)); assertFalse(e.permission(g)); assertNull(e.activeWrite(g))
    }

    @Test fun bleCannotAuthorizeWithoutReadyTransport() {
        val e=SerialBleConnectionEngine(BluetoothAuthorization()); val g=e.detect("00:11:22:33:44:55"); assertFalse(e.authorizationGranted(g)); assertFalse(e.enqueue(g,byteArrayOf(1),{_,_,_->true},{ }))
    }

    @Test fun bridgeAloneCannotConfirm() {
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY, candidate().state); assertTrue(candidate().isCp210xBridge)
    }

    @Test fun version_explicitModelAndFirmware() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(true, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_echoOnly() {
        val t=candidate(); val result=exchange(t, "custom CheckVersion", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_genericVersion() {
        val t=candidate(); val result=exchange(t, "Firmware: 1.2.3", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_wrongModel() {
        val t=candidate(); val result=exchange(t, "Model: Other\nFirmware: 1.2.3", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_duplicateModel() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nModel: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_timeout() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.TIMED_OUT, true, false, SerialConsoleManager.ResponseEnd.TIMEOUT); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_uncertainDelivery() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.COMPLETED, true, true, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_failedTx() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.COMPLETED, false, false, SerialConsoleManager.ResponseEnd.IDLE); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    @Test fun version_truncated() {
        val t=candidate(); val result=exchange(t, "Model: W960T MG12 Zigbee\nFirmware: 1.2.3", CommandResponseState.COMPLETED, true, false, SerialConsoleManager.ResponseEnd.LIMIT); assertEquals(false, W960ThermostatEngine().identifyVersion(t,result).state==W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE)
    }

    // 62-byte RX fixture transcribed from the physical W960T UART capture;
    // remaining examples are intentionally malformed synthetic variants.
    private val capturedVersion = "custom CheckVersion A1017B3003 ([ATEdone)]\r\nW960T_MG12_ZB_app>"
    private fun capturedMatch(s:String=capturedVersion,command:String="Custom CheckVersion",
        protocol:DiscoveryTransport=DiscoveryTransport.USB_SERIAL) =
        ProtocolResponseValidator().validate(command,s.toByteArray(Charsets.US_ASCII),protocol)
    private fun capturedTarget(s:String=capturedVersion,
        end:SerialConsoleManager.ResponseEnd=SerialConsoleManager.ResponseEnd.IDLE,
        uncertain:Boolean=false, tx:Boolean=true):W960Target {
        val t=candidate()
        return W960ThermostatEngine().identifyVersion(t,
            exchange(t,s,CommandResponseState.COMPLETED,tx,uncertain,end))
    }

    @Test fun physicalW960VersionCaptureValidates() {
        assertEquals(62,capturedVersion.toByteArray(Charsets.US_ASCII).size)
        val match=checkNotNull(capturedMatch())
        assertEquals(ProtocolResponseValidator.Signature.W960_VERSION,match.signature)
        assertEquals("A1017B3003",match.value)
        val digest=java.security.MessageDigest.getInstance("SHA-256")
            .digest(capturedVersion.toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(digest,match.responseSha256)
    }
    @Test fun physicalW960VersionPromotesOnlyLiveCandidate() {
        val t=capturedTarget()
        assertEquals(W960TargetState.CONFIRMED_W960T_MG12_ZIGBEE,t.state)
        assertEquals("A1017B3003",t.firmwareVersion)
        assertEquals(t.binding!!.connectionSession,t.evidence.single().session)
        assertEquals(capturedMatch()!!.responseSha256,t.evidence.single().responseDigest)
    }
    @Test fun physicalW960VersionRejectsMissingPrompt() {
        val raw=capturedVersion.substringBefore("\r\n")
        assertNull(capturedMatch(raw))
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(raw).state)
    }
    @Test fun physicalW960VersionRejectsWrongPrompt() {
        val raw=capturedVersion.replace("W960T_MG12_ZB_app>","other_app>")
        assertNull(capturedMatch(raw))
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(raw).state)
    }
    @Test fun physicalW960VersionRejectsMissingAcknowledgement() {
        val raw=capturedVersion.replace(" ([ATEdone)]","")
        assertNull(capturedMatch(raw))
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(raw).state)
    }
    @Test fun physicalW960VersionRejectsFailureAcknowledgement() {
        val raw=capturedVersion.replace("ATEdone","ATEfail")
        assertNull(capturedMatch(raw))
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(raw).state)
    }
    @Test fun physicalW960VersionRejectsInvalidVersion() {
        val raw=capturedVersion.replace("A1017B3003","ERROR")
        assertNull(capturedMatch(raw))
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(raw).state)
    }
    @Test fun physicalW960VersionRejectsDuplicateOrMixedFrames() {
        listOf(capturedVersion+"\r\n"+capturedVersion,"error\r\n"+capturedVersion,
            capturedVersion+"\r\nunexpected").forEach {
            assertNull(capturedMatch(it))
            assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(it).state)
        }
    }
    @Test fun physicalW960VersionRejectsResponseForOtherCommand() {
        assertNull(capturedMatch(command="Custom readSN"))
        assertNull(capturedMatch(command="Custom usbConfigGet"))
    }
    @Test fun physicalW960VersionRejectsUncertainOrFailedDelivery() {
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(uncertain=true).state)
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(tx=false).state)
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,capturedTarget(end=SerialConsoleManager.ResponseEnd.LIMIT).state)
    }
    @Test fun physicalW960VersionRejectsStaleSession() {
        val old=candidate()
        val newer=candidate()
        val result=exchange(old,capturedVersion,CommandResponseState.COMPLETED,true,false,SerialConsoleManager.ResponseEnd.IDLE)
        assertEquals(W960TargetState.SERIAL_BRIDGE_ONLY,W960ThermostatEngine().identifyVersion(newer,result).state)
    }
    @Test fun physicalW960VersionDoesNotAuthorizeConfiguration() {
        val t=capturedTarget()
        assertEquals(W960ConfigDecision.BLOCKED,W960ThermostatEngine().setpointDecision(t,
            W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS),null))
        assertThrows(IllegalArgumentException::class.java){
            W960ThermostatEngine().prepareDiagnostic(t,"custom setTemperature")
        }
    }

    @Test fun bridgeSetpointBlocked() {
        assertEquals(W960ConfigDecision.BLOCKED,W960ThermostatEngine().setpointDecision(candidate(),W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS),null))
    }

    @Test fun confirmedSetpointWithoutBoundsBlocked() {
        val t=candidate(); val confirmed=W960ThermostatEngine().identifyVersion(t,exchange(t,"Model: W960T MG12 Zigbee\nFirmware: 1.2",CommandResponseState.COMPLETED,true,false,SerialConsoleManager.ResponseEnd.IDLE)); assertEquals(W960ConfigDecision.BLOCKED,W960ThermostatEngine().setpointDecision(confirmed,W960SetpointProposal(20.0,25.0,W960Unit.CELSIUS),null))
    }

    @Test fun bridgeCannotPrepareConfiguration() {
        assertThrows(IllegalArgumentException::class.java){W960ThermostatEngine().prepareDiagnostic(candidate(),"custom setTemperature")}
    }

    @Test fun nativeCountsAreUnavailableNotZero() {
        val r=CommandCenterEngine.NativeCommandResult(exchange(candidate(),"",CommandResponseState.COMPLETED,true,false,SerialConsoleManager.ResponseEnd.IDLE).response); assertNull(r.transmittedByteCount); assertNull(r.receivedByteCount); assertNull(r.ascii); assertNull(r.hex)
    }

    @Test fun serialCapturedCountIsActual() {
        val r=exchange(candidate(),"abc",CommandResponseState.COMPLETED,true,false,SerialConsoleManager.ResponseEnd.IDLE); assertEquals(3,r.receivedByteCount); assertEquals("61 62 63",r.hex)
    }

    @Test fun offlineCapabilityDistinctFromReady() {
        assertNotEquals(StudioBox25Coordinator.Capability.OFFLINE_ONLY,StudioBox25Coordinator.Capability.USB_SERIAL_READY); assertNotEquals(StudioBox25Coordinator.Capability.BLE_PERMISSION_MISSING,StudioBox25Coordinator.Capability.BLE_READY)
    }
}
