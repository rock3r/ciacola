package dev.sebastiano.ciacola.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.sebastiano.ciacola.timeline.LocalTimelineStageSelection
import dev.sebastiano.ciacola.timeline.TimelineStageSelection
import dev.sebastiano.ciacola.timeline.timelineTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The stage registration modifiers that moved from `composed {}` to `Modifier.Node` (#234) keep
 * their behaviour: `stageInteractive` registers stage bounds, label and parent, and leaves its
 * registry when removed; `timelineTarget` registers only on the presented stage and follows its
 * track ids. A measurement compares the composition groups they cost per node.
 */
@OptIn(ExperimentalTestApi::class)
class StageRegistrationNodesTest {

    @Test
    fun stageInteractiveRegistersStageBoundsLabelAndParent() = runComposeUiTest {
        val registry = StageInteractiveRegistry()
        val root = StageRootCoordinatesHolder()
        setContent {
            CompositionLocalProvider(
                LocalStageInteractiveRegistry provides registry,
                LocalStageRootCoordinates provides root,
                LocalStageParentElementId provides "card",
            ) {
                Box(Modifier.offset(20.dp, 20.dp).size(200.dp).onPlaced { root.coordinates = it }) {
                    Box(Modifier.offset(10.dp, 30.dp).size(40.dp, 20.dp).stageInteractive("a", "Specimen A"))
                    Box(Modifier.size(10.dp).stageInteractive(id = "card"))
                }
            }
        }
        waitForIdle()
        val a = assertNotNull(registry.entryFor("a"))
        assertEquals("Specimen A", a.label)
        assertEquals("card", a.parentElementId)
        val px = density.density
        assertEquals(Rect(10f * px, 30f * px, 50f * px, 50f * px), a.stageBounds, "bounds are relative to the stage root")
        assertNull(registry.entryFor("card")?.parentElementId, "an element is never its own parent")
    }

    @Test
    fun stageInteractiveFallsBackToRootBoundsWithoutAStageRoot() = runComposeUiTest {
        val registry = StageInteractiveRegistry()
        setContent {
            CompositionLocalProvider(LocalStageInteractiveRegistry provides registry) {
                Box(Modifier.offset(5.dp, 5.dp).size(30.dp).stageInteractive("a"))
            }
        }
        waitForIdle()
        val px = density.density
        assertEquals(Rect(5f * px, 5f * px, 35f * px, 35f * px), assertNotNull(registry.entryFor("a")).stageBounds)
        assertEquals("a", registry.labelFor("a"), "the label defaults to the id")
    }

    @Test
    fun stageInteractiveFollowsLabelIdAndParentChangesAndLeavesWhenRemoved() = runComposeUiTest {
        val registry = StageInteractiveRegistry()
        var id by mutableStateOf("a")
        var label by mutableStateOf("First")
        var parent by mutableStateOf<String?>("p1")
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalStageInteractiveRegistry provides registry) {
                CompositionLocalProvider(LocalStageParentElementId provides parent) {
                    if (shown) Box(Modifier.size(30.dp).stageInteractive(id, label))
                }
            }
        }
        waitForIdle()
        assertEquals("First", registry.labelFor("a"))

        runOnIdle { label = "Second" }
        waitForIdle()
        assertEquals("Second", registry.labelFor("a"), "a new label is registered without a move")

        runOnIdle { parent = "p2" }
        waitForIdle()
        assertEquals("p2", registry.entryFor("a")?.parentElementId, "a new parent is registered without a move")

        runOnIdle { id = "b" }
        waitForIdle()
        assertNull(registry.entryFor("a"), "the old id leaves the registry")
        assertEquals("Second", registry.labelFor("b"))

        runOnIdle { shown = false }
        waitForIdle()
        assertTrue(registry.descriptors.isEmpty(), "removing the element unregisters it")
    }

    @Test
    fun stageInteractiveMovesToANewRegistry() = runComposeUiTest {
        val first = StageInteractiveRegistry()
        val second = StageInteractiveRegistry()
        var registry by mutableStateOf(first)
        setContent {
            CompositionLocalProvider(LocalStageInteractiveRegistry provides registry) {
                Column {
                    Box(Modifier.size(10.dp).stageInteractive("a"))
                    Box(Modifier.size(10.dp).stageInteractive("b"))
                }
            }
        }
        waitForIdle()
        assertEquals(setOf("a", "b"), first.descriptors.keys)

        runOnIdle { registry = second }
        waitForIdle()
        assertTrue(first.descriptors.isEmpty(), "the old registry is left")
        assertEquals(setOf("a", "b"), second.descriptors.keys)
    }

    @Test
    fun stageInteractiveWithoutARegistryDoesNothing() = runComposeUiTest {
        var placed = false
        setContent {
            Box(Modifier.size(10.dp).stageInteractive("a").onPlaced { placed = true })
        }
        waitForIdle()
        assertTrue(placed)
    }

    @Test
    fun timelineTargetRegistersOnlyOnThePresentedStageAndFollowsItsTracks() = runComposeUiTest {
        val selection = TimelineStageSelection()
        var mode by mutableStateOf<SceneMode?>(SceneMode.Story)
        var tracks by mutableStateOf(listOf("t1", "t1#item0"))
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalTimelineStageSelection provides selection, LocalSceneMode provides mode) {
                if (shown) Box(Modifier.size(20.dp).timelineTarget(*tracks.toTypedArray()))
            }
        }
        waitForIdle()
        val entry = selection.targets.values.single()
        assertEquals(setOf("t1", "t1#item0"), entry.trackIds)
        assertTrue(entry.coordinates.isAttached)
        assertEquals("t1#item0", selection.mostSpecificTrackId(entry))
        assertEquals(1, selection.entriesFor("t1").size)

        runOnIdle { tracks = listOf("t2") }
        waitForIdle()
        assertEquals(setOf("t2"), selection.targets.values.single().trackIds, "new track ids replace the entry")

        runOnIdle { mode = SceneMode.Preview }
        waitForIdle()
        assertTrue(selection.targets.isEmpty(), "previews do not register")

        runOnIdle { mode = SceneMode.Story }
        waitForIdle()
        assertEquals(1, selection.targets.size)

        runOnIdle { shown = false }
        waitForIdle()
        assertTrue(selection.targets.isEmpty(), "removing the element unregisters it")
    }

    @Test
    fun timelineTargetOutsideAStudioSelectionDoesNothing() = runComposeUiTest {
        var placed = false
        setContent {
            CompositionLocalProvider(LocalSceneMode provides SceneMode.Story) {
                Box(Modifier.size(10.dp).timelineTarget("t").onPlaced { placed = true })
            }
        }
        waitForIdle()
        assertTrue(placed)
    }

    /**
     * A measurement: the composition groups that [NODES] stage nodes with both modifiers add over
     * the same nodes without them. The number goes to standard output with `[modifier-cost]`.
     */
    @Test
    fun registrationModifiersReportTheirCompositionGroupsPerNode() = runComposeUiTest {
        val registry = StageInteractiveRegistry()
        val selection = TimelineStageSelection()
        var withModifiers by mutableStateOf(false)
        lateinit var data: CompositionData
        setContent {
            data = currentComposer.compositionData
            CompositionLocalProvider(
                LocalStageInteractiveRegistry provides registry,
                LocalTimelineStageSelection provides selection,
                LocalSceneMode provides SceneMode.Story,
            ) {
                Column {
                    repeat(NODES) { i ->
                        val modifier = remember(withModifiers) {
                            if (withModifiers) Modifier.stageInteractive("n$i").timelineTarget("t$i") else Modifier
                        }
                        Box(Modifier.size(1.dp).then(modifier))
                    }
                }
            }
        }
        waitForIdle()
        val plain = countGroups(data)
        runOnIdle { withModifiers = true }
        waitForIdle()
        val modified = countGroups(data)
        assertEquals(NODES, registry.descriptors.size)
        assertEquals(NODES, selection.targets.size)
        val perNode = (modified - plain).toDouble() / NODES
        println("[modifier-cost] stageRegistration nodes=$NODES plainGroups=$plain modifiedGroups=$modified perNode=$perNode")
        assertTrue(modified >= plain)
    }

    private fun countGroups(data: CompositionData): Int {
        var count = 0
        fun visit(group: CompositionGroup) {
            count++
            group.compositionGroups.forEach(::visit)
        }
        data.compositionGroups.forEach(::visit)
        return count
    }

    private companion object {
        const val NODES = 200
    }
}
