package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The stage context menu is composed inside the slide, where Storyboard sets [LocalDensity] to the
 * scene density (2x). On a 1x screen the menu was drawn twice too large. These tests stand in for
 * that screen by giving the "window" a density of 1 and the "scene" a density of 2.
 */
@OptIn(ExperimentalTestApi::class)
class StageContextMenuDensityTest {

    @Test
    fun stageMenuUsesTheWindowDensityNotTheSceneDensity() {
        val onPlainWindow = menuItemHeightPx(windowDensity = Density(1f), sceneDensity = null, provideHost = true)
        val onStage = menuItemHeightPx(windowDensity = Density(1f), sceneDensity = Density(2f), provideHost = true)

        assertEquals(onPlainWindow, onStage, "The stage menu must match a menu opened on the window itself")
    }

    @Test
    fun withoutAHostWindowDensityTheMenuKeepsTheLocalDensity() {
        // Headless tests and other hosts that are not a CiacolaJewelWindow keep the old behaviour.
        val atOne = menuItemHeightPx(windowDensity = Density(1f), sceneDensity = null, provideHost = false)
        val atTwo = menuItemHeightPx(windowDensity = Density(1f), sceneDensity = Density(2f), provideHost = false)

        assertTrue(atTwo > atOne * 1.5f, "Expected the scene density to apply, got $atOne px and $atTwo px")
    }

    @Test
    fun theMenuFollowsTheWindowWhenItMovesToAScreenWithAnotherScale() {
        val onRetina = menuItemHeightPx(windowDensity = Density(2f), sceneDensity = Density(2f), provideHost = true)
        val onOneX = menuItemHeightPx(windowDensity = Density(1f), sceneDensity = Density(2f), provideHost = true)

        assertTrue(onRetina > onOneX * 1.5f, "Expected the window density to apply, got $onRetina px and $onOneX px")
    }

    private fun menuItemHeightPx(windowDensity: Density, sceneDensity: Density?, provideHost: Boolean): Int {
        var height = -1
        runComposeUiTest {
            val state = ContextMenuState()
            state.status = ContextMenuState.Status.Open(Rect(Offset(10f, 10f), 0f))

            setContent {
                CompositionLocalProvider(LocalDensity provides windowDensity) {
                    CiacolaJewelTheme(isDark = false) {
                        val hostDensity = if (provideHost) LocalDensity.current else null
                        CompositionLocalProvider(
                            LocalHostWindowDensity provides hostDensity,
                            LocalDensity provides (sceneDensity ?: LocalDensity.current),
                        ) {
                            CiacolaContextMenuArea(
                                entries = {
                                    listOf(CiacolaContextMenuEntry.Action("Copy", testTag = "copy-item") {})
                                },
                                state = state,
                            ) {
                                Box(Modifier.size(240.dp, 120.dp))
                            }
                        }
                    }
                }
            }
            waitForIdle()
            height = onNodeWithTag("copy-item", useUnmergedTree = true).fetchSemanticsNode().size.height
        }
        assertTrue(height > 0, "The menu item was not laid out")
        return height
    }
}
