package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The keys that work on a line, in a text whose drawn lines are shorter than those of the hidden field. */
@OptIn(ExperimentalTestApi::class)
class InPlaceLineKeysTest {

    private val words = "alpha beta gamma delta epsilon zeta"
    private lateinit var drawn: TextLayoutResult

    private fun ComposeUiTest.edit(): DocumentElementInspectorController {
        val document = DeckDocument(
            id = "line-keys",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(NodeSpec(id = "text", frame = FrameSpec(0.0, 0.0, 600.0, 400.0), text = TextPayload(RichTextValue.Plain(words)))),
                ),
            ),
        )
        val controller = DocumentElementInspectorController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        controller.selectLocation("s1", 0)
        val registry = StageInspectionRegistry()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) {
                            Box(Modifier.fillMaxSize()) {
                                BasicText(
                                    text = controller.inlineEditingPayload()?.value?.plainText ?: words,
                                    modifier = Modifier.width(300.dp).onPlaced { registry.recordTextCoordinates("text", it, owner = registry) },
                                    style = TextStyle(fontSize = 40.sp),
                                    onTextLayout = {
                                        drawn = it
                                        registry.recordTextLayout("text", it, owner = registry)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        runOnIdle {
            controller.selectNode("text")
            assertTrue(controller.startInlineTextEdit("text"))
        }
        waitForIdle()
        return controller
    }

    private fun DocumentElementInspectorController.text() = inlineEditingPayload()?.value?.plainText

    @Test
    fun commandBackspaceAndControlKDeleteUpToTheDrawnLineEdges() = runComposeUiTest {
        assumeTrue("these are keys of macOS", DocumentElementAuthoringOps.isMacOs())
        val controller = edit()
        val start = drawn.getLineStart(1)
        val end = drawn.getLineEnd(1, visibleEnd = true)
        assertTrue(start > 0 && end < words.length, "the drawn text has more than two lines")

        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.performTextInputSelection(TextRange(start + 2))
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        assertEquals(words.removeRange(start + 2, end), controller.text())
        field.performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals(words, controller.text())

        field.performTextInputSelection(TextRange(end))
        field.performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Backspace) } }
        waitForIdle()
        assertEquals(words.removeRange(start, end), controller.text())
    }

    /** The slide draws the new line one frame after the key, so its lines are not known yet. */
    @Test
    fun commandBackspaceInTheFrameOfANewLineKeepsTheLineBefore() = runComposeUiTest {
        assumeTrue("this is a key of macOS", DocumentElementAuthoringOps.isMacOs())
        val controller = edit()
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.performTextInputSelection(TextRange(words.length))
        field.performKeyInput {
            keyDown(Key.Enter)
            keyUp(Key.Enter)
            keyDown(Key.MetaLeft)
            keyDown(Key.Backspace)
            keyUp(Key.Backspace)
            keyUp(Key.MetaLeft)
        }
        waitForIdle()
        assertEquals("$words\n", controller.text())
    }
}
