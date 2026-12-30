package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /** [doc] with three steps, where the last one has a [change] of its own. */
    private fun withLastStep(change: JsonObject) = doc.copy(
        slides = doc.slides.map { s ->
            s.copy(beats = List(3) { BeatSpec() }, nodes = s.nodes.map { it.copy(builds = listOf(Build.Change(beat = 2, set = change))) })
        },
    )

    private fun ownHeight(h: Double) = buildJsonObject { put("frame", buildJsonObject { put("h", h) }) }

    private fun heights(store: DeckDocumentStore): List<Double?> {
        val node = store.document.slides.single().nodes.single()
        return (0..2).map { JsonMergePatch.resolveNodeAtBeat(node, it).frame?.h }
    }

    private fun typeOnFirstStep(store: DeckDocumentStore, text: String) {
        val controller = DocumentElementInspectorController(store).apply { textHeightMeasurer = perLine }
        controller.selectLocation("s1", 0)
        controller.selectNode("eyebrow")
        controller.applyWholeTextReplacement(text)
    }

    @Test
    fun `a new line on the first step also grows a later step with a height of its own, in one undo step`() {
        val steps = withLastStep(ownHeight(60.0))
        val store = DeckDocumentStore(steps, initialLoad = DeckLoadState.Loaded)

        typeOnFirstStep(store, "FOUNDATION /\nPROVISIONAL")
        assertEquals(listOf<Double?>(88.0, 88.0, 88.0), heights(store), "the last step shows the new line too")

        store.undo()
        assertEquals(steps, store.document)
    }

    @Test
    fun `a new line on the first step leaves a later step with a text of its own alone`() {
        val ownText = JsonObject(ownHeight(20.0) + JsonMergePatch.nestedPatch(listOf("text", "value"), JsonPrimitive("OTHER")))
        val store = DeckDocumentStore(withLastStep(ownText), initialLoad = DeckLoadState.Loaded)

        typeOnFirstStep(store, "FOUNDATION /\nPROVISIONAL")
        assertEquals(listOf<Double?>(88.0, 88.0, 20.0), heights(store), "the text of the last step did not change")
    }

    @Test
    fun `a text of the same height on the first step leaves the small frame of a later step alone`() {
        val store = DeckDocumentStore(withLastStep(ownHeight(20.0)), initialLoad = DeckLoadState.Loaded)

        typeOnFirstStep(store, "FOUNDATION")
        assertEquals(listOf<Double?>(44.0, 44.0, 20.0), heights(store))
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

    /** One line that lays out as tall as its size, 40 when the text has none. */
    private val bySize = DocumentTextHeightMeasurer { payload, _ -> payload.size ?: 40.0 }

    private fun sizeController(store: DeckDocumentStore, beat: Int = 0) =
        DocumentElementInspectorController(store).apply {
            textHeightMeasurer = bySize
            selectLocation("s1", beat)
            selectNode("eyebrow")
        }

    private fun sizeProperty() = GridProperty(
        label = "Size", tag = "size", undoLabel = "Edit Size", keyPath = listOf("text", "size"),
        read = { _, t -> t.resolved.text?.size ?: 40.0 },
        write = { v -> JsonMergePatch.nestedPatch(listOf("text", "size"), JsonPrimitive(v)) },
    )

    @Test
    fun `a bigger size in the inspector grows the frame, in one undo step`() {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = sizeController(store)

        GridPropertyEditor(controller, sizeProperty(), controller.editTargets()).commit(120.0)
        assertEquals(120.0, frameHeight(store))

        GridPropertyEditor(controller, sizeProperty(), controller.editTargets()).commit(50.0)
        assertEquals(120.0, frameHeight(store), "a smaller size keeps the frame, as in the stage toolbar")

        store.undo()
        store.undo()
        assertEquals(doc, store.document)
    }

    @Test
    fun `dragging the size up and back down leaves the frame as it was`() {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = sizeController(store)
        val editor = GridPropertyEditor(controller, sizeProperty(), controller.editTargets())

        editor.scrubStart()
        editor.scrub(100.0)
        assertEquals(140.0, frameHeight(store), "the frame follows the drag")
        editor.scrub(2.0)
        editor.scrubEnd()

        assertEquals(42.0, store.document.slides.single().nodes.single().text?.size)
        assertEquals(44.0, frameHeight(store))
    }

    @Test
    fun `a size for this build grows the frame of this build only`() {
        val steps = doc.copy(slides = doc.slides.map { it.copy(beats = List(3) { BeatSpec() }) })
        val store = DeckDocumentStore(steps, initialLoad = DeckLoadState.Loaded)
        val controller = sizeController(store, beat = 2)
        controller.editAllBuilds = false

        GridPropertyEditor(controller, sizeProperty(), controller.editTargets()).commit(120.0)
        val node = store.document.slides.single().nodes.single()
        assertEquals(listOf(44.0, 44.0, 120.0), (0..2).map { JsonMergePatch.resolveNodeAtBeat(node, it).frame?.h })
    }

    @Test
    fun `a font that the pick adds to the deck is the one that is measured`() {
        val tall = DocumentTextHeightMeasurer { _, _ -> 130.0 }
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = sizeController(store)
        controller.textHeightMeasurer = object : DocumentTextHeightMeasurer {
            override fun heightAt(payload: TextPayload, frameWidth: Double) = 40.0
            override fun forDocument(edited: DeckDocument) = if (edited.fonts.any { it.family == "Tall" }) tall else this
        }

        controller.setTextFont("Tall", declare = listOf(DeckFontDeclaration(family = "Tall", src = "Tall.ttf", weight = 400)))
        assertEquals("Tall", store.document.slides.single().nodes.single().text?.font)
        assertEquals(130.0, frameHeight(store))
    }

    @Test
    fun `resetting to a bigger size grows the frame, and other text edits leave it alone`() {
        val small = doc.copy(slides = doc.slides.map { s ->
            s.copy(nodes = s.nodes.map { it.copy(frame = it.frame?.copy(h = 20.0), text = it.text?.copy(size = 20.0)) })
        })
        val store = DeckDocumentStore(small, initialLoad = DeckLoadState.Loaded)
        val controller = sizeController(store)

        controller.resetPropertyAtCurrentBeat("Reset Size", listOf("text", "size"))
        assertEquals(40.0, frameHeight(store))

        val overflowing = DeckDocumentStore(
            small.copy(slides = small.slides.map { s -> s.copy(nodes = s.nodes.map { it.copy(text = it.text?.copy(size = 90.0)) }) }),
            initialLoad = DeckLoadState.Loaded,
        )
        sizeController(overflowing).applyPatchAtCurrentBeat("Color", JsonMergePatch.nestedPatch(listOf("text", "color"), JsonPrimitive("accent")))
        assertEquals(20.0, frameHeight(overflowing), "a color needs no more room")
    }
}
