package dev.sebastiano.ciacola.inspector

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [StageInspectionRegistry.offStageIds] follows the timeline state each node registers. */
class StageOffStageIdsTest {

    private fun snapshot(id: String, parent: String? = null) = StageNodeSnapshot(
        elementId = id,
        kind = "text",
        label = id,
        sceneIndex = 0,
        beatIndex = 0,
        stageBounds = Rect(0f, 0f, 100f, 50f),
        parentElementId = parent,
    )

    @Test
    fun `a node is off stage before it enters and after it exits, and the set updates live`() {
        val registry = StageInspectionRegistry()
        var headingOnStage by mutableStateOf(false)
        registry.record(snapshot("heading"), onStageProvider = { headingOnStage })
        registry.record(snapshot("body"), onStageProvider = { true })

        assertEquals(setOf("heading"), registry.offStageIds, "before the build-in")
        headingOnStage = true
        assertEquals(emptySet(), registry.offStageIds, "during the build-in and on stage")
        headingOnStage = false
        assertEquals(setOf("heading"), registry.offStageIds, "after the build-out")
    }

    @Test
    fun `opacity does not take a node off stage`() {
        val registry = StageInspectionRegistry()
        registry.record(snapshot("ghost"), alphaProvider = { 0f }, onStageProvider = { true })
        assertTrue(registry.offStageIds.isEmpty(), "an on-stage node at opacity 0 keeps its dimmed outline")
    }

    @Test
    fun `a node without timeline state counts as on stage`() {
        val registry = StageInspectionRegistry()
        registry.record(snapshot("plain"))
        assertTrue(registry.offStageIds.isEmpty())
        assertFalse(registry.hasOnStageState("plain"))
    }

    @Test
    fun `the children of an off-stage container are off stage too`() {
        val registry = StageInspectionRegistry()
        var groupOnStage by mutableStateOf(false)
        registry.record(snapshot("group"), onStageProvider = { groupOnStage })
        registry.record(snapshot("row", parent = "group"), onStageProvider = { true })
        registry.record(snapshot("label", parent = "row"), onStageProvider = { true })

        assertEquals(setOf("group", "row", "label"), registry.offStageIds)
        groupOnStage = true
        assertEquals(emptySet(), registry.offStageIds)
    }

    @Test
    fun `the children of a loupe whose lens has not entered stay on stage`() {
        val registry = StageInspectionRegistry()
        registry.record(snapshot("loupe"), onStageProvider = { false }, contentOnStageProvider = { true })
        registry.record(snapshot("detail", parent = "loupe"), onStageProvider = { true })
        assertEquals(setOf("loupe"), registry.offStageIds)
    }

    @Test
    fun `a removed node leaves the set`() {
        val registry = StageInspectionRegistry()
        val owner = Any()
        registry.record(snapshot("gone"), owner = owner, onStageProvider = { false })
        assertEquals(setOf("gone"), registry.offStageIds)
        registry.remove("gone", owner)
        assertTrue(registry.offStageIds.isEmpty())
    }
}
