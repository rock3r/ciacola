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
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The inspector switches a text node between a text box and a text area without moving its text. */
class TextLayoutSwitchTest {

    private val box = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 100.0, y = 200.0, w = 600.0),
        text = TextPayload(RichTextValue.Plain("Hello"), layout = TextLayouts.BOX),
    )

    @Test
    fun `a text box becomes a text area at the size it renders, shrinking to fit`() {
        val area = box.switchedToTextArea(renderedWidth = null, renderedHeight = 87.3)
        assertEquals(FrameSpec(x = 100.0, y = 200.0, w = 600.0, h = 87.5), area.frame, "the height rounds up to the half-unit grid")
        assertEquals(TextLayouts.AREA, area.text?.layout)
        assertTrue(area.text!!.shrinksToFit)
    }

    @Test
    fun `a text box without a width takes its rendered width`() {
        val widthless = box.copy(frame = FrameSpec(x = 100.0, y = 200.0))
        val area = widthless.switchedToTextArea(renderedWidth = 321.2, renderedHeight = 80.0)
        assertEquals(321.0, area.frame?.w)
        assertEquals(80.0, area.frame?.h)
    }

    @Test
    fun `a text area becomes a text box that keeps its text in place`() {
        val area = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 100.0, y = 200.0, w = 600.0, h = 300.0),
            text = TextPayload(RichTextValue.Plain("Hello"), verticalAlign = TextVerticalAligns.BOTTOM, autofit = true),
        )
        val bottom = area.switchedToTextBox(textHeight = 80.0)
        assertEquals(FrameSpec(x = 100.0, y = 420.0, w = 600.0, h = null), bottom.frame, "the bottom edge stays at 500")
        assertEquals(TextLayouts.BOX, bottom.text?.layout)
        assertNull(bottom.text?.verticalAlign)
        assertNull(bottom.text?.autofit)

        val middle = area.copy(text = area.text!!.copy(verticalAlign = TextVerticalAligns.MIDDLE)).switchedToTextBox(textHeight = 80.0)
        assertEquals(310.0, middle.frame?.y, "the centre stays at 350")

        val top = area.copy(text = area.text!!.copy(verticalAlign = null)).switchedToTextBox(textHeight = 80.0)
        assertEquals(200.0, top.frame?.y)
    }

    @Test
    fun `the controller switches the selection both ways as one undo step each`() {
        val doc = DeckDocument(
            id = "switch",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(box))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            textHeightMeasurer = DocumentTextHeightMeasurer { _, _ -> 64.0 }
        }
        controller.selectLocation("s1", 0)
        controller.selectNode("t")

        assertTrue(controller.switchTextLayout(toBox = false))
        val area = store.document.slides.single().nodes.single()
        assertEquals(64.0, area.frame?.h)
        assertTrue(area.text!!.shrinksToFit)

        assertTrue(controller.switchTextLayout(toBox = true))
        val back = store.document.slides.single().nodes.single()
        assertNull(back.frame?.h)
        assertTrue(back.text!!.isTextBox)
        assertNull(back.text?.autofit)
    }

    private fun builtController(node: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "switch-builds",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            textHeightMeasurer = DocumentTextHeightMeasurer { _, _ -> 64.0 }
        }
        controller.selectLocation("s1", 1)
        controller.selectNode("t")
        return store to controller
    }

    @Test
    fun `switching on a later build with This build leaves the earlier builds alone`() {
        val (store, controller) = builtController(box)
        controller.editAllBuilds = false
        assertTrue(controller.switchTextLayout(toBox = false))
        val node = store.document.slides.single().nodes.single()
        assertTrue(node.text!!.isTextBox, "the base is still a text box")
        assertNull(node.frame?.h)
        val atBuild = JsonMergePatch.resolveNodeAtBeat(node, 1)
        assertEquals(TextLayouts.AREA, atBuild.text?.layout)
        assertEquals(64.0, atBuild.frame?.h)
    }

    @Test
    fun `a change build that sets the layout follows the switch`() {
        val areaFromBuild = box.copy(
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = buildJsonObject {
                        put("text", buildJsonObject { put("layout", TextLayouts.AREA) })
                        put("frame", buildJsonObject { put("h", 300.0) })
                    },
                ),
            ),
        )
        val (store, controller) = builtController(areaFromBuild)
        assertTrue(controller.editAllBuilds)
        assertTrue(controller.switchTextLayout(toBox = true))
        val node = store.document.slides.single().nodes.single()
        val atBuild = JsonMergePatch.resolveNodeAtBeat(node, 1)
        assertTrue(atBuild.text!!.isTextBox, "the build no longer turns it back into an area: ${node.builds}")
        assertNull(atBuild.frame?.h)
        assertTrue(node.text!!.isTextBox)
    }
}
