package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The weight of a child sets its width in a row and its height in a column, and no edit gives it that size by accident. */
@OptIn(ExperimentalTestApi::class)
class WeightedChildSizeTest {

    private fun shape(id: String, frame: FrameSpec?, weight: Double? = null, vararg builds: Build) =
        NodeSpec(id = id, frame = frame, weight = weight, shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds.toList())

    private fun change(vararg fields: Pair<String, Double>, weight: Double? = null): Build {
        val frame = fields.toMap().mapValues { JsonPrimitive(it.value) }
        val set = buildMap {
            if (frame.isNotEmpty()) put("frame", JsonObject(frame))
            if (weight != null) put("weight", JsonPrimitive(weight))
        }
        return Build.Change(beat = 1, set = JsonObject(set))
    }

    private val containerFrame = FrameSpec(x = 200.0, y = 100.0, w = 1000.0, h = 400.0)

    private fun row(vararg children: NodeSpec) = NodeSpec(id = "row", frame = containerFrame, row = ContainerPayload(children = children.toList()))
    private fun column(vararg children: NodeSpec) =
        NodeSpec(id = "column", frame = containerFrame, column = ContainerPayload(children = children.toList()))

    /** A text box without a size of its own. */
    private fun textBox(weight: Double?) =
        NodeSpec(id = "a", weight = weight, text = TextPayload(value = RichTextValue.Plain("Hello"), layout = TextLayouts.BOX))

