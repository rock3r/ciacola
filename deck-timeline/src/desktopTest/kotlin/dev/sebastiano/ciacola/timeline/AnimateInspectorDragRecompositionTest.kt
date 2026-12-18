package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Dragging a build's bar changes its delay on every pointer move, and the Animate inspector shows
 * that build. Only the Delay field recomposes. The other number fields (duration, the curve's
 * points) and every choice control (start, delivery unit, quick curves) show the same values and
 * skip. Before this, each of them recomposed on every move.
 */
@OptIn(ExperimentalTestApi::class)
class AnimateInspectorDragRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun deck(): DeckDocument = DeckDocument(
        id = "animate-drag-recomposition",
        title = "Animate drag recomposition",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("first", "First line of text", 100.0, beat = 1),
                    text("second", "Second line of text", 250.0, beat = 2),
                ),
            ),
        ),
    )

    private fun text(id: String, value: String, y: Double, beat: Int) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain(value), style = "body"),
        builds = listOf(
            Build.Enter(beat = beat, effect = "fadeMove", durationMs = 300, curve = Curve.Bezier(0.25, 0.1, 0.25, 1.0)),
        ),
    )

    @Test
    fun `a bar drag recomposes only the inspector fields whose values change`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store, specimens = TimelineFixtures.specimens())
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "second" }
        controller.selectTrack(ref.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }

        runOnIdle { controller.beginGesture("Move bar") }
        repeat(STEPS) { i ->
            runOnIdle { controller.updateBuildTiming(ref.slideId, ref.nodeId, ref.buildIndex, delayMs = (i + 1) * 20, useActiveGesture = true) }
            waitForIdle()
        }
        runOnIdle { controller.commitActiveGesture() }
        waitForIdle()

        val fieldPrefix = "${StudioCompositionProbe.InspectorNumberField}:"
        val choicePrefix = "${StudioCompositionProbe.InspectorChoiceControl}:"
        val shown = counts.filterKeys { it.startsWith(fieldPrefix) || it.startsWith(choicePrefix) }.mapValues { it.value.get() }
        println("Animate inspector recompositions in $STEPS delay changes: $shown")

        val delay = shown["${fieldPrefix}track-delay"] ?: 0
        assertTrue(delay in 1..STEPS + 1, "the Delay field shows each new delay ($delay recompositions)")
        val others = shown.filterKeys { it != "${fieldPrefix}track-delay" }.filterValues { it > 0 }
        assertEquals(emptyMap(), others, "fields and choices whose values stay the same do not recompose")
    }

    /** Every field and choice the inspector shows, found by composing it once. */
    @Test
    fun `the inspector shows the fields this test watches`() = runComposeUiTest {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store, specimens = TimelineFixtures.specimens())
        val ref = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "second" }
        controller.selectTrack(ref.trackId)
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(360.dp, 3000.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        val keys = counts.keys
        for (tag in listOf("track-delay", "track-duration", "bezier-x1", "bezier-y2")) {
            assertTrue("${StudioCompositionProbe.InspectorNumberField}:$tag" in keys, "the inspector shows $tag: $keys")
        }
        for (tag in listOf("ciacola-track-start", "ciacola-inspector-curve-quick")) {
            assertTrue("${StudioCompositionProbe.InspectorChoiceControl}:$tag" in keys, "the inspector shows $tag: $keys")
        }
    }

    private companion object {
        const val STEPS = 10
    }
}
