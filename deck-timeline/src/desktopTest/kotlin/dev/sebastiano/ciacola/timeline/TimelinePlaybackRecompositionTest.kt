package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Playback, scroll and zoom move the playhead and the header band's ticks on every frame. The
 * transport bar's readout and the header band read those values in the layout and draw phases, so
 * they recompose only when what they compose changes: the place in words for the readout, and which
 * ticks and seams are in view for the band (#226).
 */
@OptIn(ExperimentalTestApi::class)
class TimelinePlaybackRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val scopes = listOf(
        StudioCompositionProbe.TimelinePanelRoot,
        StudioCompositionProbe.TimelineTransportBar,
        StudioCompositionProbe.TimelinePlayheadReadout,
        StudioCompositionProbe.TimelineHeaderBand,
        StudioCompositionProbe.TimelineTrackRowContent,
    )

    /** What one interaction recomposed, and how often what the readout and the band compose changed. */
    private class Phase(val name: String, val recompositions: Map<String, Int>, val placeChanges: Int, val bandChanges: Int) {
        operator fun get(scope: String): Int = recompositions.getValue(scope)

        override fun toString() = "$name: $recompositions; the place in words changed $placeChanges times, " +
            "the band's composed items $bandChanges times"
    }

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun ComposeUiTest.readoutPlace(): String =
        onNodeWithTag("ciacola-doc-timeline-playhead-readout").fetchSemanticsNode()
            .config[SemanticsProperties.ContentDescription].joinToString()

    /**
     * What the band composes: its ticks and seams in view, the scrubber, the active slide and the
     * selection. Reading the semantics tree recomposes nothing.
     */
    private fun ComposeUiTest.bandState(controller: DocumentTimelineController): List<Any?> {
        val found = HashSet<String>()
        fun visit(node: SemanticsNode) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            if (tag != null && (tag.startsWith("ciacola-header-beat-") || tag.startsWith("ciacola-header-transition-"))) found += tag
            if (tag == "ciacola-header-viewport-scrubber") found += tag
            node.children.forEach(::visit)
        }
        visit(onAllNodesWithTag("ciacola-timeline-header-band", useUnmergedTree = true).fetchSemanticsNodes().single())
        return listOf(found, controller.currentPresentedSceneIndex, controller.selection)
    }

    private fun ComposeUiTest.measure(
        name: String,
        controller: DocumentTimelineController,
        times: Int,
        step: (Int) -> Unit,
    ): Phase {
        waitForIdle()
        val before = scopes.associateWith { counts[it]?.get() ?: 0 }
        var place = readoutPlace()
        var band = bandState(controller)
        var placeChanges = 0
        var bandChanges = 0
        repeat(times) { i ->
            runOnIdle { step(i) }
            waitForIdle()
            readoutPlace().let { if (it != place) placeChanges++; place = it }
            bandState(controller).let { if (it != band) bandChanges++; band = it }
        }
        val recompositions = before.mapValues { (scope, start) -> (counts[scope]?.get() ?: 0) - start }
        return Phase(name, recompositions, placeChanges, bandChanges)
    }

    @Test
    fun `playback, scroll and zoom recompose the readout and the header band only when what they compose changes`() =
        runComposeUiTest {
            val controller = TimelineFixtures.controller()
            val surface = TimelineSurface.Docked
            val viewport = controller.viewport
            StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1_300.dp, 420.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, surface = surface, onGoToSlide = {})
                    }
                }
            }
            waitForIdle()
            val totalMs = controller.snapshot.snapshot.totalDurationMs
            assertTrue(totalMs > PLAYBACK_START_MS + PLAYBACK_FRAMES * FRAME_MS, "the fixture deck plays for longer than the test")
            // Off the deck's first build step first: there Previous is disabled, a state the bar shows.
            runOnIdle { controller.seekToMs(PLAYBACK_START_MS, allowCrossSlide = true) }

            // Playback, the whole deck in view: the Studio playback driver moves the playhead once per frame.
            fun play(name: String, startMs: Int): Phase {
                runOnIdle { controller.isPlaying = true }
                val phase = measure(name, controller, PLAYBACK_FRAMES) { i ->
                    controller.syncPlayheadFromStage(startMs + (i + 1) * FRAME_MS)
                }
                runOnIdle { controller.isPlaying = false }
                return phase
            }
            val playback = play("$PLAYBACK_FRAMES playback frames, whole deck in view", PLAYBACK_START_MS)
            val endMs = PLAYBACK_START_MS + PLAYBACK_FRAMES * FRAME_MS
            val shown = onNodeWithTag("ciacola-doc-timeline-playhead-readout").fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString { it.text }
            assertTrue(shown.startsWith("${formatTimelineReadoutTime(endMs, totalMs)} · Slide "), "the readout shows the last frame: $shown")

            // Zoomed in, so the deck is wider than the panel: there is room to scroll, and playback pages.
            runOnIdle {
                viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = surface)
                viewport.scrollHorizontallyTo(0f, surface)
            }
            val scroll = measure("$SCROLL_STEPS scroll steps", controller, SCROLL_STEPS) {
                viewport.userScrollHorizontallyBy(SCROLL_STEP_PX, surface)
            }
            val zoom = measure("$ZOOM_STEPS zoom steps", controller, ZOOM_STEPS) { i ->
                viewport.zoomBy(if (i % 2 == 0) 1.08f else 0.95f, anchorX = 300f, surface = surface)
            }
            runOnIdle {
                viewport.setZoomDpPerMs(0.4f, anchorX = 0f, surface = surface)
                viewport.scrollHorizontallyTo(0f, surface)
                controller.seekToMs(PLAYBACK_START_MS, allowCrossSlide = true)
            }
            val followed = play("$PLAYBACK_FRAMES playback frames, zoomed in and following", PLAYBACK_START_MS)

            val phases = listOf(playback, scroll, zoom, followed)
            println("#226 playback, scroll and zoom recompositions:")
            phases.forEach { println("  $it") }

            for (phase in phases) {
                assertEquals(0, phase[StudioCompositionProbe.TimelinePanelRoot], "panel root, ${phase.name}")
                assertEquals(0, phase[StudioCompositionProbe.TimelineTransportBar], "transport bar, ${phase.name}")
                assertEquals(0, phase[StudioCompositionProbe.TimelineTrackRowContent], "track rows, ${phase.name}")
                // Before #226 the readout recomposed on every playback frame (60 of 60).
                assertEquals(phase.placeChanges, phase[StudioCompositionProbe.TimelinePlayheadReadout], "readout, ${phase.name}")
                // Before #226 the band recomposed on every scroll and zoom step (20 of 20).
                assertEquals(phase.bandChanges, phase[StudioCompositionProbe.TimelineHeaderBand], "header band, ${phase.name}")
            }
            assertTrue(playback.placeChanges in 1 until PLAYBACK_FRAMES, "playback crosses a build step: $playback")
            assertTrue(scroll.bandChanges < SCROLL_STEPS && zoom.bandChanges < ZOOM_STEPS, "most steps keep the same items in view")
            assertTrue(followed.bandChanges > 0, "zoomed in, playback pages the timeline: $followed")
        }

    private companion object {
        const val PLAYBACK_START_MS = 100
        const val PLAYBACK_FRAMES = 60
        const val FRAME_MS = 33
        const val SCROLL_STEPS = 20
        const val SCROLL_STEP_PX = 12f
        const val ZOOM_STEPS = 20
    }
}
