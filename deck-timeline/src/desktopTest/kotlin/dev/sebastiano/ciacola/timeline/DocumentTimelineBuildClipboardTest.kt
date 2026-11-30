package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.input.key.Key
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio's Animation Painter: copying builds between nodes of matching and differing kinds. */
class DocumentTimelineBuildClipboardTest {

    private val sourceBuilds = listOf(
        Build.Enter(
            id = "in",
            beat = 1,
            effect = "rise",
            by = DeliveryBy.Character,
            stagger = Stagger(ms = 40, manual = mapOf("c0" to 200)),
            channels = mapOf("rotation" to MotionChannelSpec(from = 8.0, to = 0.0)),
            durationMs = 700,
        ),
        Build.Emphasis(beat = 2, effect = "pulse", repeat = BuildRepeat.Count(2), after = "title#in"),
        Build.Change(beat = 3, set = buildJsonObject { put("opacity", 0.5) }),
        Build.Exit(beat = 3, effect = "keyboard", by = DeliveryBy.Character),
    )

    private fun doc() = DeckDocument(
        id = "painter",
        title = "Painter",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "title", frame = FrameSpec(0.0, 0.0, 600.0, 120.0), text = TextPayload(RichTextValue.Plain("Hello")), builds = sourceBuilds),
                    NodeSpec(id = "caption", frame = FrameSpec(0.0, 200.0, 600.0, 80.0), text = TextPayload(RichTextValue.Plain("World"))),
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(0.0, 400.0, 200.0, 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Enter(beat = 1, effect = "dissolve"),
                            Build.Change(beat = 2, set = buildJsonObject { put("rotation", 45) }),
                        ),
                    ),
                ),
            ),
            SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "late", text = TextPayload(RichTextValue.Plain("Late"))))),
        ),
    )

    private fun DeckDocument.node(slide: String, id: String) = slides.first { it.id == slide }.nodes.first { it.id == id }

    @Test
    fun `copying keeps the effect builds and pasting onto text keeps their delivery`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        assertEquals(3, copied.builds.size, "changes describe the source's own content and are not copied")
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(doc(), "s0", "caption", copied)
        assertEquals(3, result.pasted)
        val builds = pasted.node("s0", "caption").builds
        val enter = builds[0] as Build.Enter
        assertNull(enter.id)
        assertEquals(DeliveryBy.Character, enter.by)
        assertEquals(emptyMap(), enter.stagger!!.manual)
        assertEquals(40, enter.stagger!!.ms)
        assertEquals(sourceBuilds[0].let { (it as Build.Enter).channels }, enter.channels)
        val emphasis = builds[1] as Build.Emphasis
        assertNull(emphasis.after)
        assertEquals(BuildRepeat.Count(2), emphasis.repeat)
    }

    @Test
    fun `pasting onto another kind adapts delivery, skips what cannot play and keeps the target's changes`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        val (pasted, result) = DocumentTimelineBuildClipboard.paste(doc(), "s0", "box", copied)
        assertEquals(2, result.pasted)
        assertTrue(result.skipped.single().contains("keyboard"), "${result.skipped}")
        val builds = pasted.node("s0", "box").builds
        // The box's own change stays; its old enter is replaced.
        assertEquals(listOf("change", "enter", "emphasis"), builds.map { it::class.simpleName!!.lowercase() })
        assertEquals(DeliveryBy.Whole, (builds[1] as Build.Enter).by)
    }

    @Test
    fun `beats clamp to the target slide`() {
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s0", doc().node("s0", "title")))
        val (pasted, _) = DocumentTimelineBuildClipboard.paste(doc(), "s1", "late", copied)
        assertTrue(pasted.node("s1", "late").builds.all { it.beat <= 1 })
    }

    @Test
    fun `the shortcut copies and pastes through the controller and undo restores the target`() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s0", 0, 0)
        controller.selectTracksForNode("s0", "title")
        assertTrue(controller.handleShortcut(Key.C, isCommandDown = true, isShiftDown = true))
        assertEquals(3, controller.copiedBuilds!!.builds.size)
        controller.selectTracksForNode("s0", "caption")
        assertTrue(controller.handleShortcut(Key.V, isCommandDown = true, isShiftDown = true))
        assertEquals(3, store.document.node("s0", "caption").builds.size)
        store.undo()
        assertTrue(store.document.node("s0", "caption").builds.isEmpty())
        // Pasting onto the source itself does nothing.
        controller.selectTracksForNode("s0", "title")
        assertNull(controller.pasteBuildsOntoInspectedNode())
    }
}
