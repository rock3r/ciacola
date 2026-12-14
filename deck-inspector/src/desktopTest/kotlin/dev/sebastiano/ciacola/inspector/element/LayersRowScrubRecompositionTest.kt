package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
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

/**
 * Scrubbing the playhead across build steps moves the inspector's build step. A Layers row
 * recomposes only when what it shows on the new build step changes: its row's context menu area,
 * tooltip and glyph come with it, so a row that does not change does not recompose them either.
 *
 * The tree is a lazy list (#235): only the rows in view compose, so the rows that change sit at the
 * top, in view.
 */
@OptIn(ExperimentalTestApi::class)
class LayersRowScrubRecompositionTest {

    private val rowCompositions = AtomicInteger()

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
    fun `a build step change recomposes only the Layers rows it changes`() = runComposeUiTest {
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
        // changes one row: the node that enters on it.
        val steps = listOf(1, 2, 1, 0).map { beat -> beat to rowCompositionsDuring { controller.selectLocation("s1", beat) } }
        // The same build step again, as a scrub within one build step reports it.
        val sameStep = rowCompositionsDuring { controller.selectLocation("s1", 0) }

        println("Layers row recompositions per build step change (${STEADY_ROWS + 2} rows, $VISIBLE_ROWS in view): $steps, same step: $sameStep")
        steps.forEach { (beat, count) -> assertEquals(1, count, "rows recomposed moving to build step $beat") }
        assertEquals(0, sameStep, "rows recomposed on the same build step")
    }

    private companion object {
        const val STEADY_ROWS = 12

        /** The Layers list shows 8 whole rows before it scrolls ([layersTreeHeightDp]). */
        const val VISIBLE_ROWS = 8
    }
}
