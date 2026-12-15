package com.tabletdiag

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StudioBoxDesignSystemTest {
    private fun palettes() = listOf(false, true).flatMap { dark ->
        StudioBoxAccentPreset.values().map { StudioBoxColorTokens(dark, it) }
    }
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x,y)+0.05f)/(minOf(x,y)+0.05f)
    }
    private fun checkBadge(b: StudioBoxBadgeColors) {
        assertEquals(1f,b.foreground.alpha,0f)
        assertEquals(1f,b.background.alpha,0f)
        assertTrue(contrast(b.foreground,b.background)>=4.5f)
    }
    private fun source(name: String): String {
        val relative = "src/main/java/com/tabletdiag/$name"
        return listOf(File(relative), File("app/$relative")).first { it.isFile }.readText()
    }
    @Test fun themeModes() {
        assertEquals(setOf("DARK_GRAPHITE","LIGHT_SLATE","SYSTEM_ADAPTIVE"), StudioBoxThemeMode.values().map { it.name }.toSet())
    }
    @Test fun accentPresets() {
        assertEquals(setOf("EMERALD_CORE","COBALT_LAB","AMBER_TELEMETRY","CYAN_SCOPE"), StudioBoxAccentPreset.values().map { it.name }.toSet())
    }
    @Test fun accentsDistinct() {
        for (dark in listOf(true,false)) assertEquals(4, StudioBoxAccentPreset.values().map { StudioBoxColorTokens(dark,it).accent }.toSet().size)
    }
    @Test fun accentContrast() { palettes().forEach { checkBadge(StudioBoxBadgeColors(it.onAccent,it.accent)) } }
    @Test fun surfaceContrast() { palettes().forEach { checkBadge(StudioBoxBadgeColors(it.platinum,it.slatePanel)) } }
    @Test fun backgroundContrast() { palettes().forEach { checkBadge(StudioBoxBadgeColors(it.platinum,it.midnight)) } }
    @Test fun healthCoverage() {
        assertEquals(16,EngineHealthState.values().size)
        palettes().forEach { p -> EngineHealthState.values().forEach { checkBadge(p.healthBadge(it)) } }
    }
    @Test fun positiveGroup() { palettes().forEach { assertEquals(it.healthBadge(EngineHealthState.OPERATIONAL),it.healthBadge(EngineHealthState.ONLINE)) } }
    @Test fun errorGroup() { palettes().forEach {
        assertEquals(it.healthBadge(EngineHealthState.FAILED),it.healthBadge(EngineHealthState.NOT_RESPONDING))
        assertNotEquals(it.healthBadge(EngineHealthState.FAILED),it.healthBadge(EngineHealthState.ONLINE))
    } }
    @Test fun warningGroup() { palettes().forEach { p ->
        listOf(EngineHealthState.LOCKED,EngineHealthState.UNVERIFIED).forEach { assertEquals(p.healthBadge(EngineHealthState.DEGRADED),p.healthBadge(it)) }
    } }
    @Test fun informationalGroup() { palettes().forEach { p ->
        listOf(EngineHealthState.RECOVERING,EngineHealthState.AWAITING_RESPONSE).forEach { assertEquals(p.healthBadge(EngineHealthState.STANDBY),p.healthBadge(it)) }
    } }
    @Test fun neutralGroup() { palettes().forEach { p ->
        listOf(EngineHealthState.DISCONNECTED,EngineHealthState.DISABLED,EngineHealthState.UNSUPPORTED,EngineHealthState.NOT_IMPLEMENTED,EngineHealthState.UNKNOWN).forEach { assertEquals(p.healthBadge(EngineHealthState.OFFLINE),p.healthBadge(it)) }
        assertEquals(5,EngineHealthState.values().map { p.healthBadge(it) }.toSet().size)
    } }
    @Test fun riskCoverage() {
        assertEquals(setOf("READ_ONLY","STATE_MUTATING","NON_VOLATILE_WRITE","DESTRUCTIVE_RECOVERY"),OperationRiskTier.values().map { it.name }.toSet())
        palettes().forEach { p -> OperationRiskTier.values().forEach { checkBadge(p.riskBadge(it)) } }
    }
    @Test fun riskGroups() { palettes().forEach { p ->
        assertEquals(p.riskBadge(OperationRiskTier.NON_VOLATILE_WRITE),p.riskBadge(OperationRiskTier.DESTRUCTIVE_RECOVERY))
        assertEquals(3,OperationRiskTier.values().map { p.riskBadge(it) }.toSet().size)
    } }
    @Test fun touchTarget() { listOf(true,false).forEach { assertEquals(48.dp,StudioBoxLayoutTokens(it).minimumTouchTarget) } }
    @Test fun portraitSpacing() { val t=StudioBoxLayoutTokens(false); assertEquals(16.dp,t.panelSpacing); assertEquals(16.dp,t.panelPadding) }
    @Test fun landscapeSpacing() { val t=StudioBoxLayoutTokens(true); assertEquals(24.dp,t.panelSpacing); assertEquals(24.dp,t.panelPadding) }
    @Test fun adaptiveThresholdSourceContract() {
        val s=source("StudioBoxComponents.kt")
        assertTrue(s.contains("isLandscape && maxWidth >= 600.dp && constraints.hasBoundedHeight"))
        assertTrue(s.contains("maxWidth >= 360.dp"))
        assertTrue(s.contains("maxWidth >= 420.dp"))
    }
    @Test fun disabledActionSourceContract() {
        val s=source("StudioBoxComponents.kt")
        assertTrue(s.contains("if (enabled) onClick()"))
        assertTrue(s.contains("enabled = enabled"))
        assertTrue(s.contains("if (!enabled) Text(unavailableReason"))
        assertTrue(s.contains("heightIn(min = layout.minimumTouchTarget)"))
    }
    @Test fun riskMetadataSourceContract() {
        val s=source("StudioBoxComponents.kt")
        assertTrue(s.contains("OperationRiskBanner(riskTier, rationale)"))
        assertTrue(s.contains("riskTier.displayLabel()"))
        assertFalse(s.contains("WriteGate."))
        assertFalse(s.contains("Confirmation."))
        assertFalse(s.contains("SecurityPolicy."))
        assertFalse(s.contains("BluetoothAuthorization."))
        // Source-level contract only; backend authorization is covered by existing security suites.
    }
}
