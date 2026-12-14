package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The floating Review HUD uses stock Jewel toolbar toggles for Inspect and Timeline (#152): the
 * state is in the semantics, no `●` glyph says it (#201), and Space toggles a focused control.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewHudToolbarControlsTest {

    private fun ComposeUiTest.toggleState(tag: String): ToggleableState? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)

    private fun ComposeUiTest.role(tag: String): Role? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role)

    @Test
    fun inspectAndTimelineAreJewelTogglesThatSpaceFlips() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var inspect by mutableStateOf(false)
            var timeline by mutableStateOf(false)
            var panelOpened = 0
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(900.dp, 200.dp)) {
                        ReviewHudToolbar(
                            inspectActive = inspect,
                            inspectPinned = inspect,
                            timelineDocked = timeline,
                            queuedCount = 0,
                            applyingCount = 1,
                            appliedCount = 2,
                            onToggleInspectMode = { inspect = !inspect },
                            onToggleTimeline = { timeline = !timeline },
                            onOpenReviewPanel = { panelOpened++ },
                            onFlushQueued = {},
                        )
                    }
                }
            }
            waitForIdle()
            assertTrue(onAllNodesWithText("●", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertEquals(Role.Checkbox, role("ciacola-hud-toggle-inspect"), "dark=$dark")
            assertEquals(Role.Checkbox, role("ciacola-hud-toggle-timeline"), "dark=$dark")
            assertEquals(ToggleableState.Off, toggleState("ciacola-hud-toggle-inspect"))
            assertEquals(ToggleableState.Off, toggleState("ciacola-hud-toggle-timeline"))

            onNodeWithTag("ciacola-hud-toggle-timeline").requestFocus()
            onNodeWithTag("ciacola-hud-toggle-timeline").performKeyInput { pressKey(Key.Spacebar) }
            waitForIdle()
            assertTrue(timeline)
            assertEquals(ToggleableState.On, toggleState("ciacola-hud-toggle-timeline"))

            onNodeWithTag("ciacola-hud-toggle-inspect").requestFocus()
            onNodeWithTag("ciacola-hud-toggle-inspect").performKeyInput { pressKey(Key.Spacebar) }
            waitForIdle()
            assertTrue(inspect)
            assertEquals(ToggleableState.On, toggleState("ciacola-hud-toggle-inspect"))

            // A status opens the Review panel from a stock Jewel button, with a readable name.
            assertEquals(Role.Button, role("ciacola-hud-applied-badge"))
            assertEquals(
                "2 applied",
                onNodeWithTag("ciacola-hud-applied-badge").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
            onNodeWithTag("ciacola-hud-applying-badge").requestFocus()
            onNodeWithTag("ciacola-hud-applying-badge").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(1, panelOpened)
        }
    }

    @Test
    fun theReviewModeHudTogglesInspectAndOpensThePanelFromTheKeyboard() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var inspect by mutableStateOf(true)
            var panelOpened = 0
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(900.dp, 200.dp)) {
                        StudioReviewModeHud(
                            inspectOn = inspect,
                            slideHasComments = false,
                            onHudBoundsChanged = {},
                            onToggleInspect = { inspect = !inspect },
                            onOpenReviewPanel = { panelOpened++ },
                        )
                    }
                }
            }
            val toggle = "ciacola-review-mode-inspect"
            assertEquals(Role.Checkbox, role(toggle))
            assertEquals("Inspect", onNodeWithTag(toggle).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
            assertEquals(ToggleableState.On, toggleState(toggle))
            onNodeWithTag(toggle).requestFocus()
            onNodeWithTag(toggle).performKeyInput { pressKey(Key.Spacebar) }
            waitForIdle()
            assertEquals(ToggleableState.Off, toggleState(toggle), "Space turns Inspect off, dark=$dark")
            onNodeWithTag(toggle).performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(ToggleableState.On, toggleState(toggle), "Enter turns Inspect on, dark=$dark")
            assertTrue(onAllNodesWithText("●", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            val open = "ciacola-review-mode-open-panel"
            onNodeWithTag(open).requestFocus()
            onNodeWithTag(open).performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            assertEquals(1, panelOpened, "Enter on Open panel opens the Review panel, dark=$dark")
        }
    }
}
