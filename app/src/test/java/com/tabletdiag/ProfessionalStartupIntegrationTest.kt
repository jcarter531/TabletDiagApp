package com.tabletdiag

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Route/controller contracts plus source-level checks of Android-only mounting.
 * Physical device, rendering and lifecycle acceptance still require a tablet.
 */
class ProfessionalStartupIntegrationTest {
    private fun source(name: String): String {
        val path = "src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(path), File("app", path)).first { it.isFile }.readText()
    }
    private fun assertContains(source: String, vararg fragments: String) {
        fragments.forEach { assertTrue("Missing integration: $it", source.contains(it)) }
    }

    @Test fun allEightDestinationsHaveUniqueRoundTripRoutes() {
        val destinations = ProfessionalDestination.values()
        assertEquals(8, destinations.size)
        assertEquals(8, destinations.map(::professionalPageForDestination).toSet().size)
        destinations.forEach {
            assertEquals(it, professionalDestinationForPage(professionalPageForDestination(it)))
        }
    }

    @Test fun everyLegacyScreenRemainsAddressable() {
        listOf("Dashboard","Intelligence","USB","BLE","Files","Tools","Root","Export",
            "Reports","Workspace","Discovery","Command Center","W960T","Memory Explorer",
            "Session History","Health Center","Settings","USB Control").forEach {
            assertNotNull(it, professionalDestinationForPage(it))
        }
    }

    @Test fun professionalToolsDoesNotShadowGuardedNativeTools() {
        assertEquals("Professional Tools", professionalPageForDestination(ProfessionalDestination.TOOLS))
        assertEquals("Tools", professionalToolPage(ProfessionalToolRoute.ADB_FASTBOOT))
        assertEquals(ProfessionalDestination.TOOLS, professionalDestinationForPage("Tools"))
    }

    @Test fun invalidPageIsNotAddressable() {
        assertNull(professionalDestinationForPage("unknown fixture"))
        assertNull(professionalDestinationForPage(""))
    }

    @Test fun allToolRoutesResolveToReachableHostPages() {
        val history = mutableListOf<String>()
        val b = professionalHostToolBindings({history.add(it)}, {})
        ProfessionalToolRoute.values().forEach { route ->
            history.clear()
            assertTrue(route.name, b.has(route))
            assertTrue(b.open(route))
            assertEquals(listOf(professionalToolPage(route)), history)
            assertNotNull(professionalDestinationForPage(history.single()))
        }
    }

    @Test fun scannerRefreshesOnceThenOpensInventory() {
        val actions = mutableListOf<String>()
        val b = professionalHostToolBindings({actions.add(it)}, {actions.add("refresh")})
        assertTrue(actions.isEmpty())
        assertTrue(b.open(ProfessionalToolRoute.SCANNER))
        assertEquals(listOf("refresh", "Devices"), actions)
    }

    @Test fun recoveryOpensHealthWithoutRunningScanOrRepair() {
        val actions = mutableListOf<String>()
        val b = professionalHostToolBindings({actions.add(it)}, {actions.add("refresh")})
        assertTrue(b.open(ProfessionalToolRoute.RECOVERY))
        assertEquals(listOf("Health Center"), actions)
    }

    @Test fun serialAndAdbFiltersUseActualInterfaceType() {
        val serial = ProfessionalDeviceRow("s","Bridge","USB serial","USB","Attached")
        val adb = ProfessionalDeviceRow("a","Android","Android ADB","USB","Attached")
        assertTrue(professionalDeviceMatches(serial,"Serial"))
        assertFalse(professionalDeviceMatches(serial,"ADB/Fastboot"))
        assertTrue(professionalDeviceMatches(adb,"ADB/Fastboot"))
        assertTrue(professionalDeviceMatches(adb,"USB"))
        assertFalse(professionalDeviceMatches(adb,"Bluetooth"))
    }

    @Test fun bluetoothAdvertisementDoesNotMatchUnrelatedTransport() {
        val row = ProfessionalDeviceRow("b","Advertiser","BLE advertisement","Bluetooth","Observed in scan","-50 dBm")
        assertTrue(professionalDeviceMatches(row,"All devices"))
        assertTrue(professionalDeviceMatches(row,"Bluetooth"))
        assertFalse(professionalDeviceMatches(row,"Ethernet"))
        assertFalse(professionalDeviceMatches(row,"USB"))
    }

