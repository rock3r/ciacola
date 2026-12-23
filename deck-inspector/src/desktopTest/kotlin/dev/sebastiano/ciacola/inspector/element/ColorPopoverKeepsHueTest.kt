package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Black and white have no hue. Picking one of them in the colour popover must not lose the hue the
 * person was working with.
 */
@OptIn(ExperimentalTestApi::class)
class ColorPopoverKeepsHueTest {

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "keeps-hue",
            title = "Keeps hue",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                            text = TextPayload(value = RichTextValue.Plain("Title"), style = "body", color = "#0000FF"),
                        ),
                    ),
                ),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun textColor() = store.document.slides.single().nodes.single().text?.color

    private fun ComposeUiTest.openColorPopover() {
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("title")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1400.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private val ComposeUiTest.canvas
        get() = onNodeWithTag("ciacola-doc-text-color-sv-canvas", useUnmergedTree = true)

    /** Drags to [x], [y] (fractions of the canvas; the picker clamps a point outside it to its edge). */
    private fun ComposeUiTest.dragTo(x: Float, y: Float) {
        canvas.performMouseInput { moveTo(Offset(width * x, height * y)) }
        waitForIdle()
    }

    private fun ComposeUiTest.pressPicker() {
        canvas.performMouseInput {
            moveTo(center)
            press()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.releasePicker() {
        canvas.performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun `dragging through black and white keeps the hue`() = runComposeUiTest {
        openColorPopover()
        pressPicker()
        dragTo(1.2f, 1.2f)
        assertEquals("#000000", textColor())
        dragTo(1.2f, -0.2f)
        assertEquals("#0000FF", textColor(), "back from black")
        dragTo(-0.2f, -0.2f)
        assertEquals("#FFFFFF", textColor())
        dragTo(1.2f, -0.2f)
        assertEquals("#0000FF", textColor(), "back from white")
        releasePicker()
    }

    @Test
    fun `a second drag that starts from black keeps the hue`() = runComposeUiTest {
        openColorPopover()
        pressPicker()
        dragTo(1.2f, 1.2f)
        releasePicker()
        assertEquals("#000000", textColor())
        pressPicker()
        dragTo(1.2f, -0.2f)
        releasePicker()
        assertEquals("#0000FF", textColor())
    }
}
