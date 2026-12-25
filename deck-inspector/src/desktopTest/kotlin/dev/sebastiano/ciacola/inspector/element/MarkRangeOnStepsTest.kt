package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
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
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.clampedRange
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** From and To of a mark whose text is different on each step. */
@OptIn(ExperimentalTestApi::class)
class MarkRangeOnStepsTest {

    private fun text(id: String, first: String, vararg later: Pair<Int, String>) = NodeSpec(
        id = id,
        text = TextPayload(value = RichTextValue.Plain(first)),
        builds = later.map { (beat, words) -> Build.Change(beat = beat, set = buildJsonObject { putJsonObject("text") { put("value", words) } }) },
    )

    private fun range(beat: Int, start: Int, end: Int?) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("mark") { put("start", start); put("end", end) } })

    private fun mark(id: String, start: Int, end: Int?, vararg builds: Build) =
        NodeSpec(id = id, mark = MarkPayload(anchor = "t", start = start, end = end), builds = builds.toList())

    private val changingText = text("t", "fast builds", 1 to "Really fast builds")

    /** On "fast" on both steps of [changingText]. */
    private val onFast = mark("m", 0, 4, range(1, 7, 11))

    private class Shown(val store: DeckDocumentStore, val controller: DocumentElementInspectorController) {
        val before: DeckDocument = store.document

        fun node(id: String): NodeSpec = store.document.slides.single().nodes.single { it.id == id }

        /** The words that mark [id] marks on [beat]. */
        fun words(id: String, beat: Int): String {
            val mark = JsonMergePatch.resolveNodeAtBeat(node(id), beat).mark!!
            val text = JsonMergePatch.resolveNodeAtBeat(node(mark.anchor), beat).text!!.value.plainText
            return mark.clampedRange(text.length)?.let { text.substring(it) }.orEmpty()
        }

        fun words(id: String = "m"): List<String> = store.document.slides.single().beats.indices.map { words(id, it) }
    }

    /** Shows the inspector on [beat] with every mark of [nodes] selected. */
    private fun ComposeUiTest.show(vararg nodes: NodeSpec, beat: Int = 1, steps: Int = 2, allBuilds: Boolean = true): Shown {
        val slide = SlideSpec(id = "s1", beats = List(steps) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "marks", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        val marks = nodes.filter { it.mark != null }.map { it.id }
        controller.selectLocation("s1", beat)
        controller.selectNodes(marks.toSet(), primaryId = marks.first())
        controller.editAllBuilds = allBuilds
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return Shown(store, controller)
    }

    private fun ComposeUiTest.input(field: String) = onNodeWithTag("ciacola-scrub-input-ciacola-mark-$field", useUnmergedTree = true)

    private fun ComposeUiTest.press(field: String, key: Key) {
        input(field).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.typeOnly(field: String, value: String) {
        input(field).performClick()
        input(field).performTextReplacement(value)
        waitForIdle()
    }

    private fun ComposeUiTest.type(field: String, value: String) {
        typeOnly(field, value)
        press(field, Key.Enter)
    }

    private fun ComposeUiTest.assertOneUndoStep(shown: Shown) {
        runOnIdle { shown.store.undo() }
        assertEquals(shown.before, shown.store.document)
        assertFalse(shown.store.canUndo, "one undo step")
    }

    @Test
    fun `an arrow key in From moves the range on every step`() = runComposeUiTest {
        val shown = show(changingText, onFast)
        input("start").performClick()
        press("start", Key.DirectionUp)
        assertEquals(listOf("ast", "ast"), shown.words())
        assertOneUndoStep(shown)
    }

    @Test
    fun `a typed To moves the end on every step`() = runComposeUiTest {
        val shown = show(changingText, onFast)
        type("end", "13")
        assertEquals(listOf("fast b", "fast b"), shown.words())
        assertOneUndoStep(shown)
    }

    @Test
    fun `a drag of the To label moves the end on every step`() = runComposeUiTest {
        val shown = show(changingText, onFast)
        onNodeWithTag("ciacola-scrub-label-ciacola-mark-end", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(4) {
                moveBy(Offset(10.dp.toPx(), 0f))
                advanceEventTime(30)
            }
            release()
        }
        waitForIdle()
        val words = shown.words()
        assertTrue(words[1].length > "fast".length, "the drag moved the end: $words")
        assertEquals(words[1], words[0])
        assertOneUndoStep(shown)
    }

    @Test
    fun `To at the end of the text is an open end only where it reaches the end`() = runComposeUiTest {
        val shown = show(text("t", "fast builds today", 1 to "Really fast builds"), onFast)
        type("end", "18")
        assertEquals(listOf("fast builds", "fast builds"), shown.words())
        assertEquals(11, shown.node("m").mark?.end)
        assertEquals(null, JsonMergePatch.resolveNodeAtBeat(shown.node("m"), 1).mark?.end)
    }

    @Test
    fun `an edit of From keeps an open end open`() = runComposeUiTest {
        val shown = show(changingText, mark("m", 5, null, range(1, 12, null)))
        type("start", "13")
        assertEquals(listOf("uilds", "uilds"), shown.words())
        assertEquals(null, shown.node("m").mark?.end)
    }

    @Test
    fun `a range is never emptied on a step that is not shown`() = runComposeUiTest {
        val shown = show(text("t", "a fast one", 1 to "Really fast builds"), mark("m", 2, 6, range(1, 7, 11)))
        type("end", "18")
        type("start", "17")
        assertEquals(listOf("e", "s"), shown.words())
        type("start", "0")
        type("end", "1")
        assertEquals("R", shown.words("m", 1))
        assertEquals(1, shown.words("m", 0).length)
    }

    @Test
    fun `one range on texts of different lengths stays valid on each of them`() = runComposeUiTest {
        val shown = show(text("t", "fast", 1 to "fast builds"), mark("m", 0, 4))
        type("start", "3")
        type("end", "8")
        assertEquals(listOf("t", "t bui"), shown.words())
        assertTrue(shown.node("m").builds.isEmpty(), "one stored range marks the right characters on both steps")
        type("start", "6")
        assertEquals(listOf("t", "ui"), shown.words())
    }

    @Test
    fun `a step before the mark enters adds no change`() = runComposeUiTest {
        val enter = Build.Enter(beat = 1, effect = "draw")
        val shown = show(changingText, mark("m", 7, null, enter))
        type("start", "12")
        assertEquals("builds", shown.words("m", 1))
        assertEquals(listOf<Build>(enter), shown.node("m").builds)
    }

    @Test
    fun `a step where the mark is on another text keeps its range`() = runComposeUiTest {
        val toOther = Build.Change(beat = 2, set = buildJsonObject { putJsonObject("mark") { put("anchor", "u") } })
        val shown = show(changingText, text("u", "some other words"), mark("m", 0, 4, range(1, 7, 11), toOther), steps = 3)
        val onOther = shown.words("m", 2)
        type("start", "8")
        assertEquals(listOf("ast", "ast", onOther), shown.words())
    }

    @Test
    fun `each selected mark moves by its own difference`() = runComposeUiTest {
        val shown = show(changingText, onFast, mark("n", 5, 11, range(1, 12, 18)))
        type("start", "10")
        assertEquals(listOf("t", "t"), shown.words("m"))
        assertEquals(listOf("t builds", "t builds"), shown.words("n"))
        assertOneUndoStep(shown)
    }

    @Test
    fun `a typed range goes to the steps of the build it was typed on`() = runComposeUiTest {
        val shown = show(changingText, onFast)
        typeOnly("start", "8")
        runOnIdle { shown.controller.selectLocation("s1", 0) }
        waitForIdle()
        assertEquals(listOf("ast", "ast"), shown.words())
    }

    @Test
    fun `This build and the first step leave the other steps alone`() {
        runComposeUiTest {
            val shown = show(changingText, onFast, allBuilds = false)
            type("start", "8")
            assertEquals(listOf("fast", "ast"), shown.words())
        }
        runComposeUiTest {
            val shown = show(changingText, onFast, beat = 0)
            type("start", "1")
            assertEquals(listOf("ast", "fast"), shown.words())
        }
    }
}
