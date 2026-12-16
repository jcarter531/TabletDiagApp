package com.tabletdiag

import org.junit.Assert.*
import org.junit.Test

class ProfessionalToolsWorkspaceTest {
    @Test fun nineUniqueToolCards() {
        val tools = professionalToolsFor(null)
        assertEquals(9, tools.size)
        assertEquals(9, tools.map { it.title }.toSet().size)
    }
    @Test fun categoryFiltersAreExhaustive() {
        val groups = ProfessionalToolCategory.values().flatMap { category ->
            professionalToolsFor(category).also { entries ->
                assertTrue(entries.isNotEmpty())
                assertTrue(entries.all { it.category == category })
            }
        }
        assertEquals(9, groups.size)
        assertEquals(ProfessionalTool.values().toSet(), groups.toSet())
    }
    @Test fun allActionLabelsArePresent() {
        assertTrue(ProfessionalTool.values().all { it.primaryLabel.isNotBlank() && it.secondaryLabel.isNotBlank() })
    }
    @Test fun emptyBindingsFailClosed() {
        val bindings = ProfessionalToolBindings(emptyMap())
        ProfessionalToolRoute.values().forEach {
            assertFalse(bindings.has(it))
            assertFalse(bindings.open(it))
        }
    }
    @Test fun boundRouteDispatchesExactlyOnce() {
        var calls = 0
        val bindings = ProfessionalToolBindings(mapOf(ProfessionalToolRoute.FILES to { calls++ }))
        assertTrue(bindings.has(ProfessionalToolRoute.FILES))
        assertEquals(0, calls)
        assertTrue(bindings.open(ProfessionalToolRoute.FILES))
        assertEquals(1, calls)
    }
    @Test fun routeCannotFallThroughToOtherBinding() {
        var calls = 0
        val bindings = ProfessionalToolBindings(mapOf(ProfessionalToolRoute.FILES to { calls++ }))
        assertFalse(bindings.open(ProfessionalToolRoute.ADB_FASTBOOT))
        assertEquals(0, calls)
    }
    @Test fun bindingMapIsCopied() {
        val source = mutableMapOf<ProfessionalToolRoute, () -> Unit>()
        val bindings = ProfessionalToolBindings(source)
        source[ProfessionalToolRoute.USB] = {}
        assertFalse(bindings.has(ProfessionalToolRoute.USB))
    }
    @Test fun recoveryHasNoInventedLegacyPage() {
        assertNull(ProfessionalToolRoute.RECOVERY.existingPage)
        assertFalse(ProfessionalToolBindings(emptyMap()).open(ProfessionalToolRoute.RECOVERY))
    }
    @Test fun flashNavigationUsesExistingGuardedToolsPage() {
        assertEquals("Tools", ProfessionalTool.FIRMWARE.primaryRoute.existingPage)
        assertEquals(ProfessionalToolRoute.ADB_FASTBOOT, ProfessionalWorkspaceQuickControl.FLASH.route)
    }
    @Test fun workspaceActionsAreDistinct() {
        assertEquals(5, ProfessionalWorkspaceTask.values().size)
        assertEquals(6, ProfessionalWorkspaceQuickControl.values().size)
        assertEquals(6, ProfessionalWorkspaceQuickControl.values().map { it.route }.toSet().size)
    }
    @Test fun absentProgressIsUnknown() {
        assertNull(ProfessionalTaskEvidence("Analysis", "Details unavailable").progress)
    }
    @Test fun progressReflectsObservedUnits() {
        assertEquals(0.25f, ProfessionalTaskEvidence("Analysis", "Measured", 25, 100).progress!!, 0.0001f)
        assertEquals(1f, ProfessionalTaskEvidence("Analysis", "Measured", 100, 100).progress!!, 0.0001f)
    }
    @Test(expected = IllegalArgumentException::class)
    fun incompleteProgressEvidenceRejected() {
        ProfessionalTaskEvidence("Analysis", "Incomplete", 1, null)
    }
    @Test(expected = IllegalArgumentException::class)
    fun outOfRangeProgressRejected() {
        ProfessionalTaskEvidence("Analysis", "Invalid", 101, 100)
    }
    @Test(expected = IllegalArgumentException::class)
    fun blankProjectRejected() {
        ProfessionalProjectContext(" ", null, null)
    }
}
