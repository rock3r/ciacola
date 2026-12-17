package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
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
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The floating Review HUD uses stock Jewel toolbar toggles for Inspect and Timeline (#152): the
 * state is in the semantics, no `●` glyph says it (#201), and Space toggles the highlighted control.
 * Each HUD is one Tab stop (#240): the group takes the keyboard and the arrows pick the control.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewHudToolbarControlsTest {

    /** The HUD in a Studio theme, under a shortcut host so the group can claim its keys. */
    @Composable
    private fun Hosted(dark: Boolean, content: @Composable BoxScope.() -> Unit) {
        Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(900.dp, 200.dp), content = content)
            }
        }
    }

    private fun ComposeUiTest.toggleState(tag: String): ToggleableState? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)

    private fun ComposeUiTest.role(tag: String): Role? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role)

    private fun ComposeUiTest.state(group: String): String? =
        onNodeWithTag(group).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.press(group: String, key: Key) {
        onNodeWithTag(group).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun inspectAndTimelineAreJewelTogglesThatSpaceFlips() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var inspect by mutableStateOf(false)
            var timeline by mutableStateOf(false)
            var panelOpened = 0
            setContent {
                Hosted(dark) {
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
            waitForIdle()
            assertTrue(onAllNodesWithText("●", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertEquals(Role.Checkbox, role("ciacola-hud-toggle-inspect"), "dark=$dark")
            assertEquals(Role.Checkbox, role("ciacola-hud-toggle-timeline"), "dark=$dark")
            assertEquals(ToggleableState.Off, toggleState("ciacola-hud-toggle-inspect"))
            assertEquals(ToggleableState.Off, toggleState("ciacola-hud-toggle-timeline"))

            val hud = "ciacola-hud-toolbar"
            onNodeWithTag(hud).requestFocus()
            waitForIdle()
            assertEquals("Inspect, 1 of 4", state(hud), "dark=$dark")
            press(hud, Key.DirectionRight)
            press(hud, Key.DirectionRight)
            assertEquals("Timeline, 3 of 4", state(hud))
            press(hud, Key.Spacebar)
            assertTrue(timeline)
            assertEquals(ToggleableState.On, toggleState("ciacola-hud-toggle-timeline"))

            press(hud, Key.MoveHome)
            press(hud, Key.Spacebar)
            assertTrue(inspect)
            assertEquals(ToggleableState.On, toggleState("ciacola-hud-toggle-inspect"))

            // A status opens the Review panel from a stock Jewel button, with a readable name.
            assertEquals(Role.Button, role("ciacola-hud-applied-badge"))
            assertEquals(
                "2 applied",
                onNodeWithTag("ciacola-hud-applied-badge").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
            press(hud, Key.DirectionRight)
            assertEquals("Comments with the agent, 2 of 4", state(hud))
            press(hud, Key.Enter)
            assertEquals(1, panelOpened)
        }
    }

    @Test
    fun theReviewModeHudTogglesInspectAndOpensThePanelFromTheKeyboard() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var inspect by mutableStateOf(true)
            var panelOpened = 0
            setContent {
                Hosted(dark) {
                    StudioReviewModeHud(
                        inspectOn = inspect,
                        slideHasComments = false,
                        onHudBoundsChanged = {},
                        onToggleInspect = { inspect = !inspect },
                        onOpenReviewPanel = { panelOpened++ },
                    )
                }
            }
            val hud = "ciacola-review-mode-hud"
            val toggle = "ciacola-review-mode-inspect"
            assertEquals(Role.Checkbox, role(toggle))
            assertEquals("Inspect", onNodeWithTag(toggle).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
            assertEquals(ToggleableState.On, toggleState(toggle))
            onNodeWithTag(hud).requestFocus()
            waitForIdle()
            assertEquals("Inspect, 1 of 2", state(hud))
            press(hud, Key.Spacebar)
            assertEquals(ToggleableState.Off, toggleState(toggle), "Space turns Inspect off, dark=$dark")
            press(hud, Key.Enter)
            assertEquals(ToggleableState.On, toggleState(toggle), "Enter turns Inspect on, dark=$dark")
            assertTrue(onAllNodesWithText("●", substring = true, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

            press(hud, Key.DirectionRight)
            assertEquals("Open panel, 2 of 2", state(hud))
            press(hud, Key.Enter)
            assertEquals(1, panelOpened, "Enter on Open panel opens the Review panel, dark=$dark")
        }
    }
}