    @Test fun startupUsesProfessionalThemeAndOneSharedHost() {
        val s = source("MainActivity")
        assertContains(s,"setContent {","StudioBoxProfessionalTheme {","StudioBoxProfessionalLogo(Modifier.size(144.dp))",
            "sharedSessionController=sessionController","sharedCoordinator=coordinator",
            "sharedIntelligenceCoordinator=intelligenceCoordinator","onBluetoothStatusAction=bluetoothAction")
        assertEquals(1, Regex("DashboardScreen\\(").findAll(s).count())
        assertFalse(s.contains("StudioBoxEmblem("))
    }

    @Test fun hostMountsAllEightProfessionalScreens() {
        val s = source("DashboardScreen")
        assertContains(s,"StudioBoxProfessionalShell(","ProfessionalDashboard(","ProfessionalDevices(",
            "ProfessionalTools(","ProfessionalWorkspace(","ProfessionalActivity(","ProfessionalHealthCenter(",
            "ProfessionalReports(","ProfessionalSettings(","onSelect={navigate(professionalPageForDestination(it))}")
    }

    @Test fun actualInventoryAndStaleScanGuardsRemainBound() {
        val s = source("DashboardScreen")
        assertContains(s,"hw.devices()","hw.usb.hasPermission(d)","scanEngine.scanResult(token,mac,result.rssi)",
            "scanToken==token","record?.manufacturerSpecificData","record?.serviceUuids",
            "onInspect=::inspectProfessionalDevice","Device observation expired; refresh inventory")
    }

    @Test fun activityUsesBoundedSanitizedHistoryAndExistingExport() {
        assertContains(source("DashboardScreen"),"coordinator.history.search(HistorySearchQuery(maxResults=200,maxScanBytes=8L*1024*1024))",
            ".map(::professionalHistoryEvent)","onSanitizedExport={navigate(\"Export\")}",
            "SessionHistoryWorkspace(coordinator)")
        assertContains(source("SessionHistoryEngine"),"sanitizeForExport(line)")
    }

    @Test fun persistentDisarmAndGuardedLegacyConfirmationRemainBound() {
        val s = source("DashboardScreen")
        assertContains(s,"onDisarm=::disarmDashboard","WriteGate.disarm(); armed=false",
            "clearPendingConfirmations()","sessionController.disarmAndRevoke","Confirmation.issue",
            "writer.write(hw,d","coordinator.sendSerial(checkNotNull(shared),bytes,token)")
        val shell = source("StudioBoxProfessionalShell")
        assertFalse(shell.contains("WriteGate.arm("))
        assertFalse(shell.contains("Confirmation.issue("))
    }

    @Test fun globalDisarmRevokesCoordinatorOwnedBleAndStandaloneGate() {
        val dashboard = source("DashboardScreen").substringAfter("fun disarmDashboard(){")
            .substringBefore("// The professional pages")
        assertContains(dashboard,"WriteGate.disarm()", "coordinator.disarmWrites()",
            "serial.disarmBluetooth()", "bleArmed=false", "clearPendingConfirmations()",
            "sessionController.disarmAndRevoke")
        val coordinator = source("StudioBox25Coordinator").substringAfter("@Synchronized fun disarmWrites()")
            .substringBefore("/** Call from the USB detach receiver")
        assertContains(coordinator,"WriteGate.disarm()", "if (bleAddress != null) reset()")
        assertContains(source("StudioBox25Coordinator"),"serialOwner = null", "owner?.close()")
        assertContains(source("SerialConsoleManager"),"if (gatt != null) close() else bleAuthorization.disarm()")
    }

    @Test fun shellDisarmAlsoRevokesBothExternalGatesAndPreservesIntelligence() {
        val shell = source("StudioBox30ShellController").substringAfter("suspend fun onDisarmRequested()")
            .substringBefore("suspend fun onDisconnectRequested()")
        assertContains(shell,"WriteGate.disarm()", "coordinator.disarmWrites()",
            "sessionController.disarmAndRevoke")
        assertFalse(shell.contains("intelligenceCoordinator.cancel()"))
        assertFalse(shell.contains("coordinator.reset()"))
    }

