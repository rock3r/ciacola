package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Scrubbing the playhead across build steps moves the inspector's build step. Neither the Layers tree
 * nor a row's body recomposes: only the part of a row that dims it, inside its tooltip, reads the
 * build step, and only when what that row shows on the new build step changes. The row's context menu
 * area and tooltip skip, and a row that does not change does not recompose at all.
 *
 * The tree is a lazy list (#235): only the rows in view compose, so the rows that change sit at the
 * top, in view.
 */
@OptIn(ExperimentalTestApi::class)
class LayersRowScrubRecompositionTest {

    private val rowCompositions = AtomicInteger()
    private val treeCompositions = AtomicInteger()
    private val resolutions = AtomicInteger()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun doc(): DeckDocument {
        fun shape(id: String, x: Double, enterBeat: Int?) = NodeSpec(
            id = id,
            frame = FrameSpec(x = x, y = 100.0, w = 60.0, h = 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
            builds = enterBeat?.let { listOf(Build.Enter(beat = it, effect = "fade", durationMs = 300)) }.orEmpty(),
        )
        val steady = (0 until STEADY_ROWS).map { shape("steady$it", 70.0 * it, enterBeat = null) }
        return DeckDocument(
            id = "layers-scrub",
            title = "Layers scrub",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(shape("late1", 900.0, enterBeat = 1), shape("late2", 1000.0, enterBeat = 2)) + steady,
                ),
            ),
        )
    }

    private fun ComposeUiTest.rowCompositionsDuring(change: () -> Unit): Int {
        waitForIdle()
        val start = rowCompositions.get()
        runOnIdle { change() }
        waitForIdle()
        return rowCompositions.get() - start
    }

    @Test
    fun `a build step change recomposes no Layers row body and still dims the rows it changes`() = runComposeUiTest {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.LayersTreeRow) rowCompositions.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        assertEquals(VISIBLE_ROWS, rowCompositions.get(), "each row in view composes once at first, and no other row")

        // Forward and back across both build steps, as a scrub of the playhead does. Each step
        // changes one row, the node that enters on it, and that row still shows the change.
        val steps = listOf(1, 2, 1, 0).map { beat ->
            val count = rowCompositionsDuring { controller.selectLocation("s1", beat) }
            assertEquals(beat < 1, isHidden("late1"), "late1 is hidden on build step $beat")
            assertEquals(beat < 2, isHidden("late2"), "late2 is hidden on build step $beat")
            beat to count
        }
        // The same build step again, as a scrub within one build step reports it.
        val sameStep = rowCompositionsDuring { controller.selectLocation("s1", 0) }

        println("Layers row body recompositions per build step change (${STEADY_ROWS + 2} rows, $VISIBLE_ROWS in view): $steps, same step: $sameStep")
        steps.forEach { (beat, count) -> assertEquals(0, count, "row bodies recomposed moving to build step $beat") }
        assertEquals(0, sameStep, "rows recomposed on the same build step")
    }

    /** Whether the row of [id] tells assistive technology its layer is hidden on the build step. */
    private fun ComposeUiTest.isHidden(id: String): Boolean =
        onNodeWithTag("ciacola-doc-node-item-$id", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.StateDescription)
            .orEmpty()
            .contains("hidden on current build step")

    /** 10 containers of 20 shapes each; the shapes enter on build steps 1 to 4 in turn. */
    private fun manyNodesDoc(): DeckDocument {
        val containers = (0 until CONTAINERS).map { c ->
            NodeSpec(
                id = "c$c",
                frame = FrameSpec(x = 40.0 + (c % 5) * 370.0, y = 60.0 + (c / 5) * 500.0, w = 340.0, h = 460.0),
                stack = ContainerPayload(
                    children = (0 until PER_CONTAINER).map { i ->
                        NodeSpec(
                            id = "c$c-n$i",
                            frame = FrameSpec(x = (i % 5) * 66.0, y = (i / 5) * 110.0, w = 60.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                            builds = listOf(Build.Enter(beat = 1 + (i % BEATS), effect = "fade", durationMs = 300)),
                        )
                    },
                ),
            )
        }
        return DeckDocument(
            id = "layers-scrub-many",
            title = "Layers scrub, many nodes",
            slides = listOf(SlideSpec(id = "s1", beats = List(BEATS + 1) { BeatSpec() }, nodes = containers)),
        )
    }

    @Test
    fun `a scrub over a slide with many nodes recomposes only the rows in view that change`() = runComposeUiTest {
        val store = DeckDocumentStore(manyNodesDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        StudioCompositionProbe.listener = {
            when (it) {
                StudioCompositionProbe.LayersTreeRow -> rowCompositions.incrementAndGet()
                StudioCompositionProbe.LayersTreeRoot -> treeCompositions.incrementAndGet()
                StudioCompositionProbe.LayersNodeResolved -> resolutions.incrementAndGet()
            }
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()

        // A scrub reports every frame: many frames on each build step, forward across the slide and back.
        val scrub = (0..BEATS).toList() + (BEATS - 1 downTo 0).toList()
        fun scrubPass(): Triple<Int, Int, Int> {
            waitForIdle()
            val rows = rowCompositions.get()
            val tree = treeCompositions.get()
            val resolved = resolutions.get()
            for (beat in scrub) {
                repeat(FRAMES_PER_STEP) {
                    runOnIdle { controller.selectLocation("s1", beat) }
                    waitForIdle()
                }
                // c0-n3, in view, enters on the last build step: its row still dims and lights.
                assertEquals(beat < BEATS, isHidden("c0-n3"), "c0-n3 is hidden on build step $beat")
            }
            return Triple(rowCompositions.get() - rows, treeCompositions.get() - tree, resolutions.get() - resolved)
        }
        val first = scrubPass()
        val second = scrubPass()
        println(
            "Layers scrub over ${CONTAINERS * (PER_CONTAINER + 1)} rows, ${scrub.size - 1} build step changes " +
                "(row bodies, tree bodies, node resolutions): first pass $first, second pass $second",
        )

        // In view: c0 and its first 7 shapes. Each build step change dims or lights at most 2 of them.
        val stepChanges = scrub.size - 1
        assertTrue(first.first <= 2 * stepChanges, "row bodies in the first pass: ${first.first}")
        assertTrue(second.first <= 2 * stepChanges, "row bodies in the second pass: ${second.first}")
        assertEquals(0, first.second, "the tree recomposed on a build step change")
        assertEquals(0, second.second, "the tree recomposed on a build step change")
        // Each build step resolves the slide's nodes once; a scrub back over it resolves nothing.
        assertTrue(first.third <= BEATS * CONTAINERS * (PER_CONTAINER + 1), "node resolutions in the first pass: ${first.third}")
        assertEquals(0, second.third, "node resolutions in the second pass")
    }

    private companion object {
        const val STEADY_ROWS = 12
        const val CONTAINERS = 10
        const val PER_CONTAINER = 20
        const val BEATS = 4
        const val FRAMES_PER_STEP = 5

        /** The Layers list shows 8 whole rows before it scrolls ([layersTreeHeightDp]). */
        const val VISIBLE_ROWS = 8
    }
}
