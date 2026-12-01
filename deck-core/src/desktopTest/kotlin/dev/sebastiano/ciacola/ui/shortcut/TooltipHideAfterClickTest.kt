package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** A click hides the tooltip until the pointer leaves the control and comes back (#199). */
@OptIn(ExperimentalTestApi::class)
class TooltipHideAfterClickTest {

    private fun ComposeUiTest.tooltipShown(): Boolean {
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        return onAllNodesWithTag("ciacola-tooltip-description", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun `clicking hides the tooltip and leaving and re-entering shows it again`() = runComposeUiTest {
        var clicks = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(600.dp, 400.dp)) {
                    Box(Modifier.offset(200.dp, 200.dp)) {
                        ShortcutTooltip("Animate: entrances, builds and loops", shortcut = null, hideAfterClick = true) {
                            Box(Modifier.size(120.dp, 28.dp).clickable { clicks++ }.testTag("target"))
                        }
                    }
                }
            }
        }
        waitForIdle()
        val target = onNodeWithTag("target")
        target.performMouseInput { moveTo(center) }
        assertEquals(true, tooltipShown(), "hovering shows the tooltip")

        // Jewel hides on press, but the next move inside the control would show it again.
        target.performMouseInput { click(center) }
        target.performMouseInput { moveTo(center + Offset(3f, 1f)) }
        assertEquals(false, tooltipShown(), "a click hides it while the pointer stays on the control")
        assertEquals(1, clicks)

        target.performMouseInput { moveTo(center + Offset(0f, 300f)) }
        mainClock.advanceTimeBy(1_000)
        target.performMouseInput { moveTo(center) }
        assertEquals(true, tooltipShown(), "leaving and coming back shows it again")

        target.performMouseInput { click(center) }
        waitForIdle()
        assertEquals(2, clicks, "the control still takes clicks")
    }
}
