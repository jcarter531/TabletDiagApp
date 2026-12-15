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
