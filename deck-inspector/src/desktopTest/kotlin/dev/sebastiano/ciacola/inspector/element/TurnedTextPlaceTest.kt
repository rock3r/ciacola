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
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A turned or scaled text that gets taller keeps the start of its first line in place on the stage. */
@OptIn(ExperimentalTestApi::class)
class TurnedTextPlaceTest {

    /** Each line of the text is 300 units long at size 40, wraps inside the padding, and is as tall as its size. */
    private val measurer = DocumentTextHeightMeasurer { payload, width ->
        val size = payload.size ?: 40.0
        val padding = payload.surface?.padding ?: PaddingSpec(0.0)
        val inner = (width - padding.left - padding.right).coerceAtLeast(1.0)
        val lines = payload.value.plainText.count { it == '\n' } + 1
        lines * ceil(300.0 * size / 40.0 / inner) * size + padding.top + padding.bottom
    }

    /** One line that just fits its frame. */
    private val home = FrameSpec(x = 600.0, y = 400.0, w = 400.0, h = 40.0)

    private val area = NodeSpec(id = "t", frame = home, rotation = 90.0, text = TextPayload(value = RichTextValue.Plain("Some words")))

    private val box = area.copy(frame = home.copy(h = null), rotation = 30.0, text = area.text?.copy(layout = TextLayouts.BOX))

    private fun change(beat: Int, key: String, value: Double) = Build.Change(beat = beat, set = buildJsonObject { put(key, value) })

