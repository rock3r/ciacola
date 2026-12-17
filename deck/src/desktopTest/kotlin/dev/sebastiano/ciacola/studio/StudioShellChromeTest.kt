package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * The shell chrome on stock Jewel controls (#152) and the one Issues entry (#190): the inspector and
 * bottom-dock tabs are Jewel `TabStrip`s, the mode switch is a Jewel `SegmentedControl`, and the
 * Insights options open from the Issues entry.
 */
@OptIn(ExperimentalTestApi::class)
class StudioShellChromeTest {

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun inspectorTabsAreOneTabStopAndTheArrowsMoveTheSelection() = runComposeUiTest {
        var tab by mutableStateOf(StudioInspectorTab.Design)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 80.dp)) {
                    StudioInspectorTabRow(activeTab = tab, onSelectTab = { tab = it })
                }
            }
        }
        val strip = onNodeWithTag("ciacola-studio-tab-row")
        strip.requestFocus()
        waitForIdle()
        strip.assertIsFocused()
        onNodeWithTag("ciacola-studio-tab-design").assertIsSelected()
        onNodeWithTag("ciacola-studio-tab-animate").assertIsNotSelected()
        assertEquals("Design, 1 of 2", strip.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))

        strip.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, tab)
        onNodeWithTag("ciacola-studio-tab-animate").assertIsSelected()
        // The focus stays on the strip: the arrows move the selection, not the Tab stop.
        strip.assertIsFocused()

        strip.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals(StudioInspectorTab.Design, tab)

        // A click selects too, and the legacy automation tags still reach the tabs.
        onNodeWithTag("ciacola-studio-tab-motion").performClick()
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, tab)

        // What a screen reader reads: the tab's label as its name, the selection as its state.
        for (label in listOf("Design", "Animate")) {
            val node = onNode(hasText(label) and hasRole(Role.Tab)).fetchSemanticsNode()
            val name = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty() +
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
            assertEquals(label, name, "the tab's name must not carry its state")
            assertEquals(label == "Animate", node.config.getOrNull(SemanticsProperties.Selected))
        }
    }

    @Test
    fun bottomDockTabsAreOneTabStopAndTheArrowsSwitchBetweenTimelineAndIssues() = runComposeUiTest {
        var issues by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(400.dp, 40.dp)) {
                    StudioBottomDockTabStrip(
                        issuesActive = issues,
                        errorCount = 0,
                        warningCount = 0,
                        onSelectTimeline = { issues = false },
                        onSelectIssues = { issues = true },
                    )
                }
            }
        }
        val strip = onNodeWithTag("ciacola-bottom-dock-tabs")
        strip.requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-bottom-dock-tab-timeline").assertIsSelected()
        strip.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertTrue(issues)
        onNodeWithTag("ciacola-bottom-dock-tab-issues").assertIsSelected()
        strip.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertFalse(issues)
        onNode(hasText("Issues") and hasRole(Role.Tab)).assertIsNotSelected()
    }

    /** The dock tabs share the dock header with the transport controls, so they take only their own width. */
    @Test
    fun bottomDockTabsLeaveTheRestOfTheHeaderRowToTheTransport() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Row(Modifier.size(900.dp, 40.dp)) {
                    StudioBottomDockTabStrip(
                        issuesActive = false,
                        errorCount = 0,
                        warningCount = 0,
                        onSelectTimeline = {},
                        onSelectIssues = {},
                    )
                    Box(Modifier.weight(1f).height(20.dp).testTag("transport"))
                }
            }
        }
        val tabs = onNodeWithTag("ciacola-bottom-dock-tabs").getBoundsInRoot()
        val transport = onNodeWithTag("transport").getBoundsInRoot()
        assertTrue(tabs.right - tabs.left < 300.dp, "the dock tabs wrap their content (${tabs.right - tabs.left})")
        assertTrue(transport.right - transport.left > 500.dp, "the transport keeps the rest of the row")
    }

    @Test
    fun modeSwitchIsOneTabStopAndTheArrowsChangeTheMode() = runComposeUiTest {
        var mode by mutableStateOf(StudioMode.Edit)
        val before = FocusRequester()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Row(Modifier.size(400.dp, 40.dp)) {
                    Box(Modifier.size(10.dp).focusRequester(before).focusable())
                    StudioModeSegmentedControl(mode = mode, onSelectMode = { mode = it })
                }
            }
        }
        runOnIdle { before.requestFocus() }
        waitForIdle()
        // One Tab press reaches the whole control.
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        val control = onRoot()
        onNodeWithTag("ciacola-app-bar-mode-edit").assertIsSelected()
        onNodeWithTag("ciacola-app-bar-mode-review").assertIsNotSelected()
        control.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(StudioMode.Review, mode)
        control.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals(StudioMode.Edit, mode)
        onNodeWithTag("ciacola-app-bar-mode-present").performClick()
        waitForIdle()
        assertEquals(StudioMode.Present, mode)
        for (entry in StudioMode.entries) {
            val node = onNode(hasText(entry.label) and hasRole(Role.RadioButton)).fetchSemanticsNode()
            assertEquals(listOf(entry.label), node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription), "a mode's name is its label, with no state in it")
            // Unselected modes stay enabled: they never look or read as disabled.
            assertFalse(node.config.contains(SemanticsProperties.Disabled))
        }
    }

    /**
     * In the Studio window, `←` / `→` also step the playhead. A focused strip or mode control keeps
     * them ([keepsPlayheadArrows]), so the arrows move the selection and never step the playhead.
     */
    @Test
    fun theStripsAndTheModeSwitchKeepTheArrowsFromTheWindowPlayheadBinding() = runComposeUiTest {
        var tab by mutableStateOf(StudioInspectorTab.Design)
        var issues by mutableStateOf(false)
        var mode by mutableStateOf(StudioMode.Edit)
        var playheadSteps = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(
                    Modifier.size(600.dp, 200.dp)
                        .shortcutTestHost()
                        .shortcut(StudioActions.PlayheadNextStep) { playheadSteps++ }
                        .shortcut(StudioActions.PlayheadPreviousStep) { playheadSteps++ },
                ) {
                    StudioInspectorTabRow(activeTab = tab, onSelectTab = { tab = it })
                    StudioBottomDockTabStrip(
                        issuesActive = issues,
                        errorCount = 0,
                        warningCount = 0,
                        onSelectTimeline = { issues = false },
                        onSelectIssues = { issues = true },
                    )
                    StudioModeSegmentedControl(mode = mode, onSelectMode = { mode = it })
                }
            }
        }
        onNodeWithTag("ciacola-studio-tab-row").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-studio-tab-row").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, tab)

        onNodeWithTag("ciacola-bottom-dock-tabs").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-bottom-dock-tabs").performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertTrue(issues)

        // One Tab from the dock strip reaches the mode switch: the arrows change the mode there too.
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(StudioMode.Review, mode)
        assertEquals(0, playheadSteps, "a focused strip or mode switch keeps the arrows from the playhead")
    }

    @Test
    fun badgeCopyIsPlainBeforeAndAfterTheFirstCheck() {
        assertEquals("Issues", ISSUES_BADGE_LABEL)
        val unchecked = issuesBadgeCopy(0, 0, null, audited = false, copyInsightsError = null, open = false)
        assertEquals("Check Deck", unchecked.tooltipTitle)
        assertFalse("click Check deck" in unchecked.tooltipDetail, unchecked.tooltipDetail)
        assertTrue(unchecked.accessibleName.startsWith("Issues"))

        val checked = issuesBadgeCopy(1, 2, 3, audited = true, copyInsightsError = null, open = false)
        assertEquals("Show Issues", checked.tooltipTitle)
        assertEquals("1 error, 2 warnings, 3 insights", checked.tooltipDetail)
        assertEquals("Hide Issues", issuesBadgeCopy(0, 0, null, true, null, open = true).tooltipTitle)
        assertEquals("0 errors, 0 warnings", issuesBadgeCopy(0, 0, null, true, null, open = true).tooltipDetail)
        val failed = issuesBadgeCopy(0, 1, 4, audited = true, copyInsightsError = "HTTP 401", open = false)
        assertTrue(failed.tooltipDetail.endsWith("Copy check failed: HTTP 401"), failed.tooltipDetail)
    }

    @Test
    fun theFirstClickOnAnUncheckedDeckChecksItAndOpensIssues() {
        var checks = 0
        var shown = 0
        var toggles = 0
        val actions = StudioAppBarActions(
            onSelectMode = {}, onUndo = {}, onRedo = {}, onToggleTheme = {},
            onToggleIssues = { toggles++ }, onToggleTimeline = {}, onTogglePresenter = {},
            onCheckDeckInsights = { checks++ },
            onShowInsightsInIssues = { shown++ },
        )
        val unchecked = model(audited = false, issuesOpen = false)
        issuesBadgeClick(unchecked, actions)
        assertEquals(1 to 1, checks to shown)
        assertEquals(0, toggles)

        // With the dock already open, the click only checks.
        issuesBadgeClick(unchecked.copy(issuesOpen = true), actions)
        assertEquals(2 to 1, checks to shown)

        // After a check, the badge shows or hides the dock, as F8 does.
        issuesBadgeClick(model(audited = true, issuesOpen = false), actions)
        assertEquals(2 to 1, checks to shown)
        assertEquals(1, toggles)
    }

    @Test
    fun theInsightsOptionsOpenFromTheIssuesEntryWithEveryControl() = runComposeUiTest {
        var level by mutableStateOf(InsightsLevel.Structure)
        var checks = 0
        var settings = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_400.dp, 500.dp)) {
                    StudioAppBar(
                        model = model(audited = true, issuesOpen = false).copy(insightsLevel = level),
                        actions = StudioAppBarActions(
                            onSelectMode = {}, onUndo = {}, onRedo = {}, onToggleTheme = {},
                            onToggleIssues = {}, onToggleTimeline = {}, onTogglePresenter = {},
                            onSelectInsightsLevel = { level = it },
                            onCheckDeckInsights = { checks++ },
                            onOpenInsightsSettings = { settings++ },
                        ),
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        // No separate Hector button: the options hang off the Issues entry.
        assertTrue(onAllNodesWithTagCount("ciacola-app-bar-hector") == 0)
        val entry = onNodeWithTag("ciacola-app-bar-issues-entry").fetchSemanticsNode().boundsInRoot
        val menu = onNodeWithTag("ciacola-app-bar-insights-menu")
        assertTrue(entry.contains(menu.fetchSemanticsNode().boundsInRoot.center), "the options button is part of the Issues entry")

        menu.performClick()
        waitForIdle()
        onNodeWithTag("ciacola-hector-popup").assertExistsCompat()
        onNodeWithTag("ciacola-hector-level-control").assertExistsCompat()
        onNodeWithTag("ciacola-hector-level-all", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(InsightsLevel.All, level)
        onNodeWithTag("ciacola-hector-check-deck").assertExistsCompat()
        onNodeWithTag("ciacola-hector-configure").performClick()
        waitForIdle()
        assertEquals(1, settings)
        // The popup no longer repeats the level icon in its header.
        assertNull(runCatching { onNodeWithTag("ciacola-hector-popup-icon").fetchSemanticsNode() }.getOrNull())
        assertEquals(0, checks)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    private fun SemanticsNodeInteraction.assertExistsCompat() {
        fetchSemanticsNode()
    }

    private fun model(audited: Boolean, issuesOpen: Boolean) = StudioAppBarModel(
        breadcrumb = "Slide 1 of 3",
        mode = StudioMode.Edit,
        canUndo = false,
        canRedo = false,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = issuesOpen,
        timelineOpen = false,
        presenterOpen = false,
        errorCount = 1,
        warningCount = 2,
        issuesAudited = audited,
    )
}
