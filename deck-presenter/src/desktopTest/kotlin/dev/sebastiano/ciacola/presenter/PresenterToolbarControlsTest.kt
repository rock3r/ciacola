package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Presenter toolbar is stock Jewel (#152): Blackout is a toolbar toggle with its state in the
 * semantics, Displays is a toolbar button with a chevron icon, and the keyboard activates both.
 */
@OptIn(ExperimentalTestApi::class)
class PresenterToolbarControlsTest {

    @Test
    fun blackoutIsAJewelToggleAndDisplaysAJewelButton() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var blackout by mutableStateOf(false)
            var displays = 0
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Row {
                        PresenterToolbarToggle(
                            label = "Blackout",
                            tooltip = "Blackout audience stage",
                            testTag = "blackout",
                            active = blackout,
                            onToggle = { blackout = !blackout },
                        )
                        PresenterToolbarButton(
                            label = "Displays",
                            tooltip = "Choose audience display",
                            testTag = "displays",
                            trailingIcon = AllIconsKeys.General.ChevronDown,
                            onClick = { displays++ },
                        )
                    }
                }
            }
            val toggle = onNodeWithTag("blackout")
            fun config() = toggle.fetchSemanticsNode().config
            assertEquals(Role.Checkbox, config().getOrNull(SemanticsProperties.Role))
            assertEquals("Blackout audience stage", config()[SemanticsProperties.ContentDescription].single())
            assertEquals(ToggleableState.Off, config()[SemanticsProperties.ToggleableState])
            // The state is not a custom string any more: Jewel's toggle state says it.
            assertNull(config().getOrNull(SemanticsProperties.StateDescription))

            toggle.requestFocus()
            toggle.performKeyInput { pressKey(Key.Spacebar) }
            waitForIdle()
            assertEquals(true, blackout, "dark=$dark")
            assertEquals(ToggleableState.On, config()[SemanticsProperties.ToggleableState])

            val button = onNodeWithTag("displays")
            assertEquals(Role.Button, button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
            button.requestFocus()
            button.performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(1, displays)
        }
    }
}
