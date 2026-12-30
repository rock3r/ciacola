package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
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
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Counts how many Layers rows recompose for each everyday change, on a slide of 25 layers with a
 * container. Only the rows that show the change recompose: the old and new rows for a selection
 * change, the two rows the ring moves between, a hovered row only when hovering shows its
 * `Go to Build N` link, and none for an edit that does not change what a row shows or for playback
 * within one build step.
 *
 * A row has two scopes: its body (menu area and tooltip) and its content (highlight, name, dimming
 * and link). Both are counted. The list shows 8 rows, so 8 is "every row in view".
 */
@OptIn(ExperimentalTestApi::class)
class LayersRowRecompositionTest {

    private val bodies = AtomicInteger()
    private val contents = AtomicInteger()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    /** Rows in view: title, subtitle, group, g0 to g4. Out of view: g5 and s0 to s15. */
    private fun doc(): DeckDocument {
        fun text(id: String, value: String, y: Double) = NodeSpec(
            id = id,
            frame = FrameSpec(x = 80.0, y = y, w = 800.0, h = 80.0),
            text = TextPayload(value = RichTextValue.Plain(value)),
        )
        fun shape(id: String, x: Double, y: Double, enterBeat: Int? = null) = NodeSpec(
            id = id,
            frame = FrameSpec(x = x, y = y, w = 60.0, h = 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
            builds = enterBeat?.let { listOf(Build.Enter(beat = it, effect = "fade", durationMs = 300)) }.orEmpty(),
        )
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 80.0, y = 300.0, w = 600.0, h = 120.0),
            stack = ContainerPayload(children = (0 until 6).map { shape("g$it", 70.0 * it, 0.0, enterBeat = if (it == 2) 1 else null) }),
        )
        val shapes = (0 until 16).map { shape("s$it", 70.0 * it, 600.0) }
        return DeckDocument(
            id = "layers-rows",
            title = "Layers rows",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(text("title", "Title", 80.0), text("subtitle", "Subtitle", 180.0), group) + shapes,
                ),
            ),
        )
    }

    private fun ComposeUiTest.show(): DocumentElementInspectorController {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        StudioCompositionProbe.listener = {
            when (it) {
                StudioCompositionProbe.LayersTreeRow -> bodies.incrementAndGet()
                StudioCompositionProbe.LayersTreeRowContent -> contents.incrementAndGet()
            }
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 600.dp)) { DocumentLayersTree(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    /** Row bodies and row contents that recompose during [change]. */
    private fun ComposeUiTest.during(change: () -> Unit): Pair<Int, Int> {
        waitForIdle()
        val b = bodies.get()
        val c = contents.get()
        change()
        waitForIdle()
        return (bodies.get() - b) to (contents.get() - c)
    }

    private fun ComposeUiTest.row(id: String) = onNodeWithTag("ciacola-doc-node-item-$id", useUnmergedTree = true)

    private fun report(name: String, counts: Pair<Int, Int>) =
        println("Layers rows recomposed, $name: ${counts.first} bodies, ${counts.second} contents")

    /** Asserts that at most [rows] row bodies and contents recompose, with a margin of [MARGIN]. */
    private fun assertAtMost(rows: Int, counts: Pair<Int, Int>, what: String) {
        assertTrue(counts.first <= rows + MARGIN, "$what: ${counts.first} row bodies recomposed, expected at most $rows")
        assertTrue(counts.second <= rows + MARGIN, "$what: ${counts.second} row contents recomposed, expected at most $rows")
    }

    @Test
    fun `a selection change recomposes only the rows it selects and leaves`() = runComposeUiTest {
        val controller = show()
        assertEquals(VISIBLE_ROWS, bodies.get(), "each row in view composes once at first")
        runOnIdle { controller.selectNode("title") }
        val select = during { runOnIdle { controller.selectNode("subtitle") } }
        val additive = during { runOnIdle { controller.selectNode("g0", additive = true) } }
        val clear = during { runOnIdle { controller.selectNode(null) } }
        report("selection title to subtitle", select)
        report("Shift-selection of g0", additive)
        report("selection cleared", clear)
        assertAtMost(2, select, "selection title to subtitle")
        assertAtMost(2, additive, "Shift-selection of g0")
        assertAtMost(2, clear, "selection cleared")
    }

    @Test
    fun `the arrows and Enter in the focused tree recompose only the rows they move between`() = runComposeUiTest {
        val controller = show()
        runOnIdle { controller.selectNode("title") }
        val list = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        val down = during { list.performKeyInput { pressKey(Key.DirectionDown) } }
        val enter = during { list.performKeyInput { pressKey(Key.Enter) } }
        report("arrow Down moves the highlight", down)
        report("Enter selects the highlighted row", enter)
        assertEquals("subtitle", controller.selectedNodeId)
        assertAtMost(2, down, "arrow Down moves the highlight")
        assertAtMost(2, enter, "Enter selects the highlighted row")
    }

    @Test
    fun `a hover recomposes only the rows it enters and leaves`() = runComposeUiTest {
        show()
        val enter = during { row("title").performMouseInput { moveTo(center) } }
        val move = during { row("subtitle").performMouseInput { moveTo(center) } }
        // g2 is absent on build step 0: hovering its row shows its `Go to Build Step 2` link.
        val absent = during { row("g2").performMouseInput { moveTo(center) } }
        onNodeWithTag("ciacola-doc-node-go-to-build-g2", useUnmergedTree = true).assertExists()
        report("hover enters title", enter)
        report("hover moves title to subtitle", move)
        report("hover moves to g2, absent on the build step", absent)
        assertAtMost(1, enter, "hover enters title")
        assertAtMost(2, move, "hover moves title to subtitle")
        assertAtMost(1, absent, "hover moves to g2")
    }

    @Test
    fun `an edit that leaves the names alone recomposes no row`() = runComposeUiTest {
        val controller = show()
        runOnIdle { controller.selectNode("subtitle") }
        val nudge = during { runOnIdle { controller.nudgeSelectedNodes(1.0, 0.0) } }
        val opacity = during { runOnIdle { controller.setOpacity(0.5) } }
        runOnIdle { controller.selectNode("g1") }
        val childNudge = during { runOnIdle { controller.nudgeSelectedNodes(0.0, 1.0) } }
        report("nudge of subtitle", nudge)
        report("opacity edit of subtitle", opacity)
        report("nudge of g1, inside group", childNudge)
        assertAtMost(0, nudge, "nudge of subtitle")
        assertAtMost(0, opacity, "opacity edit of subtitle")
        assertAtMost(0, childNudge, "nudge of g1, and of the group that holds it")
    }

    @Test
    fun `playback recomposes no row within a build step and only the changed row across one`() = runComposeUiTest {
        val controller = show()
        // Playback reports every frame; the build step changes only at its boundaries.
        val frames = during { repeat(PLAYBACK_FRAMES) { runOnIdle { controller.selectLocation("s1", 0) }; waitForIdle() } }
        val step = during { runOnIdle { controller.selectLocation("s1", 1) } }
        report("$PLAYBACK_FRAMES playback frames on one build step", frames)
        report("playback crosses into build step 1", step)
        assertEquals(0 to 0, frames, "rows recomposed during playback on one build step")
        // g2 enters on build step 1: only its row lights up.
        assertAtMost(1, step, "playback crosses into build step 1")
    }

    private companion object {
        const val VISIBLE_ROWS = 8
        const val PLAYBACK_FRAMES = 30
        const val MARGIN = 1
    }
}