    private fun controller(node: NodeSpec, beat: Int = 0, allBuilds: Boolean = true): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = listOf(node))
        val store = DeckDocumentStore(DeckDocument(id = "turned", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            textHeightMeasurer = measurer
            selectLocation("s1", beat)
            selectNode("t")
            editAllBuilds = allBuilds
        }
    }

    private fun DeckDocument.shown(beat: Int = 0): NodeSpec =
        JsonMergePatch.resolveNodeAtBeat(checkNotNull(DocumentThemeResolver.findNode(slides.single().nodes, "t")), beat)

    private fun DocumentElementInspectorController.shown(beat: Int = 0): NodeSpec = store.document.shown(beat)

    private fun height(node: NodeSpec): Double =
        node.layoutFrameHeight ?: measurer.heightAt(checkNotNull(node.text), checkNotNull(node.frame?.w))

    /** Where the stage draws the top-left corner of [node]. */
    private fun corner(node: NodeSpec): Offset {
        val frame = checkNotNull(node.frame)
        val left = (frame.x ?: 0.0).toFloat()
        val top = (frame.y ?: 0.0).toFloat()
        val layout = Rect(left, top, left + checkNotNull(frame.w).toFloat(), top + height(node).toFloat())
        val corner = NodeDrawTransform.matrix(node, layout).mapPoint(0.0, 0.0)
        return Offset(corner.x.toFloat(), corner.y.toFloat())
    }

    private fun assertInPlace(before: NodeSpec, after: NodeSpec, what: String) {
        // The frame is written in half units, so the corner can be a little off.
        val distance = (corner(before) - corner(after)).getDistance()
        assertTrue(distance <= 1f, "$what: the text started at ${corner(before)} and starts at ${corner(after)} now")
    }

    private fun assertTallerInPlace(before: NodeSpec, after: NodeSpec, what: String) {
        assertTrue(height(after) > height(before), "$what: the text gets taller")
        assertInPlace(before, after, what)
    }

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

    /** Types [value] in the field [tag] for [node]: its text gets taller in place, as one undo step. */
    private fun ComposeUiTest.assertFieldKeepsPlace(node: NodeSpec, tag: String, value: String) {
        val c = controller(node)
        val before = c.store.document
        show(c)
        type(tag, value)
        assertTallerInPlace(node, c.shown(), "$tag = $value")
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step: ${c.store.undoHistoryLabels()}")
        runOnIdle { c.store.undo() }
        assertEquals(before, c.store.document)
    }

    @Test
    fun `a bigger size keeps a turned text area in place`() = runComposeUiTest { assertFieldKeepsPlace(area, SIZE, "90") }

    @Test
    fun `a bigger size keeps a turned text box in place`() = runComposeUiTest { assertFieldKeepsPlace(box, SIZE, "90") }

    @Test
    fun `a padding keeps a turned text area in place`() = runComposeUiTest { assertFieldKeepsPlace(area, PADDING, "30") }

    @Test
    fun `a padding keeps a turned text box in place`() = runComposeUiTest { assertFieldKeepsPlace(box, PADDING, "30") }

    @Test
    fun `a narrower width keeps a turned text area in place`() = runComposeUiTest { assertFieldKeepsPlace(area, W, "200") }

    @Test
    fun `a narrower width keeps a turned text box in place`() = runComposeUiTest { assertFieldKeepsPlace(box, W, "200") }

    @Test
    fun `dragging the width of a turned text keeps it in place in both directions`() = runComposeUiTest {
        val c = controller(area.copy(frame = home.copy(w = 302.0)))
        val before = c.shown()
        show(c)
        val label = visible("ciacola-scrub-label-$W")
        label.performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(10.dp.toPx(), 0f), delayMillis = 30) }
        }
        waitForIdle()
        assertNotEquals(before.frame?.w, c.shown().frame?.w, "the drag changes the width")
        assertInPlace(before, c.shown(), "wider")
        // The text wraps when the width is below 300.
        label.performMouseInput { repeat(12) { moveBy(Offset(-10.dp.toPx(), 0f), delayMillis = 30) } }
        waitForIdle()
        assertTallerInPlace(before, c.shown(), "narrower")
        label.performMouseInput { release() }
        waitForIdle()
        assertEquals(1, c.store.undoHistoryLabels().size)
        runOnIdle { c.store.undo() }
        assertEquals(before, c.shown())
    }

    @Test
    fun `a new line keeps the first one in place at any angle, scale and origin`() {
        val nodes = listOf(
            "area" to area,
            "area at 200 degrees" to area.copy(rotation = 200.0),
            "box" to box,
            "scaled" to area.copy(rotation = 0.0, scale = ScaleValue.Uniform(2.0)),
            "turned and scaled" to box.copy(scale = ScaleValue.NonUniform(0.5, 1.5)),
            "own origin" to area.copy(rotation = 45.0, origin = Vec2(0.25, 1.0)),
        )
        for ((name, node) in nodes) {
            val c = controller(node)
            c.applyWholeTextReplacement("Some\nwords")
            assertTallerInPlace(node, c.shown(), name)
        }
    }

    @Test
    fun `a text that turns around its top left corner keeps its position`() {
        val node = area.copy(rotation = 45.0, origin = Vec2(0.0, 0.0))
        val c = controller(node)
        c.applyWholeTextReplacement("Some\nwords")
        assertEquals(home.copy(h = 80.0), c.shown().frame)
    }

    @Test
    fun `a text box that gets shorter again goes back to its place`() {
        val c = controller(box)
        c.applyWholeTextReplacement("Some\nmore\nwords")
        assertTallerInPlace(box, c.shown(), "three lines")
        c.applyWholeTextReplacement("Some words")
        assertEquals(height(box), height(c.shown()))
        assertInPlace(box, c.shown(), "one line again")
    }

    @Test
    fun `level text keeps exactly the position it has`() {
        for (frame in listOf(home, home.copy(x = 600.3, y = 400.7), home.copy(x = null))) {
            for (node in listOf(area.copy(rotation = 0.0, frame = frame), box.copy(rotation = 360.0, frame = frame.copy(h = null)))) {
                val c = controller(node)
                c.applyWholeTextReplacement("Some\nwords")
                assertEquals(frame.copy(h = null), c.shown().frame?.copy(h = null))
            }
        }
    }

    @Test
    fun `text that its container places gets no position`() {
        val aligned = area.copy(frame = home.copy(x = null, y = null), align = "center")
        val c = controller(aligned)
        c.applyWholeTextReplacement("Some\nwords")
        assertEquals(aligned.frame?.copy(h = 80.0), c.shown().frame, "aligned")

        val row = NodeSpec(id = "row", frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 500.0), row = ContainerPayload(children = listOf(area)))
        val inRow = controller(row)
        inRow.applyWholeTextReplacement("Some\nwords")
        assertEquals(home.copy(h = 80.0), inRow.shown().frame, "in a row")
    }

    @Test
    fun `a text that shrinks to fit keeps its position when its width changes`() {
        val c = controller(area.copy(text = area.text?.copy(autofit = true)))
        assertTrue(c.setFrame(w = 200.0))
        assertEquals(home.copy(w = 200.0), c.shown().frame)
    }

    @Test
    fun `steps with another angle stay in place too`() {
        val node = area.copy(rotation = 30.0, builds = listOf(change(1, "rotation", 0.0), change(2, "rotation", 90.0)))
        for (beat in 0..1) {
            val c = controller(node, beat = beat)
            val before = (0..2).map { c.shown(it) }
            c.applyWholeTextReplacement("Some\nwords")
            for (step in 0..2) assertTallerInPlace(before[step], c.shown(step), "step $step, edited on step $beat")
            assertEquals(before[1].frame?.copy(h = 80.0), c.shown(1).frame, "the level step has the position it had")
        }
    }

    @Test
    fun `the motion path of a later step still ends at its new place`() {
        val frame = buildJsonObject {
            put("x", 900.0)
            put("y", 500.0)
        }
        val move = Build.Change(beat = 2, set = buildJsonObject { put("frame", frame) }, path = "M 0 0 L 300 100")
        val node = area.copy(builds = listOf(change(1, "rotation", 0.0), move))
        val c = controller(node)
        c.applyWholeTextReplacement("Some\nwords")

        assertNotEquals(home.x, c.shown(0).frame?.x, "the turned step gets a new position")
        for (beat in 0..2) assertInPlace(JsonMergePatch.resolveNodeAtBeat(node, beat), c.shown(beat), "step $beat")
        val start = checkNotNull(c.shown(1).frame?.explicitPosition)
        val end = checkNotNull(c.shown(2).frame?.explicitPosition)
        val moved = checkNotNull(DocumentThemeResolver.findNode(c.store.document.slides.single().nodes, "t"))
        val path = moved.builds.filterIsInstance<Build.Change>().single { it.beat == 2 }.path
        val pathEnd = checkNotNull(path?.let(MotionPath::parse)).end
        assertEquals(end.x - start.x, pathEnd.x, 0.02, "the path $path ends where the text stops")
        assertEquals(end.y - start.y, pathEnd.y, 0.02, "the path $path ends where the text stops")
    }

    @Test
    fun `text of one step leaves the place of the steps around it`() {
        val laterText = Build.Change(beat = 2, set = JsonMergePatch.nestedPatch(listOf("text", "value"), JsonPrimitive("Other words")))
        for (node in listOf(area, box)) {
            val c = controller(node.copy(builds = listOf(laterText)), beat = 1, allBuilds = false)
            val before = (0..2).map { c.shown(it) }
            c.applyWholeTextReplacement("Some\nwords")
            assertEquals(before[0].frame, c.shown(0).frame, "the step before")
            assertTallerInPlace(before[1], c.shown(1), "the edited step")
            assertInPlace(before[2], c.shown(2), "the step after")
        }
    }

    @Test
    fun `typing on the stage keeps the place and saving does not move it`() {
        for (node in listOf(area, box)) {
            val c = controller(node)
            assertTrue(c.startInlineTextEdit("t"))
            val oneLine = TextRangeEdit(4, 1, "\n")
            c.previewInlineTextEdits(listOf(oneLine), "Some\nwords")
            assertTallerInPlace(node, c.shown(), "while typing")
            val twoLines = listOf(oneLine, TextRangeEdit(5, 0, "\n"))
            c.previewInlineTextEdits(twoLines, "Some\n\nwords")
            assertTallerInPlace(node, c.shown(), "a second line")
            val typed = c.shown()
            assertTrue(c.commitInlineTextEdits(twoLines, "Some\n\nwords"))
            assertEquals(typed, c.shown(), "saved as the stage showed it")
            assertEquals(1, c.store.undoHistoryLabels().size)
            c.store.undo()
            assertEquals(node, c.shown())
        }
    }

    @Test
    fun `a line typed and removed in one session leaves the frame as it was`() {
        val c = controller(area)
        assertTrue(c.startInlineTextEdit("t"))
        val newLine = TextRangeEdit(10, 0, "\n")
        c.previewInlineTextEdits(listOf(newLine), "Some words\n")
        assertTallerInPlace(area, c.shown(), "while typing")
        c.previewInlineTextEdits(listOf(newLine, TextRangeEdit(10, 1, "")), "Some words")
        assertEquals(home, c.shown().frame)
    }

    private companion object {
        const val SIZE = "ciacola-doc-text-size"
        const val PADDING = "ciacola-doc-surface-padding"
        const val W = "ciacola-doc-frame-w"
    }

    @Test
    fun `an edit that also moves the text keeps the new place`() {
        val c = controller(area)
        assertTrue(c.setFrame(x = 200.0, w = 200.0))
        assertTallerInPlace(area.copy(frame = home.copy(x = 200.0, w = 200.0)), c.shown(), "moved and narrower")
    }
}
