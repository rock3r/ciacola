package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Timeline panel, its collapsed bar and the Animate pane read only the small values they show,
 * so an edit that changes nothing they show, or a scrub of the playhead, does not recompose their
 * roots (#229).
 */
@OptIn(ExperimentalTestApi::class)
class TimelineRootRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val roots = listOf(
        StudioCompositionProbe.TimelinePanelRoot,
        StudioCompositionProbe.TimelineCollapsedBarRoot,
        StudioCompositionProbe.MotionInspectorRoot,
        StudioCompositionProbe.TimelineTransportBar,
    )

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun DeckDocument.withOpacity(id: String, opacity: Double): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) n.copy(opacity = opacity) else n }) },
    )

    private fun ComposeUiTest.recompositionsDuring(times: Int, step: (Int) -> Unit): Map<String, Int> {
        waitForIdle()
        val before = roots.associateWith { counts[it]?.get() ?: 0 }
        repeat(times) { i ->
            runOnIdle { step(i) }
            waitForIdle()
        }
        return before.mapValues { (scope, start) -> (counts[scope]?.get() ?: 0) - start }
    }

    @Test
    fun `a non-timing edit and a scrub leave the timeline roots alone`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    Box(Modifier.size(1_300.dp, 420.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = true) }
                    Box(Modifier.size(1_300.dp, 80.dp)) { DocumentTimelineCollapsedBar(controller = controller) }
                }
            }
        }
        waitForIdle()
        val totalMs = controller.snapshot.snapshot.totalDurationMs
        assertTrue(totalMs > 0, "the fixture deck has a timeline")

        // An element's opacity, each edit then saved as autosave does: the timeline shows no opacity,
        // and the plan's timing does not change.
        val opacityEdits = recompositionsDuring(EDITS) { i ->
            controller.store.edit("Opacity") { it.withOpacity("s1:aside", 0.9 - i * 0.1) }
            controller.store.markSaved(controller.store.revision)
        }
        // Off the deck's first build step first: there Previous is disabled, a state the bar shows.
        runOnIdle { controller.seekToMs(SCRUB_START_MS, isTimelineScrub = true) }
        // Dragging the playhead along the ruler, within the first slide.
        val scrub = recompositionsDuring(SCRUB_STEPS) { i ->
            controller.seekToMs(SCRUB_START_MS + (i + 1) * 10, isTimelineScrub = true)
        }

        println("#229 Timeline root recompositions:")
        println("  $EDITS opacity edits, each saved: $opacityEdits")
        println("  $SCRUB_STEPS scrub steps: $scrub")

        assertEquals(0, opacityEdits.getValue(StudioCompositionProbe.MotionInspectorRoot), "Animate root, opacity edits")
        assertEquals(0, scrub.getValue(StudioCompositionProbe.TimelinePanelRoot), "panel root, scrub")
        assertEquals(0, scrub.getValue(StudioCompositionProbe.MotionInspectorRoot), "Animate root, scrub")
        // Only the playhead readout shows the playhead: the bar's buttons, chips and tooltips stay.
        assertEquals(0, scrub.getValue(StudioCompositionProbe.TimelineTransportBar), "transport bar, scrub")
        assertEquals(0, opacityEdits.getValue(StudioCompositionProbe.TimelinePanelRoot), "panel root, opacity edits")
        assertEquals(0, opacityEdits.getValue(StudioCompositionProbe.TimelineCollapsedBarRoot), "collapsed bar root, opacity edits")
    }

    private companion object {
        const val EDITS = 5
        const val SCRUB_STEPS = 20
        const val SCRUB_START_MS = 40
    }
}
