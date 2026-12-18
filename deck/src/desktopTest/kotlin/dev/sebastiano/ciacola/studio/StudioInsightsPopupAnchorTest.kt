package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * A deck check that finishes in the background changes the Issues entry: its label, its width and,
 * short of room, which of its two forms the App Bar places. The Insights options popup must not close,
 * open again or move under the user when that happens.
 */
@OptIn(ExperimentalTestApi::class)
class StudioInsightsPopupAnchorTest {

    private val unchecked = StudioAppBarModel(
        breadcrumb = "Slide 1 of 5 · “A scene begins with one detail”",
        mode = StudioMode.Edit,
        canUndo = true,
        canRedo = true,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
        issuesAudited = false,
        insightsLevel = InsightsLevel.All,
    )
    private val clean = unchecked.copy(issuesAudited = true)
    private val withIssues = unchecked.copy(issuesAudited = true, errorCount = 3, warningCount = 12, insightCount = 7)

    private fun ComposeUiTest.showAppBar(model: () -> StudioAppBarModel, widthDp: () -> Int) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(widthDp().dp).height(60.dp)) {
                    StudioAppBar(
                        model = model(),
                        actions = StudioAppBarActions(
                            {}, {}, {}, {}, {}, {}, {},
                            onToggleOverview = {},
                            onOpenQuickJump = {},
                            onCheckDeckInsights = {},
                            onSelectInsightsLevel = {},
                        ),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).getBoundsInRoot()

    private fun ComposeUiTest.popupCount(): Int = onAllNodesWithTag("ciacola-hector-popup").fetchSemanticsNodes().size

    @Test fun `a finished check neither recreates nor moves the open Insights popup`() =
        runDesktopComposeUiTest(width = 1_600, height = 600) {
            var width by mutableIntStateOf(1_400)
            var model by mutableStateOf(unchecked)
            showAppBar({ model }, { width })
            var sawChevronMove = false
            var sawFormChange = false
            for (w in 1_400 downTo 700 step 10) {
                for (result in listOf(clean, withIssues)) {
                    width = w
                    model = unchecked
                    waitForIdle()
                    val formBefore = onAllNodesWithTag("ciacola-app-bar-issues-unchecked", useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                    val chevronBefore = bounds("ciacola-app-bar-insights-menu")
                    onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
                    waitForIdle()
                    assertEquals(1, popupCount(), "at $w dp the popup opens")
                    val popup = onNodeWithTag("ciacola-hector-popup")
                    popup.assertIsFocused()
                    val id = popup.fetchSemanticsNode().id
                    val popupBefore = popup.getBoundsInRoot()

                    // The check finishes while the popup is open.
                    model = result
                    waitForIdle()

                    val chevronAfter = bounds("ciacola-app-bar-insights-menu")
                    val formAfter = onAllNodesWithTag("ciacola-app-bar-issues-${if (result == clean) "clean" else "errors"}", useUnmergedTree = true)
                        .fetchSemanticsNodes().isNotEmpty()
                    if (abs((chevronAfter.left - chevronBefore.left).value) > 0.5f) sawChevronMove = true
                    if (formBefore != formAfter) sawFormChange = true

                    assertEquals(1, popupCount(), "at $w dp the popup is still open after the check")
                    val after = onNodeWithTag("ciacola-hector-popup")
                    assertEquals(id, after.fetchSemanticsNode().id, "at $w dp the popup was closed and opened again")
                    assertEquals(popupBefore, after.getBoundsInRoot(), "at $w dp the popup moved after the check")
                    after.assertIsFocused()

                    after.performKeyInput { pressKey(Key.Escape) }
                    waitForIdle()
                    assertEquals(0, popupCount(), "at $w dp Esc closes the popup")
                }
            }
            assertTrue(sawChevronMove, "the sweep covers a check that moves the chevron")
            assertTrue(sawFormChange, "the sweep covers a check that changes which form of the entry shows")
        }

    @Test fun `the open Insights popup follows the chevron when the window is resized`() =
        runDesktopComposeUiTest(width = 1_600, height = 600) {
            var width by mutableIntStateOf(1_400)
            showAppBar({ withIssues }, { width })
            onNodeWithTag("ciacola-app-bar-insights-menu").performClick()
            waitForIdle()
            for (w in listOf(1_200, 1_000, 900)) {
                width = w
                waitForIdle()
                val chevron = bounds("ciacola-app-bar-insights-menu")
                val popup = bounds("ciacola-hector-popup")
                assertEquals(chevron.right.value, popup.right.value, 1f, "at $w dp the popup's right edge lines up with the chevron")
            }
        }
}
