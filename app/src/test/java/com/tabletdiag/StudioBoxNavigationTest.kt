package com.tabletdiag

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StudioBoxNavigationTest {
    private fun source(): String {
        val p = "src/main/java/com/tabletdiag/StudioBoxSixTabWorkspace.kt"
        return listOf(File(p),File("app/$p")).first { it.isFile }.readText()
    }
    private fun armedTransition(action: (StudioBoxNavigationState)->StudioBoxNavigationState) {
        runBlocking {
            var revocations = 0
            val c = CentralSessionController(revokeHook = { revocations++ })
            try {
                val g = c.beginSession("USB_SERIAL","navigation-test-target")
                assertTrue(c.markConnected(g))
                WriteGate.arm("navigation-test-target")
                assertTrue(c.armSession(g,"navigation-test-target"))
                assertTrue(c.beginOperation(g,"navigation-test-operation"))
                val before = c.state.value
                action(StudioBoxNavigationState())
                assertEquals(before,c.state.value)
                assertEquals(0,revocations)
                assertTrue(WriteGate.allowed("navigation-test-target",true))
                assertTrue(c.finishOperation(g,"navigation-test-operation",true))
            } finally {
                c.shutdown()
                WriteGate.disarm()
            }
        }
    }
    @Test fun destinations() {
        assertEquals(listOf("HOME","DEVICES","TOOLS","ACTIVITY","HEALTH","SETTINGS"),StudioBoxTab.values().map { it.name })
    }
    @Test fun routeKeys() {
        assertEquals(listOf("home","devices","tools","activity","health","settings"),StudioBoxTab.values().map { it.routeKey })
        assertTrue(StudioBoxTab.values().all { it.title.isNotBlank() && it.contentDescription.isNotBlank() })
    }
    @Test fun experienceModes() { assertEquals(listOf("GUIDED","EXPERT"),WorkspaceExperienceMode.values().map { it.name }) }
    @Test fun encodingModes() { assertEquals(listOf("ASCII","UTF8","HEX","DECODED"),ConsoleEncodingMode.values().map { it.name }) }
    @Test fun defaults() {
        val n=StudioBoxNavigationState()
        assertEquals(StudioBoxTab.HOME,n.selectedTab)
        assertEquals(listOf(StudioBoxTab.HOME),n.tabHistory)
        assertEquals(WorkspaceExperienceMode.GUIDED,n.experienceMode)
        assertEquals(StudioBoxThemeMode.DARK_GRAPHITE,n.themeMode)
        assertEquals(StudioBoxAccentPreset.EMERALD_CORE,n.accentPreset)
        assertFalse(n.isLiveConsoleExpanded)
        assertEquals(ConsoleEncodingMode.ASCII,n.activeConsoleEncoding)
        assertNull(n.healthFilterState)
        assertEquals("",n.healthSearchQuery)
        assertEquals("ALL",n.toolsCategoryFilter)
        assertTrue(n.favoriteToolIds.isEmpty())
    }
    @Test fun selectEveryTab() = armedTransition { start ->
        StudioBoxTab.values().fold(start) { n,t -> n.selectTab(t).also { assertEquals(t,it.selectedTab) } }
    }
    @Test fun backNavigation() = armedTransition { n ->
        val next=n.selectTab(StudioBoxTab.TOOLS).selectTab(StudioBoxTab.HEALTH).navigateBack()
        assertEquals(StudioBoxTab.TOOLS,next.selectedTab)
        assertEquals(n,next.navigateBack())
        next
    }
    @Test fun duplicateSelection() = armedTransition { n ->
        val next=n.selectTab(StudioBoxTab.DEVICES)
        assertSame(next,next.selectTab(StudioBoxTab.DEVICES))
        assertEquals(2,next.tabHistory.size)
        next
    }
    @Test fun backAtRoot() { val n=StudioBoxNavigationState(); assertSame(n,n.navigateBack()) }
    @Test fun blankFavoriteRejected() = armedTransition { n ->
        assertSame(n,n.toggleFavoriteTool(""))
        assertSame(n,n.toggleFavoriteTool("  "))
        n
    }
    @Test fun favoriteToggle() = armedTransition { n ->
        val next=n.toggleFavoriteTool("serial")
        assertEquals(setOf("serial"),next.favoriteToolIds)
        assertEquals(n,next.toggleFavoriteTool("serial"))
        next
    }
    @Test fun healthFilterSearch() = armedTransition { n ->
        val next=n.updateHealthFilter(EngineHealthState.FAILED,"USB")
        assertEquals(EngineHealthState.FAILED,next.healthFilterState)
        assertEquals("USB",next.healthSearchQuery)
        assertEquals(n,next.updateHealthFilter(null,""))
        next
    }
    @Test fun consoleToggle() = armedTransition { n ->
        val next=n.toggleLiveConsole()
        assertTrue(next.isLiveConsoleExpanded)
        assertEquals(n,next.toggleLiveConsole())
        next
    }
    @Test fun consoleEncoding() = armedTransition { n ->
        ConsoleEncodingMode.values().fold(n) { state,mode -> state.setConsoleEncoding(mode).also { assertEquals(mode,it.activeConsoleEncoding) } }
    }
    @Test fun experienceChange() = armedTransition { n ->
        n.setExperienceMode(WorkspaceExperienceMode.EXPERT).also { assertEquals(WorkspaceExperienceMode.EXPERT,it.experienceMode) }
    }
    @Test fun valueEquality() {
        val n=StudioBoxNavigationState().selectTab(StudioBoxTab.ACTIVITY).toggleFavoriteTool("files")
        assertEquals(n,n.copy())
        assertEquals(n.hashCode(),n.copy().hashCode())
        assertNotEquals(n,n.toggleLiveConsole())
    }
    @Test fun historyInputCopy() {
        val input=mutableListOf(StudioBoxTab.HOME)
        val n=StudioBoxNavigationState(tabHistory=input)
        input.clear()
        assertEquals(listOf(StudioBoxTab.HOME),n.tabHistory)
    }
    @Test fun favoriteInputCopy() {
        val input=mutableSetOf("files")
        val n=StudioBoxNavigationState(favoriteToolIds=input)
        input.clear()
        assertEquals(setOf("files"),n.favoriteToolIds)
    }
    @Test fun historyCannotMutate() {
        val n=StudioBoxNavigationState()
        assertTrue(runCatching { (n.tabHistory as MutableList<StudioBoxTab>).clear() }.exceptionOrNull() is UnsupportedOperationException)
    }
    @Test fun favoritesCannotMutate() {
        val n=StudioBoxNavigationState(favoriteToolIds=setOf("files"))
        assertTrue(runCatching { (n.favoriteToolIds as MutableSet<String>).clear() }.exceptionOrNull() is UnsupportedOperationException)
    }
    @Test fun originalStateUnchanged() {
        val n=StudioBoxNavigationState()
        n.selectTab(StudioBoxTab.HEALTH).toggleFavoriteTool("files").toggleLiveConsole()
        assertEquals(StudioBoxNavigationState(),n)
    }
    @Test fun adaptiveNavigationSource() {
        val s=source()
        assertTrue(s.contains("NavigationRail"))
        assertTrue(s.contains("NavigationBar"))
        assertTrue(s.contains("maxWidth >= 600.dp"))
        assertTrue(s.contains("SessionAndAuthStatusBar(sessionSnapshot, healthSnapshot"))
        StudioBoxTab.values().forEach { assertTrue(s.contains("StudioBoxTab."+it.name+" ->")) }
    }
    @Test fun truthfulUnavailableSource() {
        val s=source()
        listOf("Direct guarded tool callback not supplied","Verified decoded output unavailable","Authorization history not supplied","A bridge identifier is not proof","Sanitized export backend not connected").forEach { assertTrue(s.contains(it)) }
    }
    @Test fun recoveryGuardSource() {
        val s=source()
        assertTrue(s.contains("!s.isOperationInFlight"))
        assertTrue(s.contains("s.uncertainInFlightOperationId == null"))
        assertTrue(s.contains("s.authorizationState != CentralAuthorizationState.ARMED"))
    }
    @Test fun noDirectSecurityBypassSource() {
        val s=source()
        listOf("WriteGate.","Confirmation.","SecurityPolicy.","BluetoothAuthorization.","CentralSessionController(").forEach { assertFalse(s.contains(it)) }
        assertTrue(s.contains("onClick = { onNavigationChange(navigationState.selectTab(tab)) }"))
        assertTrue(s.contains("Guided and Expert use identical backend security enforcement."))
    }
}
