package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skiko.hostOs

/**
 * In-place text editing over the real slide renderer (#162): the renderer reports the layout it
 * draws, a press on a drawn glyph places the caret there, each keystroke reflows the slide, and the
 * cost of one keystroke is measured on the largest slide of the foundation deck.
 */
@OptIn(ExperimentalTestApi::class)
class StudioInPlaceTextRenderTest {
    /** The foundation deck with its largest slide first, and that slide's longest text node shown at rest. */
    private fun largestSlideDeck(): Pair<DeckDocument, String> {
        val doc = loadFoundationTestDocument()
        val largest = doc.slides.filter { !it.skipped }.maxBy { DocumentThemeResolver.flattenNodes(it.nodes).size }
        val target = DocumentThemeResolver.flattenNodes(largest.nodes)
            .filter { it.text != null && JsonMergePatch.isNodePresentAtBeat(it, 0) && it.builds.none { b -> b is Build.Enter } }
            .maxBy { it.text?.value?.plainText?.length ?: 0 }
        return doc.copy(slides = listOf(largest) + (doc.slides - largest)) to target.id
    }

    private class Mounted(
        val doc: DeckDocument,
        val nodeId: String,
        val registry: StageInspectionRegistry,
        val controller: DocumentElementInspectorController,
        val stageCoords: () -> LayoutCoordinates?,
    )

