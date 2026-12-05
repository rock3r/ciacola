package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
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
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A group resize reads each text node's layout at the active build, where a change build can switch it. */
class GroupResizeTextLayoutTest {

    private fun layoutAt(beat: Int, layout: String) = Build.Change(
        beat = beat,
        set = buildJsonObject { put("text", buildJsonObject { put("layout", layout) }) },
    )

    @Test
    fun `a group resize on a later build follows the layout of that build`() {
        // "toArea" is a text box at the base and a text area on build 1; "toBox" is the reverse.
        val toArea = NodeSpec(
            id = "toArea",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 200.0, h = 100.0),
            text = TextPayload(RichTextValue.Plain("One"), layout = TextLayouts.BOX),
            builds = listOf(layoutAt(1, TextLayouts.AREA)),
        )
        val toBox = NodeSpec(
            id = "toBox",
            frame = FrameSpec(x = 300.0, y = 0.0, w = 100.0, h = 100.0),
            text = TextPayload(RichTextValue.Plain("Two"), layout = TextLayouts.AREA),
            builds = listOf(layoutAt(1, TextLayouts.BOX)),
        )
        val doc = DeckDocument(
            id = "group-resize",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(toArea, toBox))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 1)
        controller.selectNodes(setOf("toArea", "toBox"), primaryId = "toArea")
        controller.editAllBuilds = false

        val startRects = mapOf("toArea" to Rect(0f, 0f, 200f, 100f), "toBox" to Rect(300f, 0f, 400f, 100f))
        assertTrue(controller.beginGroupResizeGesture(2))
        assertTrue(controller.updateGroupResizeGesture(Rect(0f, 0f, 400f, 100f), Rect(0f, 0f, 400f, 200f), startRects))
        controller.endGroupResizeGesture(commit = true)

        val nodes = store.document.slides.single().nodes.associateBy { it.id }
        val areaAtBuild = JsonMergePatch.resolveNodeAtBeat(nodes.getValue("toArea"), 1)
        assertEquals(200.0, areaAtBuild.frame?.h, "a text area on this build takes the new height")
        val boxAtBuild = JsonMergePatch.resolveNodeAtBeat(nodes.getValue("toBox"), 1)
        assertEquals(100.0, boxAtBuild.frame?.h, "a text box on this build gets no height written")
    }
}