    private fun controller(
        vararg nodes: NodeSpec,
        beat: Int = 0,
        allBuilds: Boolean = false,
        select: Set<String> = setOf("a"),
    ): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "weights", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNodes(select, primaryId = select.first())
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.frame(id: String = "a", beat: Int = 0): FrameSpec? =
        JsonMergePatch.resolveNodeAtBeat(assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id)), beat).frame

    private fun DocumentElementInspectorController.assertOneUndoStepBackTo(before: DeckDocument) {
        store.undo()
        assertEquals(before, store.document)
        assertFalse(store.canUndo, "one undo step")
    }

    /** Mounts the stage at half a dp per stage unit. [measured] is where the renderer says each node is. */
    private fun ComposeUiTest.mountStage(c: DocumentElementInspectorController, vararg measured: Pair<String, Rect>) {
        val registry = StageInspectionRegistry()
        for ((id, bounds) in measured) {
            registry.record(StageNodeSnapshot(elementId = id, kind = "Shape", label = id, sceneIndex = 0, beatIndex = 0, stageBounds = bounds))
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
                }
            }
        }
        waitForIdle()
    }

    private fun handleTag(id: String, handle: String) = "ciacola-stage-resize-handle-$id-$handle"

    private fun ComposeUiTest.handles(id: String = "a"): Set<String> = StageResizeHandle.entries.map { it.name }
        .filterTo(HashSet()) { onAllNodesWithTag(handleTag(id, it), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    /** Drags [handle] by ([dx], [dy]) stage units and lets go. */
    private fun ComposeUiTest.drag(handle: String, dx: Float, dy: Float) {
        val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
        onNodeWithTag(handleTag("a", handle), useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    private fun ComposeUiTest.showInspector(c: DocumentElementInspectorController, bounds: Rect) {
        c.stageBoundsProvider = { id -> bounds.takeIf { id == "a" } }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.input(tag: String) = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)

    private fun ComposeUiTest.type(tag: String, value: String) {
        input(tag).performScrollTo().performClick()
        input(tag).performTextReplacement(value)
        input(tag).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.resetField(tag: String) {
        onNodeWithTag("ciacola-scrub-box-$tag", useUnmergedTree = true).performScrollTo().performMouseInput { rightClick() }
        waitForIdle()
    }

    private val inRow = Rect(200f, 100f, 700f, 200f)
    private val inColumn = Rect(200f, 100f, 400f, 300f)

    // ── On the stage ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a child with a weight in a row resizes its height only`() = runComposeUiTest {
        val c = controller(row(shape("a", FrameSpec(h = 100.0), 1.0), shape("b", FrameSpec(h = 100.0), 1.0)))
        val before = c.store.document
        mountStage(c, "a" to inRow)
        assertEquals(setOf("S"), handles())
        drag("S", 30f, 50f)
        assertEquals(FrameSpec(h = 150.0), c.frame())
        runOnIdle { c.assertOneUndoStepBackTo(before) }
    }

    @Test
    fun `a child with a weight in a column resizes its width only`() = runComposeUiTest {
        val c = controller(column(shape("a", FrameSpec(w = 200.0), 1.0), shape("b", FrameSpec(w = 200.0), 1.0)))
        mountStage(c, "a" to inColumn)
        assertEquals(setOf("E"), handles())
        drag("E", 50f, 30f)
        assertEquals(FrameSpec(w = 250.0), c.frame())
    }

    @Test
    fun `a resize on a later build leaves the width to the weight`() {
        for (allBuilds in listOf(false, true)) runComposeUiTest {
            val c = controller(row(shape("a", FrameSpec(h = 100.0), 1.0, change("h" to 200.0))), beat = 1, allBuilds = allBuilds)
            mountStage(c, "a" to Rect(200f, 100f, 1200f, 300f))
            drag("S", 0f, 50f)
            assertEquals(FrameSpec(h = 250.0), c.frame(beat = 1), "all builds: $allBuilds")
            assertNull(c.frame()?.w, "all builds: $allBuilds")
        }
    }

    @Test
    fun `the weight counts on the build that sets it`() = runComposeUiTest {
        val c = controller(row(shape("a", FrameSpec(w = 500.0, h = 100.0), null, change(weight = 1.0))))
        mountStage(c, "a" to inRow)
        assertTrue("SE" in handles(), "no weight on the first build")
        runOnIdle { c.selectLocation("s1", 1) }
        waitForIdle()
        assertEquals(setOf("S"), handles())
    }

    @Test
    fun `a child without a weight still resizes on both axes`() {
        for (weight in listOf(null, 0.0)) runComposeUiTest {
            val c = controller(row(shape("a", FrameSpec(w = 500.0, h = 100.0), weight)))
            mountStage(c, "a" to inRow)
            drag("SE", 100f, 50f)
            assertEquals(FrameSpec(w = 600.0, h = 150.0), c.frame(), "weight $weight")
        }
    }

    @Test
    fun `a weight outside a row or a column changes nothing`() = runComposeUiTest {
        val c = controller(shape("a", FrameSpec(x = 200.0, y = 100.0, w = 500.0, h = 100.0), 1.0))
        mountStage(c)
        assertEquals(StageResizeHandle.entries.map { it.name }.toSet(), handles())
        drag("SE", 100f, 50f)
        assertEquals(FrameSpec(x = 200.0, y = 100.0, w = 600.0, h = 150.0), c.frame())
    }

    @Test
    fun `a text box with a weight resizes its width in a column and nothing in a row`() {
        runComposeUiTest {
            mountStage(controller(column(textBox(1.0))), "a" to inColumn)
            assertEquals(setOf("E"), handles())
        }
        runComposeUiTest {
            mountStage(controller(row(textBox(1.0))), "a" to inRow)
            assertEquals(emptySet(), handles())
        }
    }

    @Test
    fun `a resize of several elements leaves out the size from the weight`() {
        val plain = shape("b", FrameSpec(w = 100.0, h = 100.0))
        for ((beat, allBuilds) in listOf(0 to false, 1 to false, 1 to true)) {
            val c = controller(row(shape("a", FrameSpec(h = 100.0), 1.0), plain), beat = beat, allBuilds = allBuilds, select = setOf("a", "b"))
            val before = c.store.document
            val layouts = mapOf("a" to Rect(200f, 100f, 1100f, 200f), "b" to Rect(1100f, 100f, 1200f, 200f))
            assertTrue(c.beginGroupResizeGesture(2))
            assertTrue(c.updateGroupResizeGesture(Rect(200f, 100f, 1200f, 200f), Rect(200f, 100f, 1700f, 300f), layouts))
            c.endGroupResizeGesture(commit = true)
            val what = "build $beat, all builds: $allBuilds"
            assertEquals(FrameSpec(h = 200.0), c.frame("a", beat), what)
            assertEquals(FrameSpec(w = 150.0, h = 200.0), c.frame("b", beat), what)
            c.assertOneUndoStepBackTo(before)
        }
    }

    @Test
    fun `several children sized by the weight get no side handles together`() = runComposeUiTest {
        val c = controller(row(shape("a", FrameSpec(h = 100.0), 1.0), shape("b", FrameSpec(h = 100.0), 1.0)), select = setOf("a", "b"))
        mountStage(c, "a" to inRow, "b" to inRow.translate(500f, 0f))
        assertEquals(setOf("N", "S"), handles(MULTI_SELECTION_HANDLE_KEY))
    }

    @Test
    fun `several children sized by the weight keep the handles that resize them in a turned row`() {
        for ((rotation, expected) in listOf(90.0 to setOf("E", "W"), 180.0 to setOf("N", "S"), 45.0 to StageResizeHandle.entries.map { it.name }.toSet())) {
            runComposeUiTest {
                val turned = row(shape("a", FrameSpec(h = 100.0), 1.0), shape("b", FrameSpec(h = 100.0), 1.0)).copy(rotation = rotation)
                val c = controller(turned, select = setOf("a", "b"))
                // The row has its centre at 700, 300: a quarter turn puts its children one above the other.
                mountStage(c, "a" to Rect(600f, 100f, 800f, 300f), "b" to Rect(600f, 300f, 800f, 500f))
                assertEquals(expected, handles(MULTI_SELECTION_HANDLE_KEY), "$rotation degrees")
            }
        }
    }

    // ── In Layout ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the field of the size from the weight is disabled`() {
        runComposeUiTest {
            showInspector(controller(row(shape("a", FrameSpec(h = 100.0), 1.0))), inRow)
            input(W).assertIsNotEnabled()
            input(H).assertIsEnabled()
        }
        runComposeUiTest {
            showInspector(controller(column(shape("a", FrameSpec(w = 200.0), 1.0))), inColumn)
            input(W).assertIsEnabled()
            input(H).assertIsNotEnabled()
        }
    }

    /** The stage has no handle on the left and the top here, but the fields still set both sizes. */
    @Test
    fun `a child without a weight has both fields and keeps its size on Reset`() = runComposeUiTest {
        val c = controller(row(shape("a", FrameSpec(w = 500.0, h = 100.0))))
        showInspector(c, inRow)
        type(W, "300")
        type(H, "80")
        assertEquals(FrameSpec(w = 300.0, h = 80.0), c.frame())
        resetField(W)
        assertEquals(FrameSpec(w = 300.0, h = 80.0), c.frame())
    }

    @Test
    fun `a size stored next to the weight can be changed and cleared`() = runComposeUiTest {
        val c = controller(row(shape("a", FrameSpec(w = 600.0, h = 100.0), 1.0)))
        showInspector(c, inRow)
        type(W, "300")
        assertEquals(FrameSpec(w = 300.0, h = 100.0), c.frame())
        val before = c.store.document
        resetField(W)
        assertEquals(FrameSpec(h = 100.0), c.frame(), "the weight sets the width again")
        input(W).assertIsNotEnabled()
        runOnIdle { c.store.undo() }
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `a height stored next to the weight in a column can be cleared`() = runComposeUiTest {
        val c = controller(column(shape("a", FrameSpec(w = 200.0, h = 300.0), 1.0)))
        showInspector(c, inColumn)
        resetField(H)
        assertEquals(FrameSpec(w = 200.0), c.frame())
        input(H).assertIsNotEnabled()
    }

    @Test
    fun `clearing a stored size reaches this build or all builds`() {
        for (allBuilds in listOf(false, true)) runComposeUiTest {
            val c = controller(row(shape("a", FrameSpec(w = 600.0, h = 100.0), 1.0, change("w" to 700.0))), beat = 1, allBuilds = allBuilds)
            showInspector(c, inRow)
            resetField(W)
            assertNull(c.frame(beat = 1)?.w, "all builds: $allBuilds")
            assertEquals(if (allBuilds) null else 600.0, c.frame()?.w, "all builds: $allBuilds")
        }
    }

    @Test
    fun `a width typed for several elements skips the one that the weight sizes`() = runComposeUiTest {
        val free = shape("free", FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 50.0))
        val c = controller(row(shape("a", FrameSpec(h = 100.0), 1.0)), free, select = setOf("a", "free"))
        showInspector(c, inRow)
        type(W, "300")
        type(H, "80")
        assertEquals(FrameSpec(h = 80.0), c.frame("a"))
        assertEquals(FrameSpec(x = 0.0, y = 0.0, w = 300.0, h = 80.0), c.frame("free"))
    }

    @Test
    fun `a text box that becomes a text area in a row keeps the width from the weight`() {
        for ((weight, width) in listOf(1.0 to null, null to 500.0)) {
            val c = controller(row(textBox(weight)))
            c.textHeightMeasurer = DocumentTextHeightMeasurer { _, _ -> 64.0 }
            c.stageBoundsProvider = { id -> inRow.takeIf { id == "a" } }
            assertTrue(c.switchTextLayout(toBox = false))
            assertEquals(width, c.frame()?.w, "weight $weight")
            assertEquals(64.0, c.frame()?.h, "weight $weight")
        }
    }

    private companion object {
        const val W = "ciacola-doc-frame-w"
        const val H = "ciacola-doc-frame-h"
    }
}
