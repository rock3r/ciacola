package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.Vec2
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

    /** The area that a text box without a width becomes in a group at [scale], when the stage draws it [drawn]. */
    private fun areaInGroup(scale: Double, drawn: Rect): NodeSpec {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 400.0),
            scale = ScaleValue.Uniform(scale),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(box.copy(frame = FrameSpec(x = 100.0, y = 50.0)))),
        )
        val (store, controller) = builtController(group)
        controller.stageBoundsProvider = { id -> drawn.takeIf { id == "t" } }
        assertTrue(controller.switchTextLayout(toBox = false))
        return store.document.slides.single().nodes.single().children.single()
    }

    @Test
    fun `a text box without a width in a scaled group keeps its own width`() {
        // 300 units wide in the group, which draws it at twice that size.
        val area = areaInGroup(scale = 2.0, drawn = Rect(400f, 200f, 1000f, 328f))
        assertEquals(FrameSpec(x = 100.0, y = 50.0, w = 300.0, h = 64.0), area.frame)
    }

    @Test
    fun `a text box without a width in a group without a scale takes the width that the stage draws`() {
        val area = areaInGroup(scale = 1.0, drawn = Rect(300f, 150f, 600f, 214f))
        assertEquals(FrameSpec(x = 100.0, y = 50.0, w = 300.0, h = 64.0), area.frame)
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

    /** A middle aligned text area, 300 tall, that moves from Y 200 to Y 500 on build 1. */
    private val movingArea = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 100.0, y = 200.0, w = 600.0, h = 300.0),
        text = TextPayload(RichTextValue.Plain("Hello"), layout = TextLayouts.AREA, verticalAlign = TextVerticalAligns.MIDDLE),
        builds = listOf(Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("y", 500.0) }) })),
    )

    private fun assertBoxesInPlace(store: DeckDocumentStore) {
        val node = store.document.slides.single().nodes.single()
        // The text is 64 tall, so its top was (300 - 64) / 2 = 118 below the top of the area.
        for ((beat, y) in listOf(0 to 318.0, 1 to 618.0)) {
            val shown = JsonMergePatch.resolveNodeAtBeat(node, beat)
            assertTrue(shown.text!!.isTextBox, "build $beat is a text box")
            assertEquals(FrameSpec(x = 100.0, y = y, w = 600.0), shown.frame, "the text stays in place on build $beat")
            assertNull(shown.text?.verticalAlign)
        }
    }

    @Test
    fun `switching on all builds keeps the position of each build`() {
        val (store, controller) = builtController(movingArea)
        assertTrue(controller.editAllBuilds)
        assertTrue(controller.switchTextLayout(toBox = true))
        assertBoxesInPlace(store)
        store.undo()
        assertEquals(movingArea, store.document.slides.single().nodes.single(), "one undo step")
    }

    @Test
    fun `switching on the first build keeps the text in place on a build that moves it`() {
        val (store, controller) = builtController(movingArea)
        controller.selectLocation("s1", 0)
        controller.selectNode("t")
        assertTrue(controller.switchTextLayout(toBox = true))
        assertBoxesInPlace(store)
    }

    @Test
    fun `switching keeps the text in place on both of two changes on one build`() {
        val twice = listOf(500.0, 700.0).map { y -> Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("y", y) }) }) }
        for (allBuilds in listOf(true, false)) {
            val (store, controller) = builtController(movingArea.copy(builds = twice))
            controller.selectLocation("s1", 0)
            controller.selectNode("t")
            controller.editAllBuilds = allBuilds
            assertTrue(controller.switchTextLayout(toBox = true))
            val node = store.document.slides.single().nodes.single()
            assertEquals(listOf(618.0, 818.0), node.builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(node, it).frame?.y }, "all builds: $allBuilds")
        }
    }

    /** Where the text's top-left corner draws, for a frame [height] tall whose text starts [shift] below its top. */
    private fun textCorner(node: NodeSpec, height: Double, shift: Double = 0.0): Vec2 {
        val frame = node.frame!!
        val x = frame.x!!.toFloat()
        val y = frame.y!!.toFloat()
        return NodeDrawTransform.matrix(node, Rect(x, y, x + frame.w!!.toFloat(), y + height.toFloat())).mapPoint(0.0, shift)
    }

    private fun assertTextInPlace(area: NodeSpec, box: NodeSpec, what: String) {
        val height = area.frame!!.h!!
        val shift = when (area.text?.verticalAlign) {
            TextVerticalAligns.MIDDLE -> (height - 64.0) / 2.0
            TextVerticalAligns.BOTTOM -> height - 64.0
            else -> 0.0
        }
        assertTrue(box.text!!.isTextBox, what)
        val before = textCorner(area, height, shift)
        val after = textCorner(box, 64.0)
        // The position is on half units.
        assertEquals(before.x, after.x, 0.3, "$what: x of the text's corner")
        assertEquals(before.y, after.y, 0.3, "$what: y of the text's corner")
    }

    @Test
    fun `a turned area moves so its text stays where it is drawn`() {
        val area = movingArea.copy(
            frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 400.0),
            rotation = 90.0,
            text = movingArea.text!!.copy(verticalAlign = null),
            builds = emptyList(),
        )
        val (store, controller) = builtController(area)
        assertTrue(controller.switchTextLayout(toBox = true))
        // The text is the right-hand 64 units of the turned area, centred on (368, 200).
        assertEquals(FrameSpec(x = 168.0, y = 168.0, w = 400.0), store.document.slides.single().nodes.single().frame)
        store.undo()
        assertEquals(area, store.document.slides.single().nodes.single(), "one undo step")
    }

    @Test
    fun `a turned or scaled area about any origin keeps its text where it is drawn`() {
        val transforms = mapOf<String, (NodeSpec) -> NodeSpec>(
            "turned 30" to { it.copy(rotation = 30.0) },
            "scaled 2" to { it.copy(scale = ScaleValue.Uniform(2.0)) },
            "stretched 1.5" to { it.copy(scale = ScaleValue.NonUniform(1.0, 1.5)) },
            "turned about its top left corner" to { it.copy(rotation = 90.0, origin = Vec2(0.0, 0.0)) },
            "turned and scaled about another origin" to {
                it.copy(rotation = -120.0, scale = ScaleValue.NonUniform(0.5, 2.0), origin = Vec2(0.2, 0.9))
            },
        )
        for ((name, transform) in transforms) {
            for (align in listOf(null, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM)) {
                val area = transform(movingArea.copy(text = movingArea.text!!.copy(verticalAlign = align), builds = emptyList()))
                val (store, controller) = builtController(area)
                assertTrue(controller.switchTextLayout(toBox = true))
                assertTextInPlace(area, store.document.slides.single().nodes.single(), "$name, align ${align ?: "top"}")
            }
        }
    }

    @Test
    fun `an area that turns on a later build keeps its text in place on each build`() {
        val turn = Build.Change(beat = 1, set = buildJsonObject { put("rotation", 90.0) })
        // Centred text stays in place without a move, because the area turns about its centre.
        val area = movingArea.copy(text = movingArea.text!!.copy(verticalAlign = null), builds = listOf(turn))
        for (allBuilds in listOf(true, false)) {
            val (store, controller) = builtController(area)
            controller.editAllBuilds = allBuilds
            assertTrue(controller.switchTextLayout(toBox = true))
            val node = store.document.slides.single().nodes.single()
            fun shown(spec: NodeSpec, beat: Int) = JsonMergePatch.resolveNodeAtBeat(spec, beat)
            assertTextInPlace(shown(area, 1), shown(node, 1), "build 1, all builds: $allBuilds")
            if (allBuilds) {
                assertTextInPlace(shown(area, 0), shown(node, 0), "build 0")
            } else {
                assertEquals(shown(area, 0).frame, shown(node, 0).frame, "build 0 is unchanged")
            }
        }
    }
}
