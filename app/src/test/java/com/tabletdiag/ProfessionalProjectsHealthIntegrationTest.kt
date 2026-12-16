package com.tabletdiag

import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfessionalProjectsHealthIntegrationTest {
    @get:Rule val temp = TemporaryFolder()
    private fun store() = ProfessionalProjectStore(temp.root)
    private val time = 100000000L

    @Test fun emptyArchiveHasNoInventedProject() {
        val result = store().load()
        assertTrue(result.projects.isEmpty())
        assertNull(result.activeProject)
        assertFalse(File(temp.root, "projects.bin").exists())
    }

    @Test fun creationPersistsLocalMetadataAndSelection() {
        val created = store().create(" Test bench ", " Observe response ", time)
        val restored = store().load()
        assertEquals(created.activeId, restored.activeId)
        assertEquals("Test bench", restored.activeProject!!.name)
        assertEquals("Observe response", restored.activeProject!!.objective)
        assertEquals(time, restored.activeProject!!.createdEpochMs)
    }

    @Test fun optionalObjectiveStaysAbsent() {
        assertNull(store().create("Bench", "  ", time).activeProject!!.objective)
    }

    @Test fun selectingSavedProjectDoesNotCreateAnother() {
        val first = store().create("A", null, time).activeId!!
        store().create("B", null, time + 1)
        val selected = store().select(first)
        assertEquals(2, selected.projects.size)
        assertEquals("A", store().load().activeProject!!.name)
    }

    @Test fun closingProjectRetainsSavedMetadata() {
        store().create("Bench", null, time)
        assertNull(store().closeProject().activeProject)
        assertEquals(1, store().load().projects.size)
        assertNull(store().load().activeId)
    }

    @Test fun blankNameRejectedWithoutArchive() {
        assertTrue(runCatching { store().create("  ", null, time) }.isFailure)
        assertFalse(File(temp.root, "projects.bin").exists())
    }

    @Test fun oversizedNameAndObjectiveRejected() {
        assertTrue(runCatching { store().create("a".repeat(81), null, time) }.isFailure)
        assertTrue(runCatching { store().create("Bench", "a".repeat(513), time) }.isFailure)
    }

    @Test fun controlCharactersRejected() {
        assertTrue(runCatching { store().create("A\nB", null, time) }.isFailure)
        assertTrue(runCatching { store().create("A", "x\u0000y", time) }.isFailure)
    }

    @Test fun unknownSelectionDoesNotModifyArchive() {
        store().create("Bench", null, time)
        val file = File(temp.root, "projects.bin")
        val before = file.readBytes()
        assertTrue(runCatching { store().select(UUID(0, 0)) }.isFailure)
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun corruptArchiveBlocksReplacement() {
        store().create("Bench", null, time)
        val file = File(temp.root, "projects.bin")
        val corrupt = file.readBytes().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        file.writeBytes(corrupt)
        assertTrue(runCatching { store().load() }.isFailure)
        assertTrue(runCatching { store().create("Another", null, time + 1) }.isFailure)
        assertArrayEquals(corrupt, file.readBytes())
    }

    @Test fun projectNameIsMetadataNotAFilePath() {
        val result = store().create("../not-a-path", null, time)
        assertEquals("../not-a-path", result.activeProject!!.name)
        assertEquals(listOf("projects.bin"), temp.root.list()!!.sorted())
    }

    @Test fun archiveDefensivelyCopiesProjectList() {
        val record = ProfessionalProjectRecord(UUID(0, 1), "Bench", null, time)
        val source = mutableListOf(record)
        val archive = ProfessionalProjectArchive(source, record.id)
        source.clear()
        assertEquals(record, archive.activeProject)
    }

    @Test fun archiveRejectsDuplicatesAndUnknownActiveId() {
        val record = ProfessionalProjectRecord(UUID(0, 1), "Bench", null, time)
        assertTrue(runCatching { ProfessionalProjectArchive(listOf(record, record), null) }.isFailure)
        assertTrue(runCatching { ProfessionalProjectArchive(listOf(record), UUID(0, 2)) }.isFailure)
    }

    @Test fun measuredUsageUsesProvidedTotalAndAvailable() {
        assertEquals(75f, professionalUsedPercent(100, 25)!!, 0.001f)
        assertEquals(0f, professionalUsedPercent(100, 100)!!, 0.001f)
        assertEquals(100f, professionalUsedPercent(100, 0)!!, 0.001f)
    }

    @Test fun invalidResourceCountersAreUnknown() {
        assertNull(professionalUsedPercent(0, 0))
        assertNull(professionalUsedPercent(10, -1))
        assertNull(professionalUsedPercent(10, 11))
        assertNotNull(professionalUsedPercent(Long.MAX_VALUE, 1))
    }

    @Test fun batteryTemperatureIsRealScaleOrUnknown() {
        assertEquals(31.5f, professionalBatteryTemperature(315)!!, 0.001f)
        assertNull(professionalBatteryTemperature(null))
        assertNull(professionalBatteryTemperature(Int.MIN_VALUE))
        assertNull(professionalBatteryTemperature(10000))
    }

    private fun sample(ms: Long, memory: Float? = null) =
        ProfessionalHealthSample(ms, ProfessionalResourceMetrics(memoryPercent = memory))

    @Test fun boundedSamplesUseNewestRealTimestamps() {
        val samples = listOf(sample(time - 3), sample(time - 2), sample(time - 1))
        val result = professionalAppendResourceSample(samples, sample(time, 40f), 2)
        assertEquals(listOf(time - 1, time), result.map { it.epochMs })
        assertEquals(40f, result.last().metrics.memoryPercent!!, 0.001f)
    }

    @Test fun duplicateTimestampReplacesAndExpiredSamplesDrop() {
        val prior = listOf(sample(time - 86_400_001L), sample(time, 10f), sample(time + 1))
        val result = professionalAppendResourceSample(prior, sample(time, 20f))
        assertEquals(1, result.size)
        assertEquals(20f, result.single().metrics.memoryPercent!!, 0.001f)
    }

    private fun source(name: String): String {
        val path = "src/main/java/com/tabletdiag/$name.kt"
        return listOf(File(path), File("app", path)).first { it.isFile }.readText()
    }

    @Test fun projectButtonsUsePrivateStoreNotHardware() {
        val host = source("DashboardScreen")
        for (fragment in listOf("projectStore.create(name,objective)", "projectStore.select(project.id)",
            "projectStore.closeProject()", "projectArchive?.activeProject?.context()"))
            assertTrue(fragment, host.contains(fragment))
        val project = source("ProfessionalProjectStore")
        assertFalse(project.contains("WriteGate"))
        assertFalse(project.contains("Confirmation.issue"))
        assertFalse(project.contains("UsbDevice"))
    }

    @Test fun resourceSourceUsesAndroidObservationsAndVisibleSampling() {
        val sampler = source("ProfessionalResourceSampler")
        for (fragment in listOf("manager.getMemoryInfo(info)", "StatFs(app.filesDir.absolutePath)",
            "Intent.ACTION_BATTERY_CHANGED", "cpuPercent = null")) assertTrue(fragment, sampler.contains(fragment))
        val host = source("DashboardScreen")
        for (fragment in listOf("LaunchedEffect(page,resourceSampler)", "resourceSampler.sample()",
            "kotlinx.coroutines.delay(30000)", "metrics=latestResourceMetrics,samples=professionalResourceSamples"))
            assertTrue(fragment, host.contains(fragment))
    }
}
