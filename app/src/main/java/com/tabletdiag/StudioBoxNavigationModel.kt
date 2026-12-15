package com.tabletdiag

import java.util.Collections

enum class StudioBoxTab(val title: String, val contentDescription: String, val routeKey: String) {
    HOME("Home", "Open home workspace", "home"),
    DEVICES("Devices", "Open connected devices", "devices"),
    TOOLS("Tools", "Open engineering tools", "tools"),
    ACTIVITY("Activity", "Open session activity", "activity"),
    HEALTH("Health", "Open system health", "health"),
    SETTINGS("Settings", "Open StudioBox settings", "settings")
}

enum class WorkspaceExperienceMode { GUIDED, EXPERT }
enum class ConsoleEncodingMode { ASCII, UTF8, HEX, DECODED }

/** Navigation-only value object. No hardware lifecycle or authorization side effects.
 * Collection inputs are copied and exposed as unmodifiable snapshots.
 */
class StudioBoxNavigationState(
    val selectedTab: StudioBoxTab = StudioBoxTab.HOME,
    tabHistory: List<StudioBoxTab> = listOf(StudioBoxTab.HOME),
    val experienceMode: WorkspaceExperienceMode = WorkspaceExperienceMode.GUIDED,
    val themeMode: StudioBoxThemeMode = StudioBoxThemeMode.DARK_GRAPHITE,
    val accentPreset: StudioBoxAccentPreset = StudioBoxAccentPreset.EMERALD_CORE,
    val isLiveConsoleExpanded: Boolean = false,
    val activeConsoleEncoding: ConsoleEncodingMode = ConsoleEncodingMode.ASCII,
    val healthFilterState: EngineHealthState? = null,
    val healthSearchQuery: String = "",
    val toolsCategoryFilter: String = "ALL",
    favoriteToolIds: Set<String> = emptySet()
) {
    val tabHistory: List<StudioBoxTab> = Collections.unmodifiableList(
        ArrayList(if (tabHistory.lastOrNull() == selectedTab) tabHistory else tabHistory + selectedTab)
    )
    val favoriteToolIds: Set<String> = Collections.unmodifiableSet(LinkedHashSet(favoriteToolIds))

    fun copy(
        selectedTab: StudioBoxTab = this.selectedTab,
        tabHistory: List<StudioBoxTab> = this.tabHistory,
        experienceMode: WorkspaceExperienceMode = this.experienceMode,
        themeMode: StudioBoxThemeMode = this.themeMode,
        accentPreset: StudioBoxAccentPreset = this.accentPreset,
        isLiveConsoleExpanded: Boolean = this.isLiveConsoleExpanded,
        activeConsoleEncoding: ConsoleEncodingMode = this.activeConsoleEncoding,
        healthFilterState: EngineHealthState? = this.healthFilterState,
        healthSearchQuery: String = this.healthSearchQuery,
        toolsCategoryFilter: String = this.toolsCategoryFilter,
        favoriteToolIds: Set<String> = this.favoriteToolIds
    ) = StudioBoxNavigationState(selectedTab, tabHistory, experienceMode, themeMode,
        accentPreset, isLiveConsoleExpanded, activeConsoleEncoding, healthFilterState,
        healthSearchQuery, toolsCategoryFilter, favoriteToolIds)

    fun selectTab(tab: StudioBoxTab): StudioBoxNavigationState =
        if (tab == selectedTab) this else copy(selectedTab = tab, tabHistory = tabHistory + tab)

    fun navigateBack(): StudioBoxNavigationState {
        if (tabHistory.size <= 1) return this
        val previous = tabHistory.dropLast(1)
        return copy(selectedTab = previous.last(), tabHistory = previous)
    }

    fun setExperienceMode(mode: WorkspaceExperienceMode) = copy(experienceMode = mode)
    fun toggleLiveConsole() = copy(isLiveConsoleExpanded = !isLiveConsoleExpanded)
    fun setConsoleEncoding(encoding: ConsoleEncodingMode) = copy(activeConsoleEncoding = encoding)
    fun updateHealthFilter(state: EngineHealthState?, query: String) =
        copy(healthFilterState = state, healthSearchQuery = query)

    fun toggleFavoriteTool(toolId: String): StudioBoxNavigationState {
        if (toolId.isBlank()) return this
        return copy(favoriteToolIds = if (toolId in favoriteToolIds)
            favoriteToolIds - toolId else favoriteToolIds + toolId)
    }

    override fun equals(other: Any?): Boolean = other is StudioBoxNavigationState &&
        selectedTab == other.selectedTab && tabHistory == other.tabHistory &&
        experienceMode == other.experienceMode && themeMode == other.themeMode &&
        accentPreset == other.accentPreset && isLiveConsoleExpanded == other.isLiveConsoleExpanded &&
        activeConsoleEncoding == other.activeConsoleEncoding && healthFilterState == other.healthFilterState &&
        healthSearchQuery == other.healthSearchQuery && toolsCategoryFilter == other.toolsCategoryFilter &&
        favoriteToolIds == other.favoriteToolIds

    override fun hashCode(): Int = listOf(selectedTab, tabHistory, experienceMode, themeMode,
        accentPreset, isLiveConsoleExpanded, activeConsoleEncoding, healthFilterState,
        healthSearchQuery, toolsCategoryFilter, favoriteToolIds).hashCode()
}
