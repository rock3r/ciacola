package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import org.jetbrains.jewel.ui.component.Tooltip
import kotlin.test.assertTrue

/** A tooltip placed with [TooltipAboveComponent] never covers what sits right below it (#199). */
@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class)
class TooltipAboveTest {

    @Test
    fun `an above tooltip ends above the top of its component`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(600.dp, 400.dp)) {
                    Box(Modifier.offset(200.dp, 200.dp)) {
                        Tooltip(
                            tooltip = { ShortcutTooltipContent("Keynote Pop overshoot", shortcut = null) },
                            tooltipPlacement = TooltipAboveComponent,
                        ) {
                            Box(Modifier.size(120.dp, 28.dp).testTag("target"))
                        }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("target").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()

        val target = onNodeWithTag("target").getBoundsInRoot()
        val tooltip = onNodeWithTag("ciacola-tooltip-description", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(tooltip.bottom <= target.top, "tooltip $tooltip must end above the component $target")
    }
}
