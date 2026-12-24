package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Editing text grows its frame so a new line never renders outside it, and never shrinks it (#191). */
class TextFrameAutoGrowTest {

    private val doc = DeckDocument(
        id = "auto-grow",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "eyebrow",
                        frame = FrameSpec(x = 128.0, y = 120.0, w = 800.0, h = 44.0),
                        text = TextPayload(value = RichTextValue.Plain("FOUNDATION / PROVISIONAL")),
                    ),
                ),
            ),
        ),
    )

    /** 44 units per line, as if the eyebrow style laid out one line at 44. */
    private val perLine = DocumentTextHeightMeasurer { payload, _ -> 44.0 * (payload.value.plainText.count { it == '\n' } + 1) }

    private fun frameHeight(store: DeckDocumentStore) =
        store.document.slides.single().nodes.single().frame?.h

    @Test
    fun `a new line grows the frame to fit, and removing it never shrinks the frame`() {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { textHeightMeasurer = perLine }
        controller.selectLocation("s1", 0)
        controller.selectNode("eyebrow")

        controller.applyWholeTextReplacement("FOUNDATION /\nPROVISIONAL")
        assertEquals(88.0, frameHeight(store), "two lines need 88")

        controller.applyWholeTextReplacement("FOUNDATION / PROVISIONAL")
        assertEquals(88.0, frameHeight(store), "the frame does not shrink back on its own")
    }

    @Test
    fun `a text area that shrinks to fit keeps its frame when text is added`() {
        val autofitDoc = doc.copy(
            slides = doc.slides.map { s ->
                s.copy(nodes = s.nodes.map { it.copy(text = it.text?.copy(autofit = true)) })
            },
        )
        val store = DeckDocumentStore(autofitDoc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { textHeightMeasurer = perLine }
        controller.selectLocation("s1", 0)
        controller.selectNode("eyebrow")

        controller.applyWholeTextReplacement("FOUNDATION /\nPROVISIONAL")
        assertEquals(44.0, frameHeight(store), "the text shrinks instead")
    }

    @Test
    fun `a new line on every build keeps the taller frame of a later build`() {
        val taller = Build.Change(beat = 2, set = buildJsonObject { put("frame", buildJsonObject { put("h", 300.0) }) })
        val builds = doc.copy(
            slides = doc.slides.map { s ->
                s.copy(beats = List(3) { BeatSpec() }, nodes = s.nodes.map { it.copy(builds = listOf(taller)) })
            },
        )
        val store = DeckDocumentStore(builds, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { textHeightMeasurer = perLine }
        controller.selectLocation("s1", 1)
        controller.selectNode("eyebrow")
        controller.editAllBuilds = true

        controller.applyWholeTextReplacement("FOUNDATION /\nPROVISIONAL")
        val node = store.document.slides.single().nodes.single()
        assertEquals(listOf(88.0, 88.0, 300.0), (0..2).map { JsonMergePatch.resolveNodeAtBeat(node, it).frame?.h })
    }

    @Test
    fun `text that still fits leaves the frame alone`() {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { textHeightMeasurer = perLine }
        controller.selectLocation("s1", 0)
        controller.selectNode("eyebrow")

        controller.applyWholeTextReplacement("FOUNDATION")
        assertEquals(44.0, frameHeight(store))
    }
}
