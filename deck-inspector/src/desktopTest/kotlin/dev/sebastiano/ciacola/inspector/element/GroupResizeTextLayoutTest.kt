package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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

    /** The text is 300 units long, and each line is 40 units tall. */
    private fun textHeight(width: Double): Double = ceil(300.0 / width) * 40.0

    private var measurements = 0

    private fun label(rotation: Double = 0.0, scale: Double = 1.0, builds: List<Build> = emptyList(), x: Double = 300.0, y: Double = 300.0) = NodeSpec(
        id = "label",
        frame = FrameSpec(x = x, y = y, w = 320.0),
        rotation = rotation,
        scale = ScaleValue.Uniform(scale),
        text = TextPayload(RichTextValue.Plain("Some words"), layout = TextLayouts.BOX),
        builds = builds,
    )

    private val shape = NodeSpec(
        id = "shape",
        frame = FrameSpec(x = 800.0, y = 200.0, w = 200.0, h = 300.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0, containerScale: Double = 1.0, measures: Boolean = true): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "group-text",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            if (measures) textHeightMeasurer = DocumentTextHeightMeasurer { _, width -> textHeight(width).also { measurements++ } }
            selectLocation("s1", beat)
            // The stage draws the text box as tall as its text, at the scale of its container.
            stageBoundsProvider = { id ->
                shown(id).takeIf { it.text != null }?.frame?.let { frame ->
                    val w = checkNotNull(frame.w)
                    Rect(
                        Offset(checkNotNull(frame.x).toFloat(), checkNotNull(frame.y).toFloat()),
                        Size((w * containerScale).toFloat(), (textHeight(w) * containerScale).toFloat()),
                    )
                }
            }
        }
    }

    private fun DocumentElementInspectorController.shown(id: String, beat: Int = activeBeat): NodeSpec =
        JsonMergePatch.resolveNodeAtBeat(checkNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id)), beat)

    private fun DocumentElementInspectorController.drawn(id: String): Rect = checkNotNull(DocumentElementArrangeOps.nodeDrawnStageBounds(this, id))

    /**
     * Resizes [ids] together to [sx] by [sy] times their common frame. After each move, the point of the
     * label that [anchor] gives must be at its place in that frame.
     */
    private fun DocumentElementInspectorController.assertLabelKeepsItsPlace(
        what: String,
        sx: Float,
        sy: Float,
        ids: Set<String> = setOf("label", "shape"),
        anchor: (Rect) -> Offset = { it.center },
    ) {
        selectNodes(ids, primaryId = ids.first())
        val before = store.document
        val start = anchor(drawn("label"))
        val layouts = ids.associateWith { checkNotNull(DocumentElementArrangeOps.nodeChromeLayoutBounds(this, it)) }
        val union = checkNotNull(StageArrangeMath.unionBounds(ids.map { drawn(it) }))
        assertTrue(beginGroupResizeGesture(ids.size), what)
        for (step in 1..4) {
            val kx = 1f + (sx - 1f) * step / 4
            val ky = 1f + (sy - 1f) * step / 4
            val next = Rect(union.topLeft, Size(union.width * kx, union.height * ky))
            assertTrue(updateGroupResizeGesture(union, next, layouts), what)
            val expected = Offset(union.left + (start.x - union.left) * kx, union.top + (start.y - union.top) * ky)
            val actual = anchor(drawn("label"))
            // The frame is written in half units.
            assertTrue((expected - actual).getDistance() <= 1f, "$what, move $step: expected $expected but was $actual")
        }
        endGroupResizeGesture(commit = true)
        assertNull(shown("label").frame?.h, "$what: a text box stores no height")
        store.undo()
        assertEquals(before, store.document, "$what: one undo step")
    }

    @Test
    fun `a turned text box keeps its place in a group resize`() {
        controller(label(rotation = 90.0), shape).assertLabelKeepsItsPlace("a quarter turn, wider", 2f, 1f)
        controller(label(rotation = 90.0), shape).assertLabelKeepsItsPlace("a quarter turn, flatter", 1f, 0.5f)
        controller(label(rotation = 30.0), shape).assertLabelKeepsItsPlace("30 degrees, larger", 1.5f, 1.5f)
        controller(label(rotation = 30.0), shape).assertLabelKeepsItsPlace("30 degrees, narrower", 0.5f, 1f)
    }

    @Test
    fun `a level text box keeps its top left corner in a group resize`() {
        for (scale in listOf(1.0, 2.0)) {
            controller(label(scale = scale), shape).assertLabelKeepsItsPlace("scale $scale, taller", 1f, 2f) { it.topLeft }
            controller(label(scale = scale), shape).assertLabelKeepsItsPlace("scale $scale, narrower", 0.5f, 1f) { it.topLeft }
        }
    }

    @Test
    fun `a turned text box keeps its place when its scaled container is resized with it`() {
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 300.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(label(rotation = 90.0, x = 40.0, y = 130.0))),
        )
        controller(box, containerScale = 2.0).assertLabelKeepsItsPlace("in a container", 1.5f, 1f, ids = setOf("box", "label"))
    }

    @Test
    fun `a turned text box keeps its place when a group resize goes to all builds`() {
        val moves = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 400.0) }) })
        val c = controller(label(rotation = 90.0, builds = listOf(moves)), shape, beat = 1)
        c.editAllBuilds = true
        c.assertLabelKeepsItsPlace("all builds", 2f, 1f)
    }

    @Test
    fun `a turned text box keeps its place without a measurer when its width stays`() {
        controller(label(rotation = 90.0), shape, measures = false).assertLabelKeepsItsPlace("no measurer", 2f, 1f)
    }

    @Test
    fun `a group resize measures a text box at most once for each move`() {
        controller(label(rotation = 90.0), shape).assertLabelKeepsItsPlace("flatter", 1f, 0.5f)
        assertTrue(measurements in 1..4, "4 moves, $measurements measurements")
    }
}
