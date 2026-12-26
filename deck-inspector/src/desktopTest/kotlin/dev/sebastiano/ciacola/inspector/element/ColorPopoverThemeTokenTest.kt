package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ColorLiterals
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** An element that uses a theme colour shows it in the theme on stage, and keeps it until it is changed. */
@OptIn(ExperimentalTestApi::class)
class ColorPopoverThemeTokenTest {

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "token",
            title = "Token",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("accent" to "#112233")),
                "light" to DeckThemeSpec(
                    preset = "keynoteLight",
                    colors = mapOf("accent" to "#445566"),
                    typography = mapOf("body" to TextStyleOverride(size = 77.0)),
                ),
            ),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
                            text = TextPayload(value = RichTextValue.Plain("Title"), style = "body", color = "accent"),
                        ),
                    ),
                ),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun text() = store.document.slides.single().nodes.single().text!!

    private fun ComposeUiTest.openColorPopover(stageTheme: String?) {
        val controller = DocumentElementInspectorController(store)
        controller.stageThemeName = { stageTheme }
        controller.selectLocation("s1", 0)
        controller.selectNode("title")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1400.dp)) { DocumentElementInspectorUi(controller = controller, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-color-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private val ComposeUiTest.hexField
        get() = onNodeWithTag("ciacola-doc-text-color-input", useUnmergedTree = true)

    private fun ComposeUiTest.hexText() = hexField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `confirming the hex field unchanged keeps the theme colour`() = runComposeUiTest {
        openColorPopover(stageTheme = null)
        assertEquals("#112233", hexText())
        hexField.performClick()
        waitForIdle()
        hexField.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("accent", text().color)
        assertFalse(store.canUndo)
    }

    @Test
    fun `a Kotlin colour literal typed as hex is saved as a colour the stage reads`() = runComposeUiTest {
        openColorPopover(stageTheme = null)
        for ((typed, saved) in listOf("0xFFFF8800" to "#FFFF8800", "0x3366cc" to "#3366CC")) {
            hexField.performClick()
            hexField.performTextReplacement(typed)
            hexField.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(saved, text().color)
            assertNotNull(ColorLiterals.parse(text().color!!), "the stage must be able to read $typed")
        }
    }

    @Test
    fun `a short hex is saved in its long form when it is confirmed`() = runComposeUiTest {
        openColorPopover(stageTheme = null)
        for ((typed, key, saved) in listOf(Triple("#f80", Key.Enter, "#FF8800"), Triple("8abc", Key.Tab, "#88AABBCC"))) {
            val before = text().color
            hexField.performClick()
            hexField.performTextClearance()
            for (digit in typed) {
                hexField.performTextInput(digit.toString())
                waitForIdle()
                assertEquals(before, text().color, "typing $typed changes nothing yet")
            }
            assertEquals(typed, hexText())
            hexField.performKeyInput { pressKey(key) }
            waitForIdle()
            assertEquals(saved, text().color)
        }
    }

    @Test
    fun `a text that is not a colour goes back to the real colour when the field loses the focus`() = runComposeUiTest {
        openColorPopover(stageTheme = null)
        for (typed in listOf("#12", "")) {
            hexField.performClick()
            hexField.performTextReplacement(typed)
            hexField.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(typed, hexText(), "the text stays while the author is in the field")
            hexField.performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
            assertEquals("#112233", hexText())
        }
        assertEquals("accent", text().color)
        assertFalse(store.canUndo)
    }

    @Test
    fun `the picker starts from the colour of the theme on stage`() = runComposeUiTest {
        openColorPopover(stageTheme = "light")
        assertEquals("#445566", hexText())
    }

    @Test
    fun `the text toolbar reads the type of the theme on stage`() {
        assertEquals(listOf(77.0), toolbarValuesFor(store.document, text(), 0, 5, themeName = "light").sizes)
    }
}
