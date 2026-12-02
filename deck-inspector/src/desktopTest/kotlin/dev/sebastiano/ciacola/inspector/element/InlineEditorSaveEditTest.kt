package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The stage's inline text editor is drawn inside the window's content, under its shortcut root, so
 * `⌘⏎` / `Ctrl+Enter` must commit the edit there instead of reaching the window's clicker toggle.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
class InlineEditorSaveEditTest {
    @Test
    fun primaryEnterCommitsTheInlineEditInsteadOfTogglingPresent() = runComposeUiTest {
        val c = DocumentElementInspectorController(DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded))
        runOnIdle {
            c.selectLocation("s1", 0)
            c.selectNode("a")
            c.startInlineTextEdit("a")
        }
        var clickerStarts = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(
                    Modifier
                        .keymapTestRoot()
                        .size(1000.dp, 700.dp)
                        .shortcut(StudioActions.ClickerStart, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                            clickerStarts++
                        }
                        .focusable(),
                ) {
                    DocumentInlineTextEditorPopover(
                        controller = c,
                        editingNodeId = "a",
                        displayName = "a",
                        targetRectPx = Rect(40f, 40f, 280f, 104f),
                        siblingTextRectsPx = emptyList(),
                        overlaySizePx = IntSize(1000, 700),
                    )
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-inline-text-field", useUnmergedTree = true)
        field.requestFocus()
        waitForIdle()

        field.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()

        assertEquals(0, clickerStarts, "the window's clicker toggle must not see the editor's ⌘⏎")
        assertNull(c.inlineEditingNodeId, "⌘⏎ commits and closes the inline editor")
    }
}