    private fun ComposeUiTest.mountLargestSlide(): Mounted {
        val (doc, nodeId) = largestSlideDeck()
        val store = createLoadedTestDeckStore(doc)
        val registry = StageInspectionRegistry()
        lateinit var controller: DocumentElementInspectorController
        var stageCoords: LayoutCoordinates? = null

        setKeymapContent {
            controller = remember { DocumentElementInspectorController(store = store) }
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val sb = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens),
            )
            val animatic = rememberAnimatic(storyboard = { sb })
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp).onPlaced { stageCoords = it }) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) { Easel(animatic) }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectLocation(doc.slides.first().id, 0) }
        waitForIdle()
        return Mounted(doc, nodeId, registry, controller) { stageCoords }
    }

    @Test
    fun aDoubleClickOnADrawnWordEditsInPlaceWithThatWordSelected() = runComposeUiTest {
        val m = mountLargestSlide()
        val drawn = assertNotNull(m.registry.textLayoutOf(m.nodeId), "the renderer reports the layout it draws at rest")
        val text = drawn.layout.layoutInput.text.text
        val wordStart = text.indexOf(' ').let { if (it < 0) 0 else it + 1 }
        val word = drawn.layout.getWordBoundary(wordStart)
        val glyph = drawn.layout.getBoundingBox(wordStart)
        val press = assertNotNull(drawn.localToTarget(assertNotNull(m.stageCoords()), glyph.center))

        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { doubleClick(press) }
        waitForIdle()

        assertEquals(m.nodeId, m.controller.inlineEditingNodeId, "a double-click on the text edits it in place")
        val selection = onNodeWithTag("ciacola-doc-inline-text-field").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(word, selection, "the word under the pointer is selected")
    }

    @Test
    fun aPressOnARenderedGlyphPlacesTheCaretAndTypingReflowsTheSlide() = runComposeUiTest {
        val m = mountLargestSlide()
        val doc = m.doc
        val nodeId = m.nodeId
        val registry = m.registry
        val controller = m.controller
        val stageCoords = m.stageCoords()
        runOnIdle { assertTrue(controller.startInlineTextEdit(nodeId)) }
        waitForIdle()

        val original = controller.inlineOriginalText
        val drawn = assertNotNull(registry.textLayoutOf(nodeId), "the renderer reports the layout it draws")
        assertEquals(original, drawn.layout.layoutInput.text.text, "the reported layout is the node's own text")

        // Press on the left quarter of the third glyph, where the slide really draws it.
        val glyph = drawn.layout.getBoundingBox(2)
        val pressInStage = drawn.localToTarget(assertNotNull(stageCoords), Offset(glyph.left + glyph.width * 0.25f, glyph.center.y))
        onNodeWithTag("ciacola-doc-inline-text-editor").performMouseInput { click(assertNotNull(pressInStage)) }
        waitForIdle()
        val selection = onNodeWithTag("ciacola-doc-inline-text-field").fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(TextRange(2), selection, "the caret lands before the glyph under the pointer")

        // Typing reflows the slide in its real font: the renderer reports the new text.
        onNodeWithTag("ciacola-doc-inline-text-field").performTextInput("Q")
        waitForIdle()
        val after = assertNotNull(registry.textLayoutOf(nodeId))
        assertEquals(original.substring(0, 2) + "Q" + original.substring(2), after.layout.layoutInput.text.text)

        // Keystroke cost on the largest slide: the preview write plus the frame that shows it.
        val samples = (0 until 40).map {
            val start = System.nanoTime()
            onNodeWithTag("ciacola-doc-inline-text-field").performTextInput("x")
            waitForIdle()
            (System.nanoTime() - start) / 1_000_000.0
        }.drop(5).sorted()
        // The frame alone: recomposition, layout and draw of the slide after one keystroke.
        mainClock.autoAdvance = false
        val firstFrames = ArrayList<Double>()
        val secondFrames = ArrayList<Double>()
        repeat(40) {
            onNodeWithTag("ciacola-doc-inline-text-field").performTextInput("z")
            var start = System.nanoTime()
            mainClock.advanceTimeByFrame() // The field's frame: the preview writes the document.
            firstFrames += (System.nanoTime() - start) / 1_000_000.0
            start = System.nanoTime()
            mainClock.advanceTimeByFrame() // The slide's frame: the renderer reflows the text.
            secondFrames += (System.nanoTime() - start) / 1_000_000.0
        }
        val frames = firstFrames.drop(5).sorted()
        val slideFrames = secondFrames.drop(5).sorted()
        mainClock.autoAdvance = true
        waitForIdle()
        val previewOnly = (0 until 40).map { i ->
            runOnIdle {
                val text = controller.inlineOriginalText + "y".repeat(i + 1)
                val start = System.nanoTime()
                controller.previewInlineTextEdits(emptyList(), text)
                (System.nanoTime() - start) / 1_000_000.0
            }
        }.drop(5).sorted()
        println(
            "IN_PLACE_KEYSTROKE slide=${doc.slides.first().id} node=$nodeId nodes=${DocumentThemeResolver.flattenNodes(doc.slides.first().nodes).size} " +
                "keystrokeAndFrame median=%.2fms p95=%.2fms; fieldFrame median=%.2fms p95=%.2fms; slideFrame median=%.2fms p95=%.2fms; previewWrite median=%.2fms p95=%.2fms".format(
                    samples[samples.size / 2], samples[(samples.size * 95) / 100],
                    frames[frames.size / 2], frames[(frames.size * 95) / 100],
                    slideFrames[slideFrames.size / 2], slideFrames[(slideFrames.size * 95) / 100],
                    previewOnly[previewOnly.size / 2], previewOnly[(previewOnly.size * 95) / 100],
                ),
        )
    }
    private val field = "ciacola-doc-inline-text-field"

    private fun ComposeUiTest.fieldSelection(): TextRange =
        onNodeWithTag(field).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    /** Presses on the left quarter of the glyph at [offset], where the slide draws it, to put the caret there. */
    private fun ComposeUiTest.pressBefore(m: Mounted, offset: Int, shift: Boolean = false, dragTo: Int? = null) {
        val drawn = assertNotNull(m.registry.textLayoutOf(m.nodeId))
        val stage = assertNotNull(m.stageCoords())
        fun at(o: Int): Offset {
            val glyph = drawn.layout.getBoundingBox(o)
            return assertNotNull(drawn.localToTarget(stage, Offset(glyph.left + glyph.width * 0.25f, glyph.center.y)))
        }
        val editor = onNodeWithTag("ciacola-doc-inline-text-editor")
        if (!shift) {
            editor.performMouseInput { click(at(offset)) }
        } else {
            editor.performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse {
                    moveTo(at(offset))
                    press()
                    if (dragTo != null) moveTo(at(dragTo))
                    release()
                }
                key { keyUp(Key.ShiftLeft) }
            }
        }
        waitForIdle()
    }

    /** The line start and end keys of this platform's text field keymap. */
    private fun ComposeUiTest.pressLineEdge(toEnd: Boolean, shift: Boolean = false) {
        onNodeWithTag(field).performKeyInput {
            val press = {
                if (hostOs.isMacOS) {
                    withKeyDown(Key.MetaLeft) { pressKey(if (toEnd) Key.DirectionRight else Key.DirectionLeft) }
                } else {
                    pressKey(if (toEnd) Key.MoveEnd else Key.MoveHome)
                }
            }
            if (shift) withKeyDown(Key.ShiftLeft) { press() } else press()
        }
        waitForIdle()
    }

    @Test
    fun lineStartAndEndKeysFollowTheDrawnLinesNotTheHiddenFieldsLines() = runComposeUiTest {
        val m = mountLargestSlide()
        runOnIdle { assertTrue(m.controller.startInlineTextEdit(m.nodeId)) }
        waitForIdle()
        // Enough words that the slide wraps the text in its own font and width.
        onNodeWithTag(field).performTextInput(" and then a long run of plain words that the slide has to wrap onto more lines")
        waitForIdle()
        val drawn = assertNotNull(m.registry.textLayoutOf(m.nodeId)).layout
        assertTrue(drawn.lineCount >= 2, "the slide wraps the node's text over several lines")
        val fieldLayout = ArrayList<TextLayoutResult>().also { results ->
            onNodeWithTag(field).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        }.single()
        val line = 1
        val lineStart = drawn.getLineStart(line)
        val lineEnd = drawn.getLineEnd(line, visibleEnd = true)
        val fieldStarts = (0 until fieldLayout.lineCount).map(fieldLayout::getLineStart)
        assertTrue(lineStart !in fieldStarts, "the hidden field breaks its lines elsewhere (drawn $lineStart, field $fieldStarts)")

        val inside = lineStart + 2
        pressBefore(m, inside)
        assertEquals(TextRange(inside), fieldSelection())

        pressLineEdge(toEnd = false)
        assertEquals(TextRange(lineStart), fieldSelection(), "the line start key goes to the drawn line's start")
        pressLineEdge(toEnd = true)
        assertEquals(TextRange(lineEnd), fieldSelection(), "the line end key goes to the drawn line's visible end")
        pressLineEdge(toEnd = false, shift = true)
        assertEquals(TextRange(lineEnd, lineStart), fieldSelection(), "Shift selects back to the drawn line's start")
        assertEquals(m.nodeId, m.controller.inlineEditingNodeId, "the keys never end the session")
    }

    @Test
    fun aShiftDragKeepsItsAnchorAtTheEarlierSelectionStart() = runComposeUiTest {
        val m = mountLargestSlide()
        runOnIdle { assertTrue(m.controller.startInlineTextEdit(m.nodeId)) }
        waitForIdle()

        pressBefore(m, 10)
        assertEquals(TextRange(10), fieldSelection())
        pressBefore(m, 5, shift = true, dragTo = 7)

        assertEquals(TextRange(10, 7), fieldSelection(), "the anchor stays at 10 and offsets 7 to 10 are selected")
    }
    /** Three drawn lines, the middle one short: "abcdefghij", "x", "abcdefghij". Line 3 starts at 13. */
    private fun ComposeUiTest.editShortMiddleLine(m: Mounted) {
        runOnIdle { assertTrue(m.controller.startInlineTextEdit(m.nodeId)) }
        waitForIdle()
        onNodeWithTag(field).performTextReplacement("abcdefghij\nx\nabcdefghij")
        waitForIdle()
        assertEquals(3, assertNotNull(m.registry.textLayoutOf(m.nodeId)).layout.lineCount, "the slide draws the three lines")
        pressBefore(m, 8)
        assertEquals(TextRange(8), fieldSelection())
    }

    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        onNodeWithTag(field).performKeyInput { if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key) }
        waitForIdle()
    }

    @Test
    fun downTwiceThroughAShortLineReturnsToTheStartingColumn() = runComposeUiTest {
        val m = mountLargestSlide()
        editShortMiddleLine(m)
        press(Key.DirectionDown)
        assertEquals(TextRange(12), fieldSelection(), "the short line holds the caret at its end")
        press(Key.DirectionDown)
        assertEquals(TextRange(21), fieldSelection(), "the next line gets the starting column back")
    }

    @Test
    fun shiftDownTwiceThroughAShortLineSelectsToTheStartingColumn() = runComposeUiTest {
        val m = mountLargestSlide()
        editShortMiddleLine(m)
        press(Key.DirectionDown, shift = true)
        press(Key.DirectionDown, shift = true)
        assertEquals(TextRange(8, 21), fieldSelection(), "the selection ends in the starting column")
    }

    @Test
    fun aHorizontalMoveResetsTheKeptColumn() = runComposeUiTest {
        val m = mountLargestSlide()
        editShortMiddleLine(m)
        press(Key.DirectionDown)
        assertEquals(TextRange(12), fieldSelection())
        press(Key.DirectionLeft)
        assertEquals(TextRange(11), fieldSelection())
        press(Key.DirectionDown)
        assertEquals(TextRange(13), fieldSelection(), "after a horizontal move, Down uses the caret's new column")
    }
}