    @Test fun queuedBleArmRetainsTheConfirmedScopeNotAReplacementSession() {
        assertContains(source("DashboardScreen"),"val target=bleTarget;val expected=shared;task",
            "coordinator.armBle(checkNotNull(expected))")
        val coordinator = source("StudioBox25Coordinator").substringAfter("@Synchronized fun armBle(expected: Scope)")
            .substringBefore("@Synchronized fun revokeSerial")
        assertContains(coordinator,"check(current(expected))", "checkNotNull(serialOwner).armBluetooth(address)")
    }

    @Test fun passiveHealthStartupAndUnknownMetricsRemainExplicit() {
        assertContains(source("DashboardScreen"),"LaunchedEffect(professionalHealthController){refreshProfessionalHealth(false)}",
            "s.uncertainInFlightOperationId!=null","professionalRows.size,null,null,null",
            "Hardware certification: pending","onIncidentDetails={detailIncidentId=it}")
    }

    @Test fun bleSignalStrongAndGoodBoundaries() {
        assertEquals(4, professionalBleSignalBars(-55))
        assertEquals(3, professionalBleSignalBars(-56))
        assertEquals(3, professionalBleSignalBars(-70))
    }
    @Test fun bleSignalFairAndWeakBoundaries() {
        assertEquals(2, professionalBleSignalBars(-71))
        assertEquals(2, professionalBleSignalBars(-85))
        assertEquals(1, professionalBleSignalBars(-86))
        assertEquals(1, professionalBleSignalBars(-127))
    }
    @Test fun absentAndInvalidRssiNeverFabricateBars() {
        assertNull(professionalBleSignalBars(null))
        assertNull(professionalBleSignalBars(127))
        assertNull(professionalBleSignalBars(-128))
        assertNull(professionalBleSignalBars(Int.MAX_VALUE))
    }
    @Test fun bluetoothSelectionUsesObservedAddressWithoutManualEntry() {
        val mac = "10:20:30:40:50:60"
        assertEquals(mac, professionalBleConnectAddress(mac,listOf(mac),false))
    }
    @Test fun bluetoothSelectionRejectsStaleAndUnknownAddress() {
        val mac = "10:20:30:40:50:60"
        assertNull(professionalBleConnectAddress(mac,emptyList(),false))
        assertNull(professionalBleConnectAddress(mac,listOf("10:20:30:40:50:61"),false))
    }
    @Test fun manualBluetoothAddressRemainsExplicitlyAvailable() {
        val mac = "10:20:30:40:50:60"
        assertEquals(mac,professionalBleConnectAddress(mac,emptyList(),true))
    }
    @Test fun bluetoothSelectionNormalizesAddressWithoutInventingTarget() {
        assertEquals("AA:BB:CC:DD:EE:FF",professionalBleConnectAddress(
            " aa:bb:cc:dd:ee:ff ",listOf("AA:BB:CC:DD:EE:FF"),false))
    }
    @Test fun manualAddressRejectsMalformedAndBlankTargets() {
        for (value in listOf("", "unknown", "AA:BB:CC:DD:EE", "AA:BB:CC:DD:EE:GG"))
            assertNull(professionalBleConnectAddress(value,emptyList(),true))
    }
    @Test fun professionalDeviceRssiDoesNotInferConnection() {
        val row = ProfessionalDeviceRow("b","Advertiser","BLE advertisement","Bluetooth","Observed in scan",
            advertisementRssiDbm=-65)
        assertEquals(3, professionalBleSignalBars(row.advertisementRssiDbm))
        assertEquals("Observed in scan",row.status)
        assertNull(ProfessionalDeviceRow("u","USB","Serial","USB","Attached").advertisementRssiDbm)
    }
    @Test fun bleSignalAndListSelectionAreWiredToActualScanRows() {
        val s = source("DashboardScreen")
        assertContains(s,"advertisementRssiDbm=row.rssi","ProfessionalBleSignal(row.rssi)",
            "address=row.address;showManualBleAddress=false;stopScan()","if(showManualBleAddress)OutlinedTextField",
            "professionalBleConnectAddress(address,scanRows.map{it.address},showManualBleAddress)",
            "requestBle(\"connect:\"+current)","scanEngine.scanResult(token,mac,result.rssi)")
        assertContains(source("ProfessionalDevices"),"professionalBleSignalBars(rssi)","device.advertisementRssiDbm")
    }
}
