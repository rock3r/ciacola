package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * The App Bar does not lay itself out again while one of its popups or menus is open. A deck check
 * that finishes in the background changes the Issues entry; with a popup open, the bar keeps its
 * forms, labels and `⋯` entries, so the popup stays where it opened, under its own control, with the
 * keyboard. When the popup closes, the bar shows the check's result at once.
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarLayoutHoldTest {

    private val now: Instant = Instant.parse("2026-12-04T10:00:00Z")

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
        agent = ReviewAgentSnapshot(status = ReviewAgentStatus.Listening(now), checkedAt = now),
    )
    private val clean = unchecked.copy(issuesAudited = true)
    private val withIssues = unchecked.copy(issuesAudited = true, errorCount = 3, warningCount = 12, insightCount = 7)

    /** An App Bar popup and the control that opens it. */
    private enum class BarPopup(val trigger: String, val popup: String) {
        Insights("ciacola-app-bar-insights-menu", "ciacola-hector-popup"),
        Insert("ciacola-app-bar-insert", "ciacola-app-bar-insert-menu"),
        Agent("ciacola-app-bar-agent", "ciacola-agent-status-menu"),
        More("ciacola-app-bar-overflow", "ciacola-app-bar-overflow-menu"),
    }

    /** Every control of the bar's right-hand group, so a test sees any of them move. */
    private val barControls = listOf(
        "ciacola-app-bar-save-state",
        "ciacola-app-bar-undo",
        "ciacola-app-bar-redo",
        "ciacola-app-bar-theme",
        "ciacola-app-bar-insert",
        "ciacola-app-bar-issues",
        "ciacola-app-bar-insights-menu",
        "ciacola-app-bar-agent",
        "ciacola-app-bar-timeline",
        "ciacola-app-bar-presenter",
        "ciacola-app-bar-inspector",
        "ciacola-app-bar-overflow",
    )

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
                            onInsertElement = {},
                            onInsertSlide = {},
                            agentActions = AgentStatusActions(onAskAgent = {}),
                        ),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        waitForIdle()
    }

    /** Where each control of the bar sits; a control in `⋯` is absent. */
    private fun ComposeUiTest.barLayout(): Map<String, DpRect> = barControls.mapNotNull { tag ->
        val nodes = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
        if (nodes.isEmpty()) null else tag to onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    }.toMap()

    /** The test tags of the open `⋯` menu's entries: what the menu lists. */
    private fun ComposeUiTest.overflowEntries(): List<String> = onAllNodesWithTag("ciacola-app-bar-overflow-menu")
        .fetchSemanticsNodes().flatMap { menu ->
            fun walk(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag)?.takeIf { it.startsWith("ciacola-overflow-") }) +
                    node.children.flatMap(::walk)
            walk(menu)
        }

    private fun ComposeUiTest.popupCount(popup: BarPopup): Int = onAllNodesWithTag(popup.popup).fetchSemanticsNodes().size

    /** The id of the focused node inside [popup] (or the popup itself), or `null` when focus is elsewhere. */
    private fun ComposeUiTest.focusInside(popup: BarPopup): Int? {
        val inside = hasTestTag(popup.popup) or hasAnyAncestor(hasTestTag(popup.popup))
        return onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
            .singleOrNull { node -> inside.matches(node) }?.id
    }

    @Test fun `no App Bar popup moves, closes or loses focus when a check finishes while it is open`() =
        runDesktopComposeUiTest(width = 1_600, height = 600) {
            var width by mutableIntStateOf(1_400)
            var model by mutableStateOf(unchecked)
            showAppBar({ model }, { width })
            val sawLayoutChange = mutableSetOf<BarPopup>()
            for (w in 1_400 downTo 700 step 20) {
                for (result in listOf(clean, withIssues)) {
                    width = w
                    // Where the bar puts everything once the check is done and no popup is open.
                    model = result
                    waitForIdle()
                    val expected = barLayout()
                    model = unchecked
                    waitForIdle()
                    val before = barLayout()
                    for (popup in BarPopup.entries) {
                        val trigger = before[popup.trigger] ?: continue // In `⋯` at this width.
                        val where = "${popup.name} at $w dp, ${if (result == clean) "clean" else "with issues"}"
                        onNodeWithTag(popup.trigger, useUnmergedTree = true).performClick()
                        waitForIdle()
                        assertEquals(1, popupCount(popup), "$where: the popup opens")
                        val node = onNodeWithTag(popup.popup)
                        val id = node.fetchSemanticsNode().id
                        val popupBefore = node.getBoundsInRoot()
                        if (popup != BarPopup.Insights) {
                            // A Jewel menu holds the keyboard itself and gives it to an item on the first arrow key.
                            node.performKeyInput { pressKey(Key.DirectionDown) }
                            waitForIdle()
                        }
                        val focusBefore = focusInside(popup)
                        assertNotNull(focusBefore, "$where: the open popup has the keyboard")
                        val entriesBefore = overflowEntries()

                        // The check finishes while the popup is open.
                        model = result
                        waitForIdle()

                        assertEquals(before, barLayout(), "$where: the bar laid itself out again under the open popup")
                        assertEquals(1, popupCount(popup), "$where: the popup is still open after the check")
                        val after = onNodeWithTag(popup.popup)
                        assertEquals(id, after.fetchSemanticsNode().id, "$where: the popup was closed and opened again")
                        val popupAfter = after.getBoundsInRoot()
                        assertEquals(popupBefore, popupAfter, "$where: the popup moved after the check")
                        assertEquals(trigger, onNodeWithTag(popup.trigger, useUnmergedTree = true).getBoundsInRoot(), "$where: the trigger moved")
                        if (popup == BarPopup.Insights) {
                            assertEquals(trigger.right.value, popupAfter.right.value, 1f, "$where: the popup lines up with the chevron")
                        }
                        assertEquals(focusBefore, focusInside(popup), "$where: the popup lost the keyboard")
                        assertEquals(entriesBefore, overflowEntries(), "$where: `⋯` changed its entries while open")

                        after.performKeyInput { pressKey(Key.Escape) }
                        waitForIdle()
                        assertEquals(0, popupCount(popup), "$where: Esc closes the popup")
                        // Closed, the bar shows the check's result.
                        val closed = barLayout()
                        assertEquals(expected, closed, "$where: the bar did not take the check's layout after the popup closed")
                        if (closed != before) sawLayoutChange += popup

                        model = unchecked
                        waitForIdle()
                        assertEquals(before, barLayout(), "$where: the bar did not go back to its unchecked layout")
                    }
                }
            }
            for (popup in listOf(BarPopup.Insights, BarPopup.Insert, BarPopup.Agent)) {
                assertTrue(popup in sawLayoutChange, "the sweep covers a check that would move the bar under the ${popup.name} popup")
            }
        }

    /** Fails when a bar control is outside the right-hand group or overlaps the mode switch. */
    private fun ComposeUiTest.assertBarInsideItsGroup(where: String) {
        val group = onNodeWithTag("ciacola-app-bar-right").getBoundsInRoot()
        val modes = onNodeWithTag("ciacola-app-bar-mode").getBoundsInRoot()
        for ((tag, bounds) in barLayout()) {
            assertTrue(bounds.left >= group.left - 0.5.dp && bounds.right <= group.right + 0.5.dp, "$where: $tag at $bounds is outside the right-hand group $group")
            assertTrue(bounds.left >= modes.right - 0.5.dp, "$where: $tag at $bounds overlaps the mode switch $modes")
        }
    }

    @Test fun `a save state change while a popup is open shows at once and moves nothing`() =
        runDesktopComposeUiTest(width = 2_200, height = 600) {
            var width by mutableIntStateOf(2_000)
            var model by mutableStateOf(withIssues)
            showAppBar({ model }, { width })
            val warnings = StudioSaveState.entries - StudioSaveState.Saved
            val opened = mutableSetOf<BarPopup>()
            var sawLabel = false
            for (w in 2_000 downTo 700 step 20) {
                width = w
                model = withIssues
                waitForIdle()
                val before = barLayout()
                val saveState = before["ciacola-app-bar-save-state"]
                assertNotNull(saveState, "at $w dp the save state is on the bar")
                if (saveState.right - saveState.left > 32.dp) sawLabel = true
                assertBarInsideItsGroup("at $w dp, Saved")
                // With no popup, no save state moves anything either.
                for (warning in warnings) {
                    model = withIssues.copy(saveState = warning)
                    waitForIdle()
                    assertEquals(before, barLayout(), "at $w dp, ${warning.name}: the save state moved the bar")
                    assertBarInsideItsGroup("at $w dp, ${warning.name}")
                }
                model = withIssues
                waitForIdle()
                for (popup in BarPopup.entries) {
                    val trigger = before[popup.trigger] ?: continue // In `⋯` at this width.
                    for (warning in warnings) {
                        val where = "${popup.name} at $w dp, ${warning.name}"
                        onNodeWithTag(popup.trigger, useUnmergedTree = true).performClick()
                        waitForIdle()
                        assertEquals(1, popupCount(popup), "$where: the popup opens")
                        val id = onNodeWithTag(popup.popup).fetchSemanticsNode().id
                        val popupBefore = onNodeWithTag(popup.popup).getBoundsInRoot()
                        if (popup != BarPopup.Insights) {
                            onNodeWithTag(popup.popup).performKeyInput { pressKey(Key.DirectionDown) }
                            waitForIdle()
                        }
                        val focusBefore = focusInside(popup)
                        assertNotNull(focusBefore, "$where: the open popup has the keyboard")
                        val entriesBefore = overflowEntries()

                        // A save fails, or the file changes on disk, while the popup is open.
                        model = withIssues.copy(saveState = warning)
                        waitForIdle()

                        onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true)
                            .assertContentDescriptionEquals("Save state: ${warning.label}")
                        assertEquals(before, barLayout(), "$where: the save state moved the bar")
                        assertBarInsideItsGroup(where)
                        if (popup == BarPopup.Insert && warning == StudioSaveState.ReadOnly) {
                            // A read-only deck takes no inserts, so the Insert menu closes; that is not the hold.
                            assertEquals(0, popupCount(popup), "$where: the Insert menu stays open on a read-only deck")
                        } else {
                            assertEquals(1, popupCount(popup), "$where: the popup is still open")
                            val after = onNodeWithTag(popup.popup)
                            assertEquals(id, after.fetchSemanticsNode().id, "$where: the popup was closed and opened again")
                            assertEquals(popupBefore, after.getBoundsInRoot(), "$where: the popup moved")
                            assertEquals(focusBefore, focusInside(popup), "$where: the popup lost the keyboard")
                            assertEquals(entriesBefore, overflowEntries(), "$where: `⋯` changed its entries")
                            if (popup == BarPopup.Insights) {
                                assertEquals(trigger.right.value, after.getBoundsInRoot().right.value, 1f, "$where: the popup lines up with the chevron")
                            }
                            after.performKeyInput { pressKey(Key.Escape) }
                            waitForIdle()
                            assertEquals(0, popupCount(popup), "$where: Esc closes the popup")
                        }
                        opened += popup
                        assertEquals(before, barLayout(), "$where: the bar moved after the popup closed")
                        model = withIssues
                        waitForIdle()
                    }
                }
            }
            assertEquals(BarPopup.entries.toSet(), opened, "the sweep opens every App Bar popup")
            assertTrue(sawLabel, "the sweep covers widths where the save state shows its label")
        }

    @Test fun `the Insert menu stays open when a window resize changes the Insert label`() =
        runDesktopComposeUiTest(width = 1_600, height = 600) {
            var width by mutableIntStateOf(1_400)
            showAppBar({ withIssues }, { width })
            // The icon-only form is a 16dp icon with Jewel's padding; the label makes it much wider.
            fun insertLabelled() = onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).getBoundsInRoot().let { it.right - it.left } > 40.dp
            assertTrue(insertLabelled(), "Insert shows its label at 1400 dp")
            onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, popupCount(BarPopup.Insert))
            var sawIconOnly = false
            for (w in 1_400 downTo 760 step 20) {
                width = w
                waitForIdle()
                if (onAllNodesWithTag("ciacola-app-bar-insert", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) break
                if (!insertLabelled()) sawIconOnly = true
                assertEquals(1, popupCount(BarPopup.Insert), "at $w dp the Insert menu is still open")
            }
            assertTrue(sawIconOnly, "the sweep covers a resize that drops the Insert label")
        }
}
