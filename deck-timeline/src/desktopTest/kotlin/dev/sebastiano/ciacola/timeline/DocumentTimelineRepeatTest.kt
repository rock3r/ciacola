package dev.sebastiano.ciacola.timeline

import kotlin.test.assertFalse
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio edits and timeline bars for repeated and looping emphasis builds. */
class DocumentTimelineRepeatTest {

    private fun doc() = DeckDocument(
        id = "repeat-timeline",
        title = "Repeat",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "word",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("Pulse")),
                        builds = listOf(Build.Emphasis(beat = 1, effect = "pulse", durationMs = 500)),
                    ),
                ),
            ),
        ),
    )

    private fun DocumentTimelineController.ref() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == "word" }

    private fun DeckDocumentStore.build() = document.slides.single().nodes.single().builds.single() as Build.Emphasis

    @Test
    fun `repeat edits re-plan the bar, label it and undo`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertEquals(500, controller.ref().trackPlan.durationMs)

        assertTrue(controller.setBuildRepeat(controller.ref(), BuildRepeat.Count(3)))
        assertEquals(BuildRepeat.Count(3), store.build().repeat)
        assertEquals(1500, controller.ref().trackPlan.durationMs)

        assertTrue(controller.setBuildAutoReverse(controller.ref(), true))
        assertEquals(3000, controller.ref().trackPlan.durationMs)
        val block = controller.snapshot.snapshot.tracks.single { it.trackId == controller.ref().trackId }.blocks.single()
        assertTrue(block.label.endsWith("×3"), block.label)
        assertTrue(block.autoReverse, "auto-reverse is an icon on the bar, not text in its label")
        assertFalse("⇄" in block.label, block.label)
        assertEquals(3000, block.durationMs)

        assertTrue(controller.setBuildRepeat(controller.ref(), BuildRepeat.Loop))
        assertEquals(1000, controller.ref().trackPlan.durationMs, "a loop counts one iteration")
        assertTrue("loop" in TimelineDisplayNames.buildKindLabel(store.build(), controller.ref().trackPlan.kind))

        store.undo()
        assertEquals(BuildRepeat.Count(3), store.build().repeat)
        store.undo()
        assertEquals(false, store.build().autoReverse)
    }

    @Test
    fun `a single pass removes the field`() {
        val d = DocumentTimelineRepeatEdits.setRepeat(doc(), "s0", "word", 0, BuildRepeat.Count(4))
        val single = DocumentTimelineRepeatEdits.setRepeat(d, "s0", "word", 0, BuildRepeat.Count(1))
        assertNull((single.slides.single().nodes.single().builds.single() as Build.Emphasis).repeat)
        assertEquals(1, DocumentTimelineRepeatEdits.count(Build.Emphasis(beat = 1, effect = "pulse", repeat = BuildRepeat.Loop)))
        assertEquals("", TimelineDisplayNames.repeatSuffix(Build.Emphasis(beat = 1, effect = "pulse")))
    }

    @Test
    fun `resizing a repeated bar sets the per-pass duration`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.setBuildRepeat(controller.ref(), BuildRepeat.Count(3)))
        assertEquals(533, DocumentTimelineMutationSupport.buildDurationForTotalSpan(controller.snapshot, controller.ref(), 1600))
        assertTrue(controller.setBuildAutoReverse(controller.ref(), true))
        assertEquals(400, DocumentTimelineMutationSupport.buildDurationForTotalSpan(controller.snapshot, controller.ref(), 2400))
    }
}
