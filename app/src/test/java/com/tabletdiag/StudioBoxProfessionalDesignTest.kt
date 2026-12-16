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
}
