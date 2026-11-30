package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Animate inspector's stagger Reverse toggle on piece builds that are not text. */
class DocumentTimelineReverseTest {

    @Test
    fun `reverse toggles a child delivery stagger and re-plans the pieces`() {
        val children = listOf("a", "b", "c").mapIndexed { i, id ->
            NodeSpec(id = id, frame = FrameSpec(i * 200.0, 0.0, 100.0, 100.0), text = TextPayload(RichTextValue.Plain(id)))
        }
        val doc = DeckDocument(
            id = "reverse",
            title = "Reverse",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "box",
                            frame = FrameSpec(0.0, 0.0, 800.0, 200.0),
                            stack = ContainerPayload(children = children),
                            builds = listOf(Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = Stagger(ms = 100), durationMs = 300)),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun ref() = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "box" }
        assertEquals(listOf(0, 100, 200), controller.fragmentSlotsFor(ref()).map { it.startMs }, "before")

        assertTrue(controller.updateTextMorphStagger(ref(), reverse = true))
        assertEquals(true, (store.document.slides.single().nodes.single().builds.single() as Build.Exit).stagger?.reverse)
        assertEquals(listOf(200, 100, 0), controller.fragmentSlotsFor(ref()).map { it.startMs })
        store.undo()
        assertEquals(false, (store.document.slides.single().nodes.single().builds.single() as Build.Exit).stagger?.reverse, "after undo")
    }
}
