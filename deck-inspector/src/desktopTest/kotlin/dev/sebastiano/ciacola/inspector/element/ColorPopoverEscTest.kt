package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup as ComposePopup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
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
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import java.awt.Shape
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupRenderer

/** `Esc` in the colour popover of an element drops a typed hex. Every other way out saves it. */
@OptIn(ExperimentalTestApi::class)
class ColorPopoverEscTest {

    private val pending = PendingTextEdits()

    private val previousFlag = JewelFlags.useCustomPopupRenderer

    @BeforeTest
    fun closePopupsAsTheAppDoes() {
        JewelFlags.useCustomPopupRenderer = true
    }

    @AfterTest
    fun restorePopups() {
        JewelFlags.useCustomPopupRenderer = previousFlag
    }

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "esc",
            title = "Esc",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                            text = TextPayload(value = RichTextValue.Plain("Title"), color = "accent"),
                        ),
                    ),
                ),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun color() = store.document.slides.single().nodes.single().text!!.color

    private fun controller() = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }

    private fun ComposeUiTest.show(content: @Composable () -> Unit) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalPendingTextEdits provides pending, LocalPopupRenderer provides EscClosesPopups, content = content)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.openColorPopover() {
        val controller = controller().apply { selectNode("title") }
        show { Box(Modifier.size(380.dp, 1400.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) } }
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private val ComposeUiTest.popover
        get() = onNodeWithTag("ciacola-doc-text-color-popover", useUnmergedTree = true)

    private val ComposeUiTest.hexField
        get() = onNodeWithTag("ciacola-doc-text-color-input", useUnmergedTree = true)

    private fun ComposeUiTest.typeHex(text: String, field: SemanticsNodeInteraction = hexField) {
        field.requestFocus()
        field.performTextReplacement(text)
        waitForIdle()
        assertEquals("accent", color(), "typing changes nothing yet")
    }

    private fun ComposeUiTest.pressInField(key: Key) {
        hexField.performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun `Esc drops a hex that was not confirmed`() {
        for (typed in listOf("#FF0000", "#f80")) runComposeUiTest {
            openColorPopover()
            typeHex(typed)
            pressInField(Key.Escape)
            popover.assertDoesNotExist()
            assertEquals("accent", color(), "after $typed")
            assertFalse(store.canUndo, "nothing to undo after $typed")
        }
    }

    @Test
    fun `Esc drops the hex in the popover of the text toolbar too`() = runComposeUiTest {
        val controller = controller()
        show {
            Box(Modifier.size(960.dp, 540.dp)) {
                DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f, onRestoreStageFocus = {}) {
                    Box(Modifier.fillMaxSize().focusable())
                }
            }
        }
        runOnIdle { controller.selectNode("title") }
        waitForIdle()
        onNodeWithTag("ciacola-text-toolbar-color").performClick()
        waitForIdle()
        val field = onNodeWithTag("ciacola-text-toolbar-color-input", useUnmergedTree = true)
        typeHex("#FF0000", field)
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("ciacola-text-toolbar-color-popover", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("accent", color())
        assertFalse(store.canUndo, "nothing to undo")
    }

    @Test
    fun `a held Esc closes the popover on the key-up, so the window under it gets no part of the press`() = runComposeUiTest {
        openColorPopover()
        hexField.requestFocus()
        hexField.performKeyInput { keyDown(Key.Escape) }
        waitForIdle()
        popover.assertExists()
        hexField.performKeyInput { keyUp(Key.Escape) }
        waitForIdle()
        popover.assertDoesNotExist()
    }

    /** A guard: this also holds without the `Esc` handling. */
    @Test
    fun `a click outside saves the typed hex`() = runComposeUiTest {
        openColorPopover()
        typeHex("#FF0000")
        // The label at the left of the row: the popover hangs from the right edge.
        onNodeWithTag("ciacola-doc-text-color-row", useUnmergedTree = true).performMouseInput { click(Offset(8f, height / 2f)) }
        waitForIdle()
        popover.assertDoesNotExist()
        assertEquals("#FF0000", color())
        runOnIdle { store.undo() }
        assertEquals("accent", color(), "one undo step")
    }

    /** A guard: this also holds without the `Esc` handling. */
    @Test
    fun `Esc keeps a hex that Enter confirmed`() = runComposeUiTest {
        openColorPopover()
        typeHex("#FF0000")
        pressInField(Key.Enter)
        pressInField(Key.Escape)
        popover.assertDoesNotExist()
        assertEquals("#FF0000", color())
    }

    /** A guard: leaving the deck and the App Bar commands save the text of an open field this way. */
    @Test
    fun `leaving the deck with the popover open saves the typed hex`() = runComposeUiTest {
        openColorPopover()
        typeHex("#FF0000")
        runOnIdle { pending.flushAll() }
        waitForIdle()
        assertEquals("#FF0000", color())
    }

    private fun ComposeUiTest.clickOutside() {
        onNodeWithTag("ciacola-doc-text-color-row", useUnmergedTree = true).performMouseInput { click(Offset(8f, height / 2f)) }
        waitForIdle()
        popover.assertDoesNotExist()
    }

    /** Another program saves the deck with [color] for the text. */
    private fun ComposeUiTest.reloadWith(color: String) {
        runOnIdle {
            val doc = store.document
            val slide = doc.slides.single()
            val node = slide.nodes.single().let { it.copy(text = it.text!!.copy(color = color)) }
            store.applyExternalChange(doc.copy(slides = listOf(slide.copy(nodes = listOf(node)))))
        }
        waitForIdle()
    }

    @Test
    fun `leaving the hex field untouched keeps a colour that another program saved`() = runComposeUiTest {
        openColorPopover()
        hexField.requestFocus()
        waitForIdle()
        reloadWith("#00FF00")
        clickOutside()
        assertEquals("#00FF00", color())
    }

    @Test
    fun `a hex that Enter saved does not come back over a later colour`() = runComposeUiTest {
        openColorPopover()
        typeHex("#FF0000")
        pressInField(Key.Enter)
        reloadWith("#00FF00")
        clickOutside()
        assertEquals("#00FF00", color())
    }

    /** A guard: this also holds without following the colour. */
    @Test
    fun `a typed hex stays while another program saves another colour`() = runComposeUiTest {
        openColorPopover()
        typeHex("#FF0000")
        reloadWith("#00FF00")
        clickOutside()
        assertEquals("#FF0000", color())
    }

    /**
     * Draws a popup in the test's own scene, and asks it to close on the key-down of an `Esc` that nothing
     * took, as the app's popup windows do. The popups of a test scene do not close on `Esc` by themselves.
     */
    private object EscClosesPopups : PopupRenderer {
        @Composable
        override fun Popup(
            popupPositionProvider: PopupPositionProvider,
            properties: PopupProperties,
            onDismissRequest: ((InputMode) -> Unit)?,
            onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
            onKeyEvent: ((KeyEvent) -> Boolean)?,
            cornerSize: CornerSize,
            windowShape: ((IntSize) -> Shape)?,
            content: @Composable () -> Unit,
        ) {
            ComposePopup(
                popupPositionProvider = popupPositionProvider,
                onDismissRequest = { onDismissRequest?.invoke(InputMode.Touch) },
                properties = properties,
                onPreviewKeyEvent = onPreviewKeyEvent,
                onKeyEvent = { event ->
                    when {
                        onKeyEvent?.invoke(event) == true -> true
                        event.key == Key.Escape && event.type == KeyEventType.KeyDown -> {
                            onDismissRequest?.invoke(InputMode.Keyboard)
                            true
                        }
                        else -> false
                    }
                },
                content = content,
            )
        }
    }
}
