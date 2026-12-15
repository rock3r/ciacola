@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A toolbar of buttons over a stage that plays with `Space` and steps slides with `Space` and
 * `Enter` (Review mode): with [keepsActivationKeys], those keys activate the focused toggle instead.
 */
@OptIn(ExperimentalTestApi::class)
class KeepsActivationKeysTest {

    private class Counts {
        var toggled by mutableStateOf(false)
        var played = 0
        var stepped = 0
    }

    private fun ComposeUiTest.show(counts: Counts, keeps: Boolean) {
        setContent {
            StudioShortcutRoot(rememberStudioShortcutHost()) {
                Box(
                    Modifier
                        .size(200.dp)
                        .shortcut(StudioActions.PlayPause) { counts.played++ }
                        .shortcut(StudioActions.Continue) { counts.stepped++ },
                ) {
                    Box(if (keeps) Modifier.keepsActivationKeys() else Modifier) {
                        Box(
                            Modifier
                                .size(24.dp)
                                .toggleable(value = counts.toggled, role = Role.Checkbox) { counts.toggled = it }
                                .testTag("toggle"),
                        )
                    }
                }
            }
        }
        onNodeWithTag("toggle").requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag("toggle").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun spaceAndEnterActivateTheFocusedToggle() = runComposeUiTest {
        val counts = Counts()
        show(counts, keeps = true)
        press(Key.Spacebar)
        assertEquals(true, counts.toggled, "Space flips the focused toggle")
        press(Key.Enter)
        assertEquals(false, counts.toggled, "Enter flips it back")
        assertEquals(0, counts.played, "Space does not play")
        assertEquals(0, counts.stepped, "Space and Enter do not step the slide")
    }

    @Test
    fun withoutItTheStageTakesTheKeys() = runComposeUiTest {
        val counts = Counts()
        show(counts, keeps = false)
        press(Key.Spacebar)
        press(Key.Enter)
        assertEquals(false, counts.toggled, "the window's bindings take Space and Enter first")
        assertEquals(true, counts.played + counts.stepped > 0, "Play or the slide step ran")
    }
}
