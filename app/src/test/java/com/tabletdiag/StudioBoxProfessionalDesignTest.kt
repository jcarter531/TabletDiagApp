package com.tabletdiag

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class StudioBoxProfessionalDesignTest {
    private val t = StudioBoxProfessionalTokens
    @Test fun backgroundIsNavy() { assertEquals(Color(0xFF080F1C), t.Background) }
    @Test fun accentIsBlue() { assertEquals(Color(0xFF3989FF), t.Accent) }
    @Test fun sidebarDistinctFromBackground() { assertNotEquals(t.Background, t.Sidebar) }
    @Test fun panelDistinctFromBackground() { assertNotEquals(t.Background, t.Panel) }
    @Test fun raisedPanelDistinct() { assertNotEquals(t.Panel, t.RaisedPanel) }
    @Test fun selectedDistinct() { assertNotEquals(t.Sidebar, t.Selected) }
    @Test fun textHierarchyDistinct() { assertNotEquals(t.TextPrimary, t.TextSecondary) }
    @Test fun sidebarProportion() { assertEquals(0.21f, t.SidebarFraction, 0.001f) }
    @Test fun sidebarBounds() { assertTrue(t.SidebarMinimum.value < t.SidebarMaximum.value) }
    @Test fun touchTargetMinimum() { assertTrue(t.MinimumTouchTarget.value >= 48f) }
    @Test fun panelSpacingPositive() { assertTrue(t.PanelGap.value > 0f && t.PanelPadding.value > 0f) }
    @Test fun panelRadiusPositive() { assertTrue(t.PanelRadius.value > 0f) }
    @Test fun operationalMapping() { assertEquals(t.Operational, professionalStatusColor(ProfessionalStatus.OPERATIONAL)) }
    @Test fun warningMapping() { assertEquals(t.Warning, professionalStatusColor(ProfessionalStatus.WARNING)) }
    @Test fun faultMapping() { assertEquals(t.Fault, professionalStatusColor(ProfessionalStatus.FAULT)) }
    @Test fun unavailableMapping() { assertEquals(t.Unavailable, professionalStatusColor(ProfessionalStatus.UNAVAILABLE)) }
    @Test fun statusColorsDistinct() { assertEquals(4, ProfessionalStatus.values().map(::professionalStatusColor).toSet().size) }
    @Test fun typographyHierarchy() { assertTrue(t.Typography.headlineLarge.fontSize.value > t.Typography.bodyMedium.fontSize.value) }
    @Test fun headerHeight() { assertTrue(t.HeaderHeight.value >= t.MinimumTouchTarget.value) }
    @Test fun borderWidth() { assertEquals(1f, t.BorderWidth.value, 0.001f) }

    private fun savedProfile(
        model:String?, runtime:VerifiedRuntimeIdentity?=null
    ): DeviceIntelligenceDatabase.Snapshot {
        val target=IntelligenceTarget("fixture",model,null,IntelligenceConfidence.Candidate)
        val profile=HardwareIntelligenceProfile(null,null,target,null,null)
        return DeviceIntelligenceDatabase.Snapshot(DeviceIntelligenceRecord(
            "fixture",null,profile,emptyList(),java.time.Instant.EPOCH,runtimeIdentity=runtime),null)
    }
    @Test fun everyActiveWorkspaceHasGuidance() {
        listOf("Dashboard","Intelligence","USB","BLE","Files","Tools","Root","Export","Reports",
            "Workspace","Discovery","Command Center","W960T","Memory Explorer","Session History",
            "Health Center","Settings","USB Control").forEach { page ->
            assertTrue(page, !professionalWorkspaceGuidance(page).isNullOrBlank())
        }
    }
    @Test fun unknownWorkspaceDoesNotInventGuidance() {
        assertNull(professionalWorkspaceGuidance("Unknown fixture"))
    }
    @Test fun bridgeGuidanceDoesNotVerifyTarget() {
        assertTrue(professionalWorkspaceGuidance("USB")!!.contains("bridge is not the target device"))
    }
    @Test fun usbControlGuidancePreservesConfirmation() {
        assertTrue(professionalWorkspaceGuidance("USB Control")!!.contains("confirmation are mandatory"))
    }
    @Test fun reportsGuidancePreservesUnknownOutcome() {
        assertTrue(professionalWorkspaceGuidance("Reports")!!.contains("Unknown outcomes remain unknown"))
    }
    @Test fun missingSavedProfileIsUnavailable() {
        assertEquals("No saved profile available",professionalSavedProfileLabel(null))
    }
    @Test fun storedDirectModelRequiresRevalidation() {
        assertEquals("Fixture Model • saved metadata, revalidation required",
            professionalSavedProfileLabel(savedProfile("Fixture Model")))
    }
    @Test fun historicalRuntimeModelNeverProvesCurrentIdentity() {
        val runtime=VerifiedRuntimeIdentity("Historical Model","1.0","a".repeat(64),
            java.time.Instant.EPOCH,java.util.UUID(0L,1L))
        val label=professionalSavedProfileLabel(savedProfile("Descriptor Model",runtime))
        assertEquals("Historical Model • saved metadata, revalidation required",label)
        assertFalse(label.contains(runtime.serialOrNodeFingerprint))
    }
    @Test fun bridgeOnlyProfileDoesNotMislabelAdapterAsTarget() {
        val bridge=IntelligenceTarget("bridge","USB UART",null,IntelligenceConfidence.Candidate)
        val profile=HardwareIntelligenceProfile(bridge,null,null,0x10c4,0xea60)
        val snapshot=DeviceIntelligenceDatabase.Snapshot(DeviceIntelligenceRecord(
            "bridge",null,profile,emptyList(),java.time.Instant.EPOCH),null)
        assertEquals("Saved profile • revalidation required",professionalSavedProfileLabel(snapshot))
    }
    @Test fun profileLabelBoundsDescriptorAndHandlesMissingModel() {
        assertEquals("Saved profile • revalidation required",professionalSavedProfileLabel(savedProfile(null)))
        val long="X".repeat(160)
        assertEquals("X".repeat(80)+" • saved metadata, revalidation required",
            professionalSavedProfileLabel(savedProfile(long)))
    }

    @Test fun professionalTextMeetsMinimumContrastOnDarkSurfaces() {
        val backgrounds = listOf(t.Background, t.Sidebar, t.Panel, t.RaisedPanel)
        val foregrounds = listOf(t.TextPrimary, t.TextSecondary, t.Unavailable)
        backgrounds.forEach { bg ->
            foregrounds.forEach { fg ->
                val ratio = (fg.luminance() + 0.05f) / (bg.luminance() + 0.05f)
                assertTrue("Insufficient contrast: $ratio", ratio >= 4.5f)
            }
        }
    }
    @Test fun dashboardUsesFourColumnsAtWideContentWidth() {
        assertEquals(4, professionalDashboardColumns(640f, 1f))
        assertEquals(4, professionalDashboardColumns(1000f, 1f))
    }
    @Test fun dashboardUsesTwoColumnsAtMediumContentWidth() {
        assertEquals(2, professionalDashboardColumns(320f, 1f))
        assertEquals(2, professionalDashboardColumns(639f, 1f))
    }
    @Test fun dashboardUsesOneColumnOnNarrowContentWidth() {
        assertEquals(1, professionalDashboardColumns(319f, 1f))
    }
    @Test fun dashboardReducesColumnsForLargeSystemFonts() {
        assertEquals(2, professionalDashboardColumns(640f, 1.5f))
        assertEquals(1, professionalDashboardColumns(400f, 2f))
        assertEquals(4, professionalDashboardColumns(640f, 0.85f))
    }
    @Test fun transportLabelsAreReadableWithoutImplyingVerifiedIdentity() {
        assertEquals("Offline only", professionalCapabilityLabel("OFFLINE_ONLY"))
        assertEquals("USB attached · unverified", professionalCapabilityLabel("USB_CONNECTED_UNVERIFIED"))
        assertEquals("USB permission required", professionalCapabilityLabel("USB_PERMISSION_MISSING"))
        assertEquals("USB serial ready", professionalCapabilityLabel("USB_SERIAL_READY"))
        assertEquals("Bluetooth ready", professionalCapabilityLabel("BLE_READY"))
        assertEquals("Bluetooth connecting", professionalCapabilityLabel("BLE_CONNECTING"))
        assertEquals("Bluetooth permission required", professionalCapabilityLabel("BLE_PERMISSION_MISSING"))
        assertEquals("Unknown capability", professionalCapabilityLabel("Unknown capability"))
    }
    @Test fun sessionLabelsDistinguishConnectionAndAuthorization() {
        assertEquals("Disconnected", professionalConnectionLabel(CentralConnectionState.DISCONNECTED))
        assertEquals("Connected", professionalConnectionLabel(CentralConnectionState.CONNECTED))
        assertEquals("Fault detected", professionalConnectionLabel(CentralConnectionState.FAULTED))
        assertEquals("Disarmed", professionalAuthorizationLabel(CentralAuthorizationState.DISARMED))
        assertEquals("Armed", professionalAuthorizationLabel(CentralAuthorizationState.ARMED))
        assertEquals("Revoked", professionalAuthorizationLabel(CentralAuthorizationState.REVOKED))
    }
    private fun designSource(name: String): String {
        val path = "src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(path), File("app", path)).first { it.isFile }.readText()
    }
    @Test fun darkThemeAndPanelsProvideReadableDefaultContentColor() {
        assertTrue(designSource("StudioBoxProfessionalTheme").contains("LocalContentColor provides t.TextPrimary"))
        assertTrue(designSource("StudioBoxProfessionalComponents").contains("LocalContentColor provides t.TextPrimary"))
    }
    @Test fun dashboardUsesResponsiveRowsRatherThanHorizontalMetricScroll() {
        val dashboard = designSource("ProfessionalDashboard")
        assertTrue(dashboard.contains("professionalDashboardColumns(maxWidth.value, fontScale)"))
        assertTrue(dashboard.contains("Modifier.weight(1f).fillMaxHeight()"))
        assertFalse(dashboard.contains("horizontalScroll"))
        assertTrue(designSource("StudioBoxProfessionalComponents").contains("measuredValue ?: \"Unavailable\""))
    }

    @Test fun sharedMetricGridUsesOneRowOnWideTablets() {
        assertEquals(listOf(5), professionalMetricRowSizes(5, 800f, 1f))
        assertEquals(listOf(4), professionalMetricRowSizes(4, 640f, 1f))
    }
    @Test fun sharedMetricGridBalancesOddCardCounts() {
        assertEquals(listOf(3, 2), professionalMetricRowSizes(5, 640f, 1f))
        assertEquals(listOf(2, 2, 1), professionalMetricRowSizes(5, 320f, 1f))
    }
    @Test fun sharedMetricGridWrapsForNarrowScreensAndLargeFonts() {
        assertEquals(listOf(1, 1, 1, 1), professionalMetricRowSizes(4, 319f, 1f))
        assertEquals(listOf(2, 2), professionalMetricRowSizes(4, 640f, 1.5f))
        assertEquals(listOf(1, 1, 1, 1, 1), professionalMetricRowSizes(5, 480f, 2f))
    }
    @Test fun sharedMetricGridNeverDropsMetrics() {
        assertEquals(emptyList<Int>(), professionalMetricRowSizes(0, 500f, 1f))
        for (count in 1..12) {
            for (width in listOf(100f, 319f, 320f, 639f, 640f, 960f)) {
                val plan = professionalMetricRowSizes(count, width, 1.4f)
                assertTrue(plan.all { it > 0 })
                assertEquals(count, plan.sum())
                assertTrue(plan.maxOrNull()!! - plan.minOrNull()!! <= 1)
            }
        }
    }
    @Test fun activityReportsAndHealthUseResponsiveMetricGrid() {
        listOf("ProfessionalActivity", "ProfessionalReports", "ProfessionalHealthCenter").forEach { screen ->
            val source = designSource(screen)
            assertTrue(screen, source.contains("ProfessionalMetricGrid(listOf("))
            assertFalse(screen, source.contains("ProfessionalMetric("))
        }
    }

    @Test fun compactNavigationUsesMenuBelowTabletBreakpoint() {
        assertTrue(professionalUsesCompactNavigation(640f))
        assertTrue(professionalUsesCompactNavigation(759f))
        assertFalse(professionalUsesCompactNavigation(760f))
        assertFalse(professionalUsesCompactNavigation(1280f))
    }
    @Test fun compactAndWideNavigationShareSearchResults() {
        assertEquals(ProfessionalDestination.values().toList(), professionalMatchingDestinations(" "))
        assertEquals(listOf(ProfessionalDestination.REPORTS), professionalMatchingDestinations(" REPORTS "))
        assertEquals(listOf(ProfessionalDestination.HEALTH), professionalMatchingDestinations("health"))
        assertTrue(professionalMatchingDestinations("no such workspace").isEmpty())
    }
    @Test fun toolGridRespondsToWidthAndFontScale() {
        assertEquals(3, professionalToolColumns(840f, 1f))
        assertEquals(2, professionalToolColumns(600f, 1f))
        assertEquals(1, professionalToolColumns(479f, 1f))
        assertEquals(2, professionalToolColumns(840f, 1.5f))
        assertEquals(1, professionalToolColumns(600f, 2f))
    }
    @Test fun compactHeaderPreservesSearchNavigationAndBluetoothCallback() {
        val bars = designSource("ProfessionalShellBars")
        val shell = designSource("StudioBoxProfessionalShell")
        assertTrue(bars.contains("DropdownMenu(expanded = expanded"))
        assertTrue(bars.contains("professionalMatchingDestinations(query)"))
        assertTrue(bars.contains("onSelect(destination); closeMenu()"))
        assertTrue(bars.contains("TextButton(onClick = onBluetoothAction"))
        assertTrue(shell.contains("ProfessionalCompactNavigationBar(selected, onSelect, query"))
    }
    @Test fun deviceAndWorkspaceLayoutsRespectFontScaleAndReadableState() {
        val devices = designSource("ProfessionalDevices")
        val workspace = designSource("ProfessionalWorkspace")
        assertTrue(devices.contains("FilterChip(selected = option == filter"))
        assertTrue(devices.contains("maxWidth.value / fontScale >= 720f"))
        assertTrue(workspace.contains("maxWidth.value / fontScale >= 840f"))
        assertTrue(workspace.contains("professionalAuthorizationLabel(snapshot.authorizationState)"))
        assertTrue(workspace.contains("snapshot.sessionId.ifBlank"))
    }
    @Test fun selectedFilterThemeMatchesProfessionalBlue() {
        val theme = designSource("StudioBoxProfessionalTheme")
        assertTrue(theme.contains("secondaryContainer = t.Selected"))
        assertTrue(theme.contains("onSecondaryContainer = t.TextPrimary"))
    }
    @Test fun compactMenuFitsAvailableScreenWidth() {
        assertEquals(400, professionalCompactMenuWidth(640))
        assertEquals(336, professionalCompactMenuWidth(360))
        assertEquals(1, professionalCompactMenuWidth(24))
    }
    @Test fun compactMenuUsesTwoColumnsAtObservedLandscapeAndLargeText() {
        assertEquals(2, professionalCompactMenuColumns(400f, 1f))
        assertEquals(2, professionalCompactMenuColumns(400f, 1.3f))
        assertEquals(1, professionalCompactMenuColumns(400f, 1.5f))
        assertEquals(1, professionalCompactMenuColumns(280f, 1f))
    }
    @Test fun compactMenuRetainsAllDestinationsAndSearchWithoutDroppingOddResults() {
        val menu = designSource("ProfessionalShellBars")
        assertTrue(menu.contains("destinations.chunked(columns)"))
        assertTrue(menu.contains("repeat(columns - group.size)"))
        assertTrue(menu.contains("professionalMatchingDestinations(query)"))
        assertEquals(8, professionalMatchingDestinations("").size)
        assertEquals(ProfessionalDestination.values().toList(),
            professionalMatchingDestinations("").chunked(2).flatten())
    }
    @Test fun deviceSummaryFitsThreeCardsAtObservedCompactLandscapeWidth() {
        assertEquals(3, professionalDeviceSummaryColumns(608f, 1f))
        assertEquals(3, professionalDeviceSummaryColumns(540f, 1f))
        assertEquals(2, professionalDeviceSummaryColumns(539f, 1f))
    }
    @Test fun deviceSummaryAdaptsToNarrowWidthAndLargerFont() {
        assertEquals(2, professionalDeviceSummaryColumns(608f, 1.3f))
        assertEquals(2, professionalDeviceSummaryColumns(340f, 1f))
        assertEquals(1, professionalDeviceSummaryColumns(339f, 1f))
        assertEquals(1, professionalDeviceSummaryColumns(608f, 2f))
    }
    @Test fun compactDeviceSummaryRetainsRealInventoryAndBothCallbacks() {
        val devices = designSource("ProfessionalDevices")
        assertTrue(devices.contains("professionalDeviceSummaryColumns(maxWidth.value, fontScale)"))
        assertTrue(devices.contains("onScan?.invoke()"))
        assertTrue(devices.contains("onBluetoothScan?.invoke()"))
        assertTrue(devices.contains("ProfessionalMetric(\"Observed inventory\", devices?.size?.toString()"))
    }
}
