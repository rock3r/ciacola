package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Measures what the Timeline track list costs Compose on a large deck in the `All` scope: recompose
 * scopes entered and bytes allocated while the playhead crosses slides, and while a build's
 * duration is edited (#235).
 *
 * It is a measurement, run before and after a change to compare; the numbers go to standard output
 * with the `[track-list-cost]` prefix. It asserts one thing: a scrub recomposes no track list item,
 * because the rows it shows do not change.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeRuntimeApi::class)
class TimelineTrackListCostTest {

    private class ScopeCounter : CompositionObserver {
        var scopesEntered = 0
        var compositions = 0

        fun reset() {
            scopesEntered = 0
            compositions = 0
        }

        override fun onBeginComposition(composition: ObservableComposition) {
            compositions++
        }

        override fun onScopeEnter(scope: RecomposeScope) {
            scopesEntered++
        }

        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit
        override fun onScopeExit(scope: RecomposeScope) = Unit
        override fun onEndComposition(composition: ObservableComposition) = Unit
        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit
        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private val itemCompositions = AtomicInteger()
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private class Sample(val scopes: Int, val compositions: Int, val items: Int, val bytes: Long)

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun ComposeUiTest.measure(counter: ScopeCounter, times: Int, step: (Int) -> Unit): Sample {
        waitForIdle()
        counter.reset()
        itemCompositions.set(0)
        val startBytes = threads.totalThreadAllocatedBytes
        repeat(times) { i ->
            runOnIdle { step(i) }
            waitForIdle()
        }
        val bytes = threads.totalThreadAllocatedBytes - startBytes
        return Sample(counter.scopesEntered, counter.compositions, itemCompositions.get(), bytes)
    }

    private fun DeckDocument.withDuration(nodeId: String, durationMs: Int): DeckDocument = copy(
        slides = slides.map { s ->
            s.copy(
                nodes = s.nodes.map { n ->
                    if (n.id != nodeId) n else n.copy(builds = n.builds.map { b -> (b as Build.Enter).copy(durationMs = durationMs) })
                },
            )
        },
    )

    @Test
    fun `the track list reports its cost on a large deck`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck(slideCount = SLIDES))
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        val counter = ScopeCounter()
        StudioCompositionProbe.listener = { if (it == StudioCompositionProbe.TimelineTrackListItem) itemCompositions.incrementAndGet() }
        setContent {
            val composition = currentComposer.composition
            DisposableEffect(composition) {
                val handle = composition.setObserver(counter)
                onDispose { handle?.dispose() }
            }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 700.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
        val slideStarts = controller.snapshot.snapshot.slides.map { it.startMs }
        assertTrue(slideStarts.size == SLIDES, "the deck is planned")

        // Warm up: class loading and caches do not count.
        measure(counter, 6) { i -> controller.seekToMs(slideStarts[i % 3] + 1, allowCrossSlide = true, isTimelineScrub = true) }

        // The playhead crosses into the next slide on every step, as a scrub along the ruler does.
        val crossing = measure(counter, SCRUB_STEPS) { i ->
            controller.seekToMs(slideStarts[(i + 1) % 8] + 1, allowCrossSlide = true, isTimelineScrub = true)
        }
        // Inside one slide: the rows and the model stay the same.
        val within = measure(counter, SCRUB_STEPS) { i ->
            controller.seekToMs(slideStarts[1] + 1 + i * 5, allowCrossSlide = true, isTimelineScrub = true)
        }
        // A timing edit: one build's duration, so the plan and one row's bar change.
        val edits = measure(counter, EDITS) { i ->
            controller.store.edit("Duration") { it.withDuration("big-1:a", 300 + (i + 1) * 20) }
        }

        val report = buildString {
            appendLine("[track-list-cost] slides=$SLIDES rows=${controller.snapshot.snapshot.tracks.size}")
            fun line(name: String, steps: Int, s: Sample) = appendLine(
                "[track-list-cost] $name steps=$steps scopesEntered=${s.scopes} (${s.scopes / steps}/step) " +
                    "compositions=${s.compositions} trackItems=${s.items} allocatedKiB=${s.bytes / 1024} (${s.bytes / 1024 / steps}/step)",
            )
            line("crossSlideScrub", SCRUB_STEPS, crossing)
            line("withinSlideScrub", SCRUB_STEPS, within)
            line("durationEdit", EDITS, edits)
        }
        print(report)
        assertTrue(crossing.scopes > 0 && edits.scopes > 0, report)
        // The rows do not change when the playhead moves to another slide, so no item recomposes.
        assertEquals(0, crossing.items, report)
        assertEquals(0, within.items, report)
    }

    private companion object {
        const val SLIDES = 60
        const val SCRUB_STEPS = 40
        const val EDITS = 10
    }
}
