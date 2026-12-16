package com.tabletdiag

import androidx.compose.ui.graphics.Color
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
}
