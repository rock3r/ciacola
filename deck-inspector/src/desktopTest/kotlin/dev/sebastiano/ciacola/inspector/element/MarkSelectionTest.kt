package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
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
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Mark section with several marks selected: each row shows and edits the marks it applies to. */
@OptIn(ExperimentalTestApi::class)
class MarkSelectionTest {

    private fun text(id: String, words: String) = NodeSpec(id = id, text = TextPayload(value = RichTextValue.Plain(words)))

    private fun mark(id: String, style: String, on: String = "title", change: MarkPayload.() -> MarkPayload = { this }) =
        NodeSpec(id = id, mark = MarkPayload(anchor = on, style = style).change())

    /** Shows a slide with two texts and [marks], with all the marks selected, the first one first. */
    private fun ComposeUiTest.show(vararg marks: NodeSpec): DeckDocumentStore {
        val nodes = listOf(text("title", "marked words"), text("body", "a longer text with more words")) + marks
        val store = DeckDocumentStore(DeckDocument(id = "marks", slides = listOf(SlideSpec(id = "s1", nodes = nodes))), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(marks.map { it.id }.toSet(), primaryId = marks.first().id)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                // Within the test window, so every row can be scrolled into reach.
                Box(Modifier.size(380.dp, 700.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    private fun <T> DeckDocumentStore.marks(vararg ids: String, read: (MarkPayload) -> T) = ids.map { read(node(it).mark!!) }

    private fun ComposeUiTest.assertMixedNumbers(vararg fields: String) {
        for (field in fields) onNodeWithTag("ciacola-scrub-placeholder-ciacola-mark-$field", useUnmergedTree = true).assertTextEquals("Mixed")
    }

    private fun ComposeUiTest.input(field: String) = onNodeWithTag("ciacola-scrub-input-ciacola-mark-$field", useUnmergedTree = true)

    private fun ComposeUiTest.type(field: String, value: String) {
        input(field).performScrollTo()
        input(field).performClick()
        input(field).performTextReplacement(value)
        input(field).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    /** Types [value] in [field] with [edited] and [other] selected, in both orders: only [edited] changes, with [change]. */
    private fun assertOnlyOneChanges(field: String, value: String, edited: NodeSpec, other: NodeSpec, change: MarkPayload.() -> MarkPayload) {
        for (marks in listOf(listOf(edited, other), listOf(other, edited))) runComposeUiTest {
            val store = show(*marks.toTypedArray())
            type(field, value)
            assertEquals(edited.mark?.change(), store.node(edited.id).mark)
            assertEquals(other, store.node(other.id))
        }
    }

    @Test
    fun differentHighlightersShowEveryNumberAsMixed() = runComposeUiTest {
        show(
            mark("a", "highlighter") { copy(start = 1, end = 4, opacity = 0.2, extent = 0.5, padding = 0.1, seed = 2) },
            mark("b", "highlighter") { copy(start = 5, end = 9, opacity = 0.8, extent = 0.9, padding = 0.3, seed = 7) },
        )
        assertMixedNumbers("opacity", "start", "end", "extent", "padding", "seed")
    }

    @Test
    fun differentUnderlinesShowEveryNumberAsMixed() = runComposeUiTest {
        show(
            mark("a", "underline") { copy(thickness = 0.05, offset = 0.1) },
            mark("b", "underline") { copy(thickness = 0.2, offset = 0.4) },
        )
        assertMixedNumbers("thickness", "offset")
    }

    @Test
    fun differentStylesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = show(mark("a", "highlighter"), mark("b", "strike"))
        assertPickerShows("ciacola-mark-style", "Mixed")
        pick("ciacola-mark-style", "Underline")
        assertEquals(listOf("underline", "underline"), store.marks("a", "b") { it.style })
        runOnIdle { store.undo() }
        assertEquals(listOf("highlighter", "strike"), store.marks("a", "b") { it.style }, "one undo step")
    }

    @Test
    fun differentShapesShowMixedAndAPickLeavesAnUnderlineAlone() = runComposeUiTest {
        val underline = mark("line", "underline")
        val store = show(mark("a", "highlighter") { copy(shape = "rect") }, mark("b", "highlighter"), underline)
        assertPickerShows("ciacola-mark-shape", "Mixed")
        pick("ciacola-mark-shape", "Rectangle")
        assertEquals(listOf("rect", "rect"), store.marks("a", "b") { it.shape })
        assertEquals(underline, store.node("line"))
    }

    @Test
    fun differentColorsShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = show(mark("a", "highlighter") { copy(color = "accent") }, mark("b", "highlighter"))
        onNodeWithTag("ciacola-doc-mark-color-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
        press(onNodeWithTag("ciacola-doc-mark-color-token-dropdown", useUnmergedTree = true))
        press(onNodeWithTag("ciacola-doc-mark-color-token-foreground", useUnmergedTree = true))
        assertEquals(listOf("foreground", "foreground"), store.marks("a", "b") { it.color })
    }

    @Test
    fun theHeightChangesOnlyTheHighlight() =
        assertOnlyOneChanges("extent", "0.5", mark("a", "highlighter"), mark("b", "underline")) { copy(extent = 0.5) }

    @Test
    fun theThicknessLeavesTheHighlight() =
        assertOnlyOneChanges("thickness", "0.2", mark("a", "strike"), mark("b", "highlighter")) { copy(thickness = 0.2) }

    @Test
    fun theOffsetChangesOnlyTheUnderline() =
        assertOnlyOneChanges("offset", "0.4", mark("a", "underline"), mark("b", "strike")) { copy(offset = 0.4) }

    @Test
    fun theVariationLeavesARectangle() =
        assertOnlyOneChanges("seed", "9", mark("a", "highlighter"), mark("b", "highlighter") { copy(shape = "rect") }) { copy(seed = 9) }

    @Test
    fun aResetLeavesTheMarksTheRowDoesNotApplyTo() = runComposeUiTest {
        // An underline keeps the height it had as a highlight, unused, until it is one again.
        val underline = mark("line", "underline") { copy(extent = 0.9) }
        val store = show(mark("a", "highlighter") { copy(extent = 0.5) }, underline)
        onNodeWithTag("ciacola-scrub-box-ciacola-mark-extent", useUnmergedTree = true).performScrollTo().performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(listOf(null), store.marks("a") { it.extent })
        assertEquals(underline, store.node("line"))
    }

    @Test
    fun marksOnOneTextTakeTheSameRange() = runComposeUiTest {
        val store = show(mark("a", "highlighter") { copy(start = 1, end = 4) }, mark("b", "highlighter") { copy(start = 5, end = 9) })
        type("start", "2")
        type("end", "8")
        assertEquals(listOf(2 to 8, 2 to 8), store.marks("a", "b") { it.start to it.end })
        onNodeWithTag("ciacola-mark-range-notice", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aRangeThatEndsBeforeItStartsSaysWhyNothingIsDrawn() = runComposeUiTest {
        show(mark("a", "highlighter") { copy(start = 1, end = 4) })
        val notice = onNodeWithTag("ciacola-mark-range-empty", useUnmergedTree = true)
        notice.assertDoesNotExist()
        for (start in listOf("6", "4")) {
            type("start", start)
            notice.assertExists("From $start, To 4")
        }
        type("end", "9")
        notice.assertDoesNotExist()
    }

    @Test
    fun marksOnDifferentTextsKeepTheirRanges() = runComposeUiTest {
        show(mark("a", "highlighter"), mark("b", "highlighter", on = "body"))
        // Both go to the end of their text, which is at another character in each.
        assertMixedNumbers("end")
        for (field in listOf("start", "end")) input(field).assertIsNotEnabled()
        input("opacity").assertIsEnabled()
        onNodeWithTag("ciacola-mark-range-notice", useUnmergedTree = true).assertExists()
    }
}
