package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A number typed in a Design section field and saved only after the selection or the build changes
 * goes where it was typed: to the nodes selected then, on the build shown then (#504 review). The
 * tests cover repeat, particles, loupe, specimen parameter and mark fields, and the grid fields of
 * the Layout and Shape sections.
 */
@OptIn(ExperimentalTestApi::class)
class NumberEditTargetTest {

    private val specimens = deckSpecimens {
        specimen("demo.shader", "Demo Shader") {
            uniformFloat(name = "intensity", default = 0.5f, range = 0f..1f, step = 0.05f, label = "Intensity")
            content {}
        }
    }

    private fun setup(vararg nodes: NodeSpec, beats: Int = 1): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", nodes = nodes.toList(), beats = List(beats) { BeatSpec() })
        val store = DeckDocumentStore(DeckDocument(id = "targets", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store, specimens = specimens)
        controller.selectLocation("s1", 0)
        controller.selectNode("a")
        return store to controller
    }

    private fun node(id: String, block: NodeSpec.() -> NodeSpec) =
        NodeSpec(id = id, frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0)).block()

    /** A shape, so a node that only adds `repeat` still has the one payload a node needs. */
    private val rect = ShapePayload(geometry = ShapeGeometry.Rect)

    /** A lens over its own text child, as a loupe must be. */
    private fun lens(id: String) = LoupePayload(
        target = "$id-target",
        zoom = 2.0,
        children = listOf(NodeSpec(id = "$id-target", text = TextPayload(value = RichTextValue.Plain("zoom me")))),
    )

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    /** Types [text] into the field [tag], runs [change] without saving, then presses [leaveWith] in the field. */
    private fun ComposeUiTest.typeThen(
        controller: DocumentElementInspectorController,
        tag: String,
        text: String,
        leaveWith: Key = Key.Escape,
        change: () -> Unit,
    ) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
        runOnIdle { change() }
        waitForIdle()
        // Whatever the field holds now belongs to the new selection or build; leaving it must not write the edit again.
        onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true).performKeyInput { pressKey(leaveWith) }
        waitForIdle()
    }

    /** Types [text] into the field [tag] of node `a`, then selects `b` without saving. */
    private fun ComposeUiTest.typeThenSelectOther(controller: DocumentElementInspectorController, tag: String, text: String) =
        typeThen(controller, tag, text) { controller.selectNode("b") }

    /** Starts on build 1 with `This build`, types [text] into [tag], then moves to build 0 without saving. */
    private fun ComposeUiTest.typeOnBuildOneThenLeave(
        controller: DocumentElementInspectorController,
        tag: String,
        text: String,
        leaveWith: Key = Key.Escape,
    ) {
        runOnIdle {
            controller.selectLocation("s1", 1)
            controller.editAllBuilds = false
        }
        typeThen(controller, tag, text, leaveWith) { controller.selectLocation("s1", 0) }
    }

    /** A highlight over the text node `t`. */
    private val highlight = MarkPayload(anchor = "t")

    /** A text node `t` and the marks [ids] over it. */
    private fun marks(vararg ids: String): Array<NodeSpec> =
        arrayOf(node("t") { copy(text = TextPayload(value = RichTextValue.Plain("mark me"))) }) +
            ids.map { node(it) { copy(mark = highlight) } }

    @Test
    fun `a repeat edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(shape = rect, repeat = RepeatSpec(opacity = RepeatRamp(to = 1.0))) },
            node("b") { copy(shape = rect, repeat = RepeatSpec(opacity = RepeatRamp(to = 1.0))) },
        )
        typeThenSelectOther(c, "ciacola-repeat-opacity", "40")
        assertEquals(0.4, store.node("a").repeat?.opacity?.to)
        assertEquals(1.0, store.node("b").repeat?.opacity?.to, "The newly selected node is unchanged")
    }

    @Test
    fun `a particles edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(particles = ParticlesPayload(drag = 0.0)) },
            node("b") { copy(particles = ParticlesPayload(drag = 0.0)) },
        )
        typeThenSelectOther(c, "ciacola-particles-drag", "1.5")
        assertEquals(1.5, store.node("a").particles?.drag)
        assertEquals(0.0, store.node("b").particles?.drag, "The newly selected node is unchanged")
    }

    @Test
    fun `a particles pre-warm edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(particles = ParticlesPayload(preRollMs = 0)) },
            node("b") { copy(particles = ParticlesPayload(preRollMs = 0)) },
        )
        typeThenSelectOther(c, "ciacola-particles-preRollMs", "500")
        assertEquals(500, store.node("a").particles?.preRollMs)
        assertEquals(0, store.node("b").particles?.preRollMs, "The newly selected node is unchanged")
    }

    @Test
    fun `a loupe edit goes to the node it was typed for`() = runComposeUiTest {
        val (store, c) = setup(
            node("a") { copy(loupe = lens("a")) },
            node("b") { copy(loupe = lens("b")) },
        )
        typeThenSelectOther(c, "ciacola-loupe-zoom", "3")
        assertEquals(3.0, store.node("a").loupe?.zoom)
        assertEquals(2.0, store.node("b").loupe?.zoom, "The newly selected node is unchanged")
    }

    @Test
    fun `a specimen parameter edit goes to the node it was typed for`() = runComposeUiTest {
        val params = mapOf("intensity" to JsonPrimitive(0.5))
        val (store, c) = setup(
            node("a") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
            node("b") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
        )
        typeThenSelectOther(c, "specimen-param-intensity", "0.8")
        fun intensity(id: String) = store.node(id).specimen?.params?.get("intensity")?.jsonPrimitive?.content?.toDouble() ?: Double.NaN
        assertEquals(0.8, intensity("a"), 1e-6)
        assertEquals(0.5, intensity("b"), 1e-6, "The newly selected node is unchanged")
    }

    @Test
    fun `a loupe edit goes to every selected loupe`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(loupe = lens("a")) }, node("b") { copy(loupe = lens("b")) }, node("c") { copy(loupe = lens("c")) })
        runOnIdle { c.selectNodes(setOf("a", "b", "c"), primaryId = "a") }
        typeThen(c, "ciacola-loupe-zoom", "3", leaveWith = Key.Enter) {}
        listOf("a", "b", "c").forEach { assertEquals(3.0, store.node(it).loupe?.zoom, "Loupe $it changes") }
    }

    @Test
    fun `a loupe edit goes to the loupes selected when it was typed`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(loupe = lens("a")) }, node("b") { copy(loupe = lens("b")) }, node("c") { copy(loupe = lens("c")) })
        runOnIdle { c.selectNodes(setOf("a", "b"), primaryId = "a") }
        typeThen(c, "ciacola-loupe-zoom", "3") { c.selectNode("c") }
        assertEquals(3.0, store.node("a").loupe?.zoom)
        assertEquals(3.0, store.node("b").loupe?.zoom)
        assertEquals(2.0, store.node("c").loupe?.zoom, "The newly selected loupe is unchanged")
    }

    @Test
    fun `a loupe edit goes to the build it was typed on`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(loupe = lens("a")) }, node("b") { copy(loupe = lens("b")) }, beats = 2)
        typeOnBuildOneThenLeave(c, "ciacola-loupe-zoom", "3")
        assertEquals(2.0, store.node("a").loupe?.zoom, "Build 0 is unchanged")
        assertEquals(3.0, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).loupe?.zoom, "Build 1 has the edit")
    }

    @Test
    fun `a specimen parameter edit goes to the build it was typed on`() = runComposeUiTest {
        val params = mapOf("intensity" to JsonPrimitive(0.5))
        val (store, c) = setup(
            node("a") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
            node("b") { copy(specimen = SpecimenPayload(ref = "demo.shader", params = params)) },
            beats = 2,
        )
        typeOnBuildOneThenLeave(c, "specimen-param-intensity", "0.8")
        fun intensity(node: NodeSpec) = node.specimen?.params?.get("intensity")?.jsonPrimitive?.content?.toDouble() ?: Double.NaN
        assertEquals(0.5, intensity(store.node("a")), 1e-6, "Build 0 is unchanged")
        assertEquals(0.8, intensity(JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1)), 1e-6, "Build 1 has the edit")
    }

    @Test
    fun `a mark edit goes to the mark it was typed for`() = runComposeUiTest {
        val (store, c) = setup(*marks("a", "b"))
        val text = store.node("t")
        // Enter saves what the field holds, so an edit sent to the new selection would show here.
        typeThen(c, "ciacola-mark-opacity", "60", leaveWith = Key.Enter) { c.selectNode("b") }
        assertEquals(0.6, store.node("a").mark?.opacity)
        assertEquals(highlight, store.node("b").mark, "The newly selected mark is unchanged")
        assertEquals(text, store.node("t"), "The marked text is unchanged")
    }

    @Test
    fun `a mark edit goes to the marks selected when it was typed`() = runComposeUiTest {
        val (store, c) = setup(*marks("a", "b", "c"))
        runOnIdle { c.selectNodes(setOf("a", "b"), primaryId = "a") }
        typeThen(c, "ciacola-mark-extent", "0.5", leaveWith = Key.Enter) { c.selectNode("c") }
        assertEquals(0.5, store.node("a").mark?.extent)
        assertEquals(0.5, store.node("b").mark?.extent)
        assertEquals(highlight, store.node("c").mark, "The newly selected mark is unchanged")
    }

    @Test
    fun `a layout edit goes to the build it was typed on`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(shape = rect) }, node("b") { copy(shape = rect) }, beats = 2)
        val other = store.node("b")
        typeOnBuildOneThenLeave(c, "ciacola-doc-frame-w", "300", leaveWith = Key.Enter)
        assertEquals(200.0, store.node("a").frame?.w, "Build 0 is unchanged")
        assertEquals(300.0, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).frame?.w, "Build 1 has the edit")
        assertEquals(other, store.node("b"), "The other node is unchanged")
    }

    @Test
    fun `a shape stroke width edit goes to the build it was typed on`() = runComposeUiTest {
        val stroke = StrokeSpec(color = "accent", width = 2.0)
        val (store, c) = setup(node("a") { copy(shape = rect.copy(stroke = stroke)) }, node("b") { copy(shape = rect) }, beats = 2)
        typeOnBuildOneThenLeave(c, "ciacola-doc-shape-stroke-width", "6", leaveWith = Key.Enter)
        assertEquals(stroke, store.node("a").shape?.stroke, "Build 0 is unchanged")
        assertEquals(6.0, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).shape?.stroke?.width, "Build 1 has the edit")
    }

    /**
     * A container `p` at stage X 100 on build 0 and X 200 on build 1, holding the shape `a` at local
     * X 20, so `a` is at stage X 120 on build 0 and 220 on build 1.
     */
    private fun movingParent(): NodeSpec {
        val parent = NodeSpec(
            id = "p",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 400.0),
            stack = ContainerPayload(children = listOf(NodeSpec(id = "a", frame = FrameSpec(x = 20.0, y = 20.0, w = 100.0, h = 50.0), shape = rect))),
        )
        return JsonMergePatch.applyEditAtBeat(parent, 1, buildJsonObject { put("frame", buildJsonObject { put("x", 200.0) }) }, emptySet())
    }

    /** The local X of `a` inside `p` on [beat] of [slide]. */
    private fun DeckDocumentStore.childX(beat: Int, slide: Int = 0): Double? {
        val child = DocumentThemeResolver.findNode(document.slides[slide].nodes, "a") ?: return null
        return JsonMergePatch.resolveNodeAtBeat(child, beat).frame?.x
    }

    @Test
    fun `a stage X edit is placed against the parent on the build it was typed on`() = runComposeUiTest {
        val (store, c) = setup(movingParent(), beats = 2)
        typeOnBuildOneThenLeave(c, "ciacola-doc-frame-x", "250", leaveWith = Key.Enter)
        // The parent is at 200 on build 1, so stage X 250 is local X 50 there.
        assertEquals(50.0, store.childX(beat = 1), "Build 1 puts the child at stage X 250")
        assertEquals(20.0, store.childX(beat = 0), "Build 0 is unchanged")
    }

    @Test
    fun `a stage X edit is placed against the parent on the slide it was typed on`() = runComposeUiTest {
        val parent = movingParent()
        val first = SlideSpec(id = "s1", nodes = listOf(parent), beats = List(2) { BeatSpec() })
        val second = SlideSpec(id = "s2", nodes = listOf(node("b") { copy(shape = rect) }), beats = List(2) { BeatSpec() })
        val store = DeckDocumentStore(DeckDocument(id = "targets", slides = listOf(first, second)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store, specimens = specimens)
        c.selectLocation("s1", 1)
        c.selectNode("a")
        c.editAllBuilds = false
        typeThen(c, "ciacola-doc-frame-x", "250", leaveWith = Key.Enter) {
            c.selectLocation("s2", 0)
            c.selectNode("b")
        }
        assertEquals(50.0, store.childX(beat = 1), "The child is at stage X 250 on the slide and build it was typed on")
        assertEquals(20.0, store.childX(beat = 0), "Build 0 is unchanged")
        assertEquals(second, store.document.slides[1], "The other slide is unchanged")
    }

    /**
     * Stands in for the stage: [byBeat] gives each node's measured stage bounds on each build, as
     * the stage reports them for the build it shows.
     */
    private fun DocumentElementInspectorController.measureOnStage(byBeat: Map<Int, Map<String, Rect>>) {
        stageBoundsProvider = { id -> byBeat[activeBeat]?.get(id) }
    }

    @Test
    fun `a stage X edit keeps the measured Y of a node with no position on the build it was typed on`() = runComposeUiTest {
        // `a` has no x or y: the stage places it, at (300, 150) on build 1 and (10, 10) on build 0.
        val (store, c) = setup(NodeSpec(id = "a", frame = FrameSpec(w = 100.0, h = 50.0), shape = rect), beats = 2)
        c.measureOnStage(
            mapOf(
                0 to mapOf("a" to Rect(10f, 10f, 110f, 60f)),
                1 to mapOf("a" to Rect(300f, 150f, 400f, 200f)),
            ),
        )
        typeOnBuildOneThenLeave(c, "ciacola-doc-frame-x", "250", leaveWith = Key.Enter)
        val onBuildOne = JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).frame
        assertEquals(250.0, onBuildOne?.x)
        assertEquals(150.0, onBuildOne?.y, "Y stays where the stage showed it on build 1")
        assertEquals(FrameSpec(w = 100.0, h = 50.0), store.node("a").frame, "Build 0 is unchanged")
    }

    @Test
    fun `a stage X edit is placed against a parent with no position on the build it was typed on`() = runComposeUiTest {
        // `p` has no x or y: the stage places it at X 200 on build 1 and X 0 on build 0.
        val parent = NodeSpec(
            id = "p",
            frame = FrameSpec(w = 600.0, h = 400.0),
            stack = ContainerPayload(children = listOf(NodeSpec(id = "a", frame = FrameSpec(x = 20.0, y = 20.0, w = 100.0, h = 50.0), shape = rect))),
        )
        val (store, c) = setup(parent, beats = 2)
        c.measureOnStage(
            mapOf(
                0 to mapOf("p" to Rect(0f, 100f, 600f, 500f), "a" to Rect(20f, 120f, 120f, 170f)),
                1 to mapOf("p" to Rect(200f, 100f, 800f, 500f), "a" to Rect(220f, 120f, 320f, 170f)),
            ),
        )
        typeOnBuildOneThenLeave(c, "ciacola-doc-frame-x", "250", leaveWith = Key.Enter)
        // The parent is at 200 on build 1, so stage X 250 is local X 50 there.
        assertEquals(50.0, store.childX(beat = 1), "Build 1 puts the child at stage X 250")
        assertEquals(20.0, store.childX(beat = 0), "Build 0 is unchanged")
    }

    private val table = TablePayload(rows = listOf(listOf("Tool", "Cold"), listOf("Gradle", "41 s"), listOf("Maven", "63 s")))

    @Test
    fun `a table header count goes to the table it was typed for`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(table = this@NumberEditTargetTest.table) }, node("b") { copy(table = this@NumberEditTargetTest.table) })
        typeThenSelectOther(c, "ciacola-table-headerRows", "2")
        assertEquals(2, store.node("a").table?.headerRows)
        assertEquals(1, store.node("b").table?.headerRows, "The newly selected table is unchanged")
    }

    @Test
    fun `a table header count goes to the build it was typed on`() = runComposeUiTest {
        val (store, c) = setup(node("a") { copy(table = this@NumberEditTargetTest.table) }, beats = 2)
        typeOnBuildOneThenLeave(c, "ciacola-table-headerRows", "2")
        assertEquals(2, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).table?.headerRows)
        assertEquals(1, store.node("a").table?.headerRows, "Build 0 is unchanged")
    }
}
