package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A field that leaves itself on `Esc` calls `clearFocus()`. In a settings dialog the dialog then keeps
 * the keyboard, so the next `Esc` or the dialog's toggle key closes it (#193 review).
 */
@OptIn(ExperimentalTestApi::class)
class StudioSettingsDialogFieldEscTest {

    private val input = "ciacola-scrub-input-dialog-number"

    private fun ComposeUiTest.showDialog(open: () -> Boolean, onClose: () -> Unit, value: () -> Int, onValue: (Int) -> Unit) {
        setContent {
            CompositionLocalProvider(LocalStudioSettingsDialogsDrawInline provides true) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(800.dp, 600.dp)) {
                        if (open()) {
                            StudioSettingsDialog(
                                title = "Test",
                                subtitle = null,
                                size = DpSize(400.dp, 300.dp),
                                testTag = "dialog",
                                closeTestTag = "dialog-close",
                                onClose = onClose,
                                toggleAction = StudioActions.DeckTheme,
                            ) {
                                InspectorNumberField(
                                    value = value(),
                                    onValueChange = { v, _ -> onValue(v) },
                                    tag = "dialog-number",
                                    label = "Size",
                                )
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        mainClock.advanceTimeBy(300)
        waitForIdle()
    }

    private fun ComposeUiTest.inputText(): String =
        onNode(hasTestTag(input), useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun ComposeUiTest.escInNumberFieldThenClose(closeKey: Key) {
        var open by mutableStateOf(true)
        var value by mutableIntStateOf(40)
        showDialog({ open }, { open = false }, { value }, { value = it })

        onNode(hasTestTag(input), useUnmergedTree = true).performClick()
        waitForIdle()
        onNode(hasTestTag(input), useUnmergedTree = true).performTextReplacement("77")
        waitForIdle()
        press(Key.Escape)
        assertEquals(40, value, "Esc reverts the number field, and nothing is committed")
        assertEquals("40", inputText().trim(), "the field shows the old value again")
        assertTrue(open, "the first Esc only leaves the field")

        press(closeKey)
        assertFalse(open, "the dialog keeps the keyboard, so the next key closes it")
    }

    @Test
    fun `Esc in a number field reverts it, and the next Esc closes the dialog`() = runComposeUiTest {
        escInNumberFieldThenClose(Key.Escape)
    }

    @Test
    fun `Esc in a number field reverts it, and the dialog's own key then closes the dialog`() = runComposeUiTest {
        escInNumberFieldThenClose(Key.F7)
    }
}
