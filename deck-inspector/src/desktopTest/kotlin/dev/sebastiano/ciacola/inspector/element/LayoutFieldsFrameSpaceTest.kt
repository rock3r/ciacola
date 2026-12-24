package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The X, Y, W and H fields show and write a node's `frame`: a text box has no height of its own, and
 * what the stage measures in a scaled or turned container is taken back out of that container.
 */
@OptIn(ExperimentalTestApi::class)
class LayoutFieldsFrameSpaceTest {

    private fun controller(vararg nodes: NodeSpec, beats: Int = 1): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "layout-fields",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(beats) { BeatSpec() }, nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
    }

    /** Stands in for the stage: the bounds it measures for each node. */
    private fun DocumentElementInspectorController.measure(vararg bounds: Pair<String, Rect>) {
        val byId = bounds.toMap()
        stageBoundsProvider = { byId[it] }
    }

    private fun DocumentElementInspectorController.frame(id: String, beat: Int = 0): FrameSpec? {
        val node = assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id))
        return JsonMergePatch.resolveNodeAtBeat(node, beat).frame
    }

    private fun DocumentElementInspectorController.drawn(id: String): Rect = assertNotNull(DocumentElementArrangeOps.nodeDrawnStageBounds(this, id))

    private fun ComposeUiTest.mount(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.input(field: String) = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-$field", useUnmergedTree = true)

    private fun ComposeUiTest.shown(field: String): Double? =
        input(field).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text?.toDoubleOrNull()

    private fun ComposeUiTest.assertShown(x: Double, y: Double, w: Double, h: Double) =
        assertEquals(listOf<Double?>(x, y, w, h), listOf("x", "y", "w", "h").map { shown(it) }, "X, Y, W and H")

    private fun ComposeUiTest.press(field: String, key: Key) {
        input(field).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.stepUp(field: String) {
        input(field).performClick()
        waitForIdle()
        press(field, Key.DirectionUp)
    }

    private fun ComposeUiTest.type(field: String, text: String) {
        input(field).performClick()
        input(field).performTextReplacement(text)
        waitForIdle()
    }

    private fun ComposeUiTest.dragLabel(field: String) {
        onNodeWithTag("ciacola-scrub-label-ciacola-doc-frame-$field", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(6) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
    }

    private fun assertRect(expected: Rect, actual: Rect, what: String) {
        val off = maxOf(abs(expected.left - actual.left), abs(expected.top - actual.top), abs(expected.right - actual.right), abs(expected.bottom - actual.bottom))
        assertTrue(off <= 0.1f, "$what: expected $expected but was $actual")
    }

    // ── A text box is as high as its text ────────────────────────────────────────────────────────

    private fun text(frame: FrameSpec, layout: String = TextLayouts.BOX, builds: List<Build> = emptyList()) =
        NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("Hello"), layout = layout), builds = builds)

    private val textBox = text(FrameSpec(x = 100.0, y = 100.0, w = 480.0))
    private val textBounds = Rect(100f, 100f, 580f, 160f)
    private val shape = NodeSpec(
        id = "s",
        frame = FrameSpec(x = 1000.0, y = 700.0, w = 200.0, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    @Test
    fun `a height stored on a text box does not change its selection`() {
        val c = controller(textBox.copy(frame = textBox.frame?.copy(h = 300.0), rotation = 90.0))
        c.measure("t" to textBounds)
        assertEquals(textBounds, c.nodeStageBounds("t"))
        assertRect(Rect(310f, -110f, 370f, 370f), c.drawn("t"), "turned about the centre of the text")
    }

    @Test
    fun `a height stored on a text box in a scaled container does not change its selection`() {
        val frames = mapOf("own position" to FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 300.0), "aligned" to FrameSpec(w = 100.0, h = 300.0))
        for ((what, frame) in frames) {
            val c = controller(stack(text(frame)).copy(scale = ScaleValue.Uniform(2.0)))
            val measured = Rect(400f, 200f, 600f, 280f)
            c.measure("t" to measured)
            assertRect(measured, c.drawn("t"), what)
        }
    }

    @Test
    fun `the height of a text box shows and cannot be edited`() = runComposeUiTest {
        val c = controller(textBox.copy(frame = textBox.frame?.copy(h = 300.0)))
        val start = c.store.document
        c.measure("t" to textBounds)
        c.selectNode("t")
        mount(c)
        assertShown(100.0, 100.0, 480.0, 60.0)
        input("h").assertIsNotEnabled()
        input("w").assertIsEnabled()
        dragLabel("h")
        assertEquals(start, c.store.document)
    }

    private fun mixedSelection(): DocumentElementInspectorController {
        val c = controller(textBox, shape)
        c.measure("t" to textBounds)
        c.selectNodes(setOf("t", "s"), primaryId = "t")
        return c
    }

    @Test
    fun `a height typed for a mixed selection skips the text box`() = runComposeUiTest {
        val c = mixedSelection()
        mount(c)
        type("h", "250")
        press("h", Key.Enter)
        assertEquals(250.0, c.frame("s")?.h)
        assertEquals(textBox.frame, c.frame("t"))
    }

    @Test
    fun `a height step for a mixed selection skips the text box`() = runComposeUiTest {
        val c = mixedSelection()
        mount(c)
        stepUp("h")
        assertEquals(101.0, c.frame("s")?.h)
        assertEquals(textBox.frame, c.frame("t"))
    }

    @Test
    fun `a height drag for a mixed selection skips the text box`() = runComposeUiTest {
        val c = mixedSelection()
        val start = c.store.document
        mount(c)
        dragLabel("h")
        assertTrue(assertNotNull(c.frame("s")?.h) > 100.0)
        assertEquals(textBox.frame, c.frame("t"))
        runOnIdle { c.store.undo() }
        assertEquals(start, c.store.document, "one undo step")
    }

    /** A text box on the first build that is an area, 300 high, on the second, and a text box again on the third. */
    private fun switchingText(): DocumentElementInspectorController {
        fun layout(beat: Int, layout: String) = Build.Change(beat = beat, set = buildJsonObject { put("text", buildJsonObject { put("layout", layout) }) })
        val area = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put("text", buildJsonObject { put("layout", TextLayouts.AREA) })
                put("frame", buildJsonObject { put("h", 300.0) })
            },
        )
        val c = controller(textBox.copy(builds = listOf(area, layout(beat = 2, TextLayouts.BOX))), shape, beats = 3)
        c.measure("t" to textBounds)
        return c
    }

    @Test
    fun `a height for all builds goes only where the text is an area`() = runComposeUiTest {
        val c = switchingText()
        c.selectLocation("s1", 1)
        c.selectNode("t")
        c.editAllBuilds = true
        mount(c)
        assertEquals(300.0, shown("h"))
        type("h", "250")
        press("h", Key.Enter)
        assertEquals(250.0, c.frame("t", beat = 1)?.h)
        assertNull(c.frame("t", beat = 0)?.h, "a text box there")
    }

    @Test
    fun `a height goes to the layout the text has on the build it was typed on`() = runComposeUiTest {
        val c = switchingText()
        c.selectLocation("s1", 1)
        c.selectNode("t")
        c.editAllBuilds = false
        mount(c)
        type("h", "250")
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        assertEquals(250.0, c.frame("t", beat = 1)?.h, "an area on build 1")
        assertNull(c.frame("t", beat = 0)?.h, "a text box on build 0")
    }

    @Test
    fun `this build skips a text that is a text box there and an area elsewhere`() = runComposeUiTest {
        val c = switchingText()
        val before = assertNotNull(DocumentThemeResolver.findNode(c.store.document.slides.single().nodes, "t"))
        c.selectLocation("s1", 2)
        c.selectNodes(setOf("t", "s"), primaryId = "t")
        c.editAllBuilds = false
        mount(c)
        type("h", "250")
        press("h", Key.Enter)
        assertEquals(before, DocumentThemeResolver.findNode(c.store.document.slides.single().nodes, "t"))
        assertEquals(250.0, c.frame("s", beat = 2)?.h)
        assertEquals(100.0, c.frame("s", beat = 0)?.h)
    }

    // ── A child of a scaled or turned container ──────────────────────────────────────────────────

    private fun stack(child: NodeSpec) = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = listOf(child)),
    )

    private fun child(frame: FrameSpec) = NodeSpec(id = "child", frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** The container places it at (150, 80), so at (350, 180) before the container's own transform. */
    private val aligned = child(FrameSpec(w = 100.0, h = 40.0))

    /** Where the stage measures [aligned] in the container at scale 2. */
    private val alignedAtScaleTwo = Rect(500f, 260f, 700f, 340f)

    private fun alignedInScaleTwo(vararg others: NodeSpec): DocumentElementInspectorController {
        val c = controller(stack(aligned).copy(scale = ScaleValue.Uniform(2.0)), *others)
        c.measure("child" to alignedAtScaleTwo)
        c.selectNode("child")
        return c
    }

    @Test
    fun `an aligned child of a scaled container moves by the step`() = runComposeUiTest {
        val c = alignedInScaleTwo()
        mount(c)
        assertShown(350.0, 180.0, 100.0, 40.0)
        assertRect(alignedAtScaleTwo, c.drawn("child"), "before")
        stepUp("x")
        assertEquals(FrameSpec(x = 151.0, y = 80.0, w = 100.0, h = 40.0), c.frame("child"))
        assertRect(alignedAtScaleTwo.translate(2f, 0f), c.drawn("child"), "one unit of the container")
        assertShown(351.0, 180.0, 100.0, 40.0)
    }

    @Test
    fun `a label drag of an aligned child of a scaled container keeps the other axis`() = runComposeUiTest {
        val c = alignedInScaleTwo()
        mount(c)
        dragLabel("y")
        val frame = assertNotNull(c.frame("child"))
        assertEquals(150.0, frame.x)
        assertTrue(assertNotNull(frame.y) in 80.5..200.0, "it went on from 80: $frame")
    }

    @Test
    fun `an aligned child of a turned container goes where it is typed`() = runComposeUiTest {
        val c = controller(stack(aligned).copy(rotation = 90.0))
        c.measure("child" to Rect(80f, 250f, 120f, 350f))
        c.selectNode("child")
        mount(c)
        assertShown(350.0, 180.0, 100.0, 40.0)
        type("x", "360")
        press("x", Key.Enter)
        assertEquals(FrameSpec(x = 160.0, y = 80.0, w = 100.0, h = 40.0), c.frame("child"))
        assertRect(Rect(80f, 260f, 120f, 360f), c.drawn("child"), "10 units along the container's own x axis")
    }

    @Test
    fun `the fields follow a drag of an aligned child of a scaled container`() = runComposeUiTest {
        val c = alignedInScaleTwo()
        mount(c)
        runOnIdle {
            c.beginMultiDrag("child")
            c.updateMultiDrag(100.0, 40.0)
        }
        waitForIdle()
        assertShown(400.0, 200.0, 100.0, 40.0)
        runOnIdle { c.commitMultiDrag(100.0, 40.0) }
        waitForIdle()
        assertShown(400.0, 200.0, 100.0, 40.0)
    }

    @Test
    fun `a step moves a multi-selection by the same amount in each container`() = runComposeUiTest {
        val c = alignedInScaleTwo(shape)
        c.selectNodes(setOf("child", "s"), primaryId = "child")
        mount(c)
        stepUp("x")
        assertEquals(FrameSpec(x = 151.0, y = 80.0, w = 100.0, h = 40.0), c.frame("child"))
        assertEquals(1001.0, c.frame("s")?.x)
    }

    @Test
    fun `a position typed on this build uses the container of that build`() = runComposeUiTest {
        val zoom = Build.Change(beat = 1, set = buildJsonObject { put("scale", 2.0) })
        val c = controller(stack(aligned).copy(builds = listOf(zoom)), beats = 2)
        c.stageBoundsProvider = { id ->
            if (id != "child") null else if (c.activeBeat == 1) alignedAtScaleTwo else Rect(350f, 180f, 450f, 220f)
        }
        c.selectLocation("s1", 1)
        c.selectNode("child")
        c.editAllBuilds = false
        mount(c)
        assertShown(350.0, 180.0, 100.0, 40.0)
        type("x", "360")
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        assertEquals(FrameSpec(x = 160.0, y = 80.0, w = 100.0, h = 40.0), c.frame("child", beat = 1))
        assertEquals(aligned.frame, c.frame("child", beat = 0), "build 0 is unchanged")
    }

    @Test
    fun `a width the stage measures in a scaled container is in the space of the frame`() = runComposeUiTest {
        val c = controller(stack(child(FrameSpec(x = 100.0, y = 50.0, h = 40.0))).copy(scale = ScaleValue.Uniform(2.0)))
        c.measure("child" to Rect(400f, 200f, 800f, 280f))
        c.selectNode("child")
        mount(c)
        assertShown(300.0, 150.0, 200.0, 40.0)
        stepUp("w")
        assertEquals(FrameSpec(x = 100.0, y = 50.0, w = 201.0, h = 40.0), c.frame("child"))
    }

    @Test
    fun `a turned container does not swap the width and height of its child`() = runComposeUiTest {
        // 200 x 40 at (100, 50) in the container.
        val c = controller(stack(child(FrameSpec(x = 100.0, y = 50.0))).copy(rotation = 90.0))
        c.measure("child" to Rect(110f, 200f, 150f, 400f))
        c.selectNode("child")
        mount(c)
        assertShown(300.0, 150.0, 200.0, 40.0)
        stepUp("h")
        assertEquals(FrameSpec(x = 100.0, y = 50.0, h = 41.0), c.frame("child"))
    }

    @Test
    fun `an aligned child of a plain container still shows its stage position`() = runComposeUiTest {
        val c = controller(stack(aligned))
        c.measure("child" to Rect(350f, 180f, 450f, 220f))
        c.selectNode("child")
        mount(c)
        assertShown(350.0, 180.0, 100.0, 40.0)
        stepUp("x")
        assertEquals(FrameSpec(x = 151.0, y = 80.0, w = 100.0, h = 40.0), c.frame("child"))
    }
}
