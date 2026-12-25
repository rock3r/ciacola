package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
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
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The Padding and W fields grow the frame of a text area whose text gets taller, as the Size field does. */
@OptIn(ExperimentalTestApi::class)
class TextFramePaddingWidthTest {

    /** The text is 300 units long, wraps inside the padding, and each line is 40 units tall. */
    private val measurer = DocumentTextHeightMeasurer { payload, width ->
        val padding = payload.surface?.padding ?: PaddingSpec(0.0)
        val inner = (width - padding.left - padding.right).coerceAtLeast(1.0)
        ceil(300.0 / inner) * 40.0 + padding.top + padding.bottom
    }

    /** One line that just fits its frame. */
    private val home = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 40.0)

    private fun text(id: String = "t", frame: FrameSpec = home, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = frame, text = TextPayload(value = RichTextValue.Plain("Some words")), builds = builds)

    private fun frameChange(beat: Int, vararg fields: Pair<String, Double>) = Build.Change(
        beat = beat,
        set = buildJsonObject { put("frame", buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }) },
    )

    private fun controller(
        vararg nodes: NodeSpec,
        selected: Set<String> = nodes.map { it.id }.toSet(),
        beat: Int = 0,
        allBuilds: Boolean = true,
    ): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "padding", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            textHeightMeasurer = measurer
            selectLocation("s1", beat)
            selectNodes(selected, primaryId = selected.first())
            editAllBuilds = allBuilds
        }
    }

    private fun DocumentElementInspectorController.shown(id: String = "t", beat: Int = 0): NodeSpec =
        JsonMergePatch.resolveNodeAtBeat(checkNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, id)), beat)

    private fun DocumentElementInspectorController.heights(id: String = "t") = (0..2).map { shown(id, it).frame?.h }

    private fun needed(node: NodeSpec): Double = measurer.heightAt(checkNotNull(node.text), checkNotNull(node.frame?.w))

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 700.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.visible(tag: String): SemanticsNodeInteraction =
        onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

    private fun ComposeUiTest.type(tag: String, value: String) {
        visible("ciacola-scrub-input-$tag").apply {
            performClick()
            performTextReplacement(value)
            performKeyInput { pressKey(Key.Enter) }
        }
        waitForIdle()
    }

    private fun assertOneUndoStepBackTo(before: DeckDocument, c: DocumentElementInspectorController) {
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step: ${c.store.undoHistoryLabels()}")
        c.store.undo()
        assertEquals(before, c.store.document)
    }

    @Test
    fun `a typed padding grows the frame to fit the text`() = runComposeUiTest {
        val c = controller(text())
        val before = c.store.document
        show(c)
        type(PADDING, "30")
        assertEquals(PaddingSpec(30.0), c.shown().text?.surface?.padding)
        assertEquals(needed(c.shown()), c.shown().frame?.h)
        assertEquals(home.copy(h = null), c.shown().frame?.copy(h = null), "only the height changes")
        runOnIdle { assertOneUndoStepBackTo(before, c) }
    }

    @Test
    fun `dragging the padding up and back down leaves the frame as it was`() = runComposeUiTest {
        val c = controller(text())
        val before = c.store.document
        show(c)
        val label = visible("ciacola-scrub-label-$PADDING")
        label.performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(10.dp.toPx(), 0f), delayMillis = 30) }
        }
        waitForIdle()
        assertTrue(checkNotNull(c.shown().text?.surface?.padding).top > 0.0, "the drag changes the padding")
        assertEquals(needed(c.shown()), c.shown().frame?.h, "the frame follows the drag")

        label.performMouseInput {
            repeat(12) { moveBy(Offset(-10.dp.toPx(), 0f), delayMillis = 30) }
            release()
        }
        waitForIdle()
        assertEquals(PaddingSpec(0.0), c.shown().text?.surface?.padding)
        assertEquals(home, c.shown().frame)
        runOnIdle { assertOneUndoStepBackTo(before, c) }
    }

    @Test
    fun `a narrower width grows the frame and a wider one keeps it`() = runComposeUiTest {
        val c = controller(text())
        val before = c.store.document
        show(c)
        type(W, "200")
        assertEquals(200.0, c.shown().frame?.w)
        assertEquals(needed(c.shown()), c.shown().frame?.h)
        val grown = c.shown().frame?.h
        runOnIdle { assertOneUndoStepBackTo(before, c) }
        type(W, "200")
        type(W, "400")
        assertEquals(grown, c.shown().frame?.h, "the frame does not shrink back on its own")
    }

    @Test
    fun `a width for this build grows the frame of this build only`() = runComposeUiTest {
        val c = controller(text(builds = listOf(frameChange(2, "w" to 400.0, "h" to 60.0))), beat = 1, allBuilds = false)
        show(c)
        type(W, "200")
        assertEquals(listOf<Double?>(40.0, needed(c.shown(beat = 1)), 60.0), c.heights())
    }

    @Test
    fun `a width for all builds grows only the builds that need it`() = runComposeUiTest {
        val c = controller(text(builds = listOf(frameChange(2, "h" to 300.0))), beat = 1)
        show(c)
        type(W, "200")
        val needed = needed(c.shown())
        assertEquals(listOf<Double?>(needed, needed, 300.0), c.heights())
    }

    @Test
    fun `every selected text area grows as far as it needs`() = runComposeUiTest {
        val c = controller(text("a"), text("b", home.copy(y = 400.0, w = 200.0, h = 300.0)), text("c", home.copy(y = 800.0, w = 320.0)))
        val before = c.store.document
        show(c)
        type(PADDING, "20")
        assertEquals(listOf<Double?>(needed(c.shown("a")), 300.0, needed(c.shown("c"))), listOf("a", "b", "c").map { c.shown(it).frame?.h })
        assertTrue(needed(c.shown("a")) < needed(c.shown("c")), "the narrow one wraps")
        runOnIdle { assertOneUndoStepBackTo(before, c) }
    }

    @Test
    fun `resetting the width of a build grows the frame when the text wraps again`() = runComposeUiTest {
        val c = controller(text(frame = home.copy(w = 100.0, h = 120.0), builds = listOf(frameChange(1, "w" to 400.0, "h" to 40.0))), beat = 1, allBuilds = false)
        show(c)
        visible("ciacola-scrub-box-$W").performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(100.0, c.shown(beat = 1).frame?.w)
        assertEquals(needed(c.shown(beat = 1)), c.shown(beat = 1).frame?.h)
    }

    @Test
    fun `padding on one side grows the frame by that side`() {
        val c = controller(text())
        assertTrue(c.setSurfacePadding(NodeKind.Text, PaddingSpec(left = 0.0, top = 25.0, right = 0.0, bottom = 0.0)))
        assertEquals(65.0, c.shown().frame?.h)
    }

    @Test
    fun `a scaled text and a text in a stack grow in their own units`() {
        for (node in listOf(
            text().copy(scale = ScaleValue.Uniform(2.0)),
            NodeSpec(id = "stack", frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 500.0), stack = ContainerPayload(children = listOf(text()))),
        )) {
            val c = controller(node, selected = setOf("t"))
            assertTrue(c.setSurfacePadding(NodeKind.Text, PaddingSpec(30.0)))
            assertEquals(needed(c.shown()), c.shown().frame?.h, node.id)
        }
    }

    @Test
    fun `a text in a row grows only when it has a height of its own`() {
        val children = listOf(text("own"), text("free", home.copy(h = null)))
        val row = NodeSpec(id = "row", frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 500.0), row = ContainerPayload(children = children))
        val c = controller(row, selected = setOf("own", "free"))
        assertTrue(c.setSurfacePadding(NodeKind.Text, PaddingSpec(30.0)))
        assertEquals(listOf<Double?>(needed(c.shown("own")), null), listOf("own", "free").map { c.shown(it).frame?.h })
    }

    @Test
    fun `a radius and a height leave the frame of a text that does not fit`() = runComposeUiTest {
        val c = controller(text(frame = home.copy(h = 20.0)))
        show(c)
        type("ciacola-doc-surface-radius", "12")
        assertEquals(20.0, c.shown().frame?.h, "a corner needs no more room")
        runOnIdle { c.setSurfaceFill("accent") }
        assertEquals(20.0, c.shown().frame?.h, "a fill needs no more room")
        type("ciacola-doc-frame-h", "25")
        assertEquals(25.0, c.shown().frame?.h, "a height is what the author chose")
    }

    @Test
    fun `the stage handles choose the height themselves`() {
        val short = home.copy(h = 20.0)
        val c = controller(text(frame = short), beat = 1, allBuilds = false)
        assertTrue(c.beginResizeGesture("t", short))
        c.updateResizeGesture("t", short.copy(w = 200.0))
        c.commitResizeGesture()
        assertEquals(200.0, c.shown(beat = 1).frame?.w)
        assertEquals(20.0, c.shown(beat = 1).frame?.h, "one element")

        val group = controller(text("a", short), text("b", short.copy(y = 200.0)), beat = 1, allBuilds = false)
        val rects = mapOf("a" to Rect(100f, 100f, 500f, 120f), "b" to Rect(100f, 200f, 500f, 220f))
        assertTrue(group.beginGroupResizeGesture(2))
        group.updateGroupResizeGesture(Rect(100f, 100f, 500f, 220f), Rect(100f, 100f, 300f, 220f), rects)
        group.endGroupResizeGesture(commit = true)
        assertEquals(listOf<Double?>(200.0, 200.0), listOf("a", "b").map { group.shown(it, beat = 1).frame?.w })
        assertEquals(listOf<Double?>(20.0, 20.0), listOf("a", "b").map { group.shown(it, beat = 1).frame?.h }, "a group")
    }

    private companion object {
        const val PADDING = "ciacola-doc-surface-padding"
        const val W = "ciacola-doc-frame-w"
    }
}
