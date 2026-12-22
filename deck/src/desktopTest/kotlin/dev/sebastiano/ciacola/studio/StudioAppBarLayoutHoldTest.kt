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
import androidx.compose.ui.test.SemanticsMatcher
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
import kotlin.math.roundToInt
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

    /** Where each control of the bar sits; a control in `⋯` is absent. One semantics query reads them all. */
    private fun ComposeUiTest.barLayout(): Map<String, DpRect> {
        val nodes = onAllNodes(isBarControl, useUnmergedTree = true).fetchSemanticsNodes()
        val layout = nodes.associate { node ->
            val bounds = node.boundsInRoot
            node.config[SemanticsProperties.TestTag] to with(density) {
                DpRect(bounds.left.toDp(), bounds.top.toDp(), bounds.right.toDp(), bounds.bottom.toDp())
            }
        }
        assertEquals(nodes.size, layout.size, "a control is on the bar twice: ${nodes.map { it.config[SemanticsProperties.TestTag] }}")
        return layout
    }

    private val isBarControl = SemanticsMatcher("is an App Bar control") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag) in barControls
    }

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

    /** Fails when a control in [layout] is outside the right-hand group or overlaps the mode switch. */
    private fun ComposeUiTest.assertBarInsideItsGroup(layout: Map<String, DpRect>, where: String) {
        val group = onNodeWithTag("ciacola-app-bar-right").getBoundsInRoot()
        val modes = onNodeWithTag("ciacola-app-bar-mode").getBoundsInRoot()
        for ((tag, bounds) in layout) {
            assertTrue(bounds.left >= group.left - 0.5.dp && bounds.right <= group.right + 0.5.dp, "$where: $tag at $bounds is outside the right-hand group $group")
            assertTrue(bounds.left >= modes.right - 0.5.dp, "$where: $tag at $bounds overlaps the mode switch $modes")
        }
    }

    /** Every save state but Saved. */
    private val saveWarnings = StudioSaveState.entries - StudioSaveState.Saved

    /** The bar widths, in dp, that the save state tests sweep, widest first. */
    private val saveStateWidths = 2_000 downTo 700 step 20

    private val DpRect.widthDp: Int get() = (right - left).value.roundToInt()

    /**
     * What the bar chose to show: each control's width and its distance from `⋯`, the bar's fixed end.
     * It is the same at every bar width that gets the same forms, spacing and `⋯` contents.
     */
    private fun barForms(layout: Map<String, DpRect>): Map<String, Pair<Int, Int>> {
        val end = layout.getValue("ciacola-app-bar-overflow").right
        return layout.mapValues { (_, bounds) -> bounds.widthDp to (end - bounds.right).value.roundToInt() }
    }

    @Test fun `a save state change with no popup open moves nothing at any width`() =
        runDesktopComposeUiTest(width = 2_200, height = 600) {
            var width by mutableIntStateOf(2_000)
            var model by mutableStateOf(withIssues)
            showAppBar({ model }, { width })
            var sawLabel = false
            var sawIcon = false
            for (w in saveStateWidths) {
                width = w
                model = withIssues
                waitForIdle()
                val before = barLayout()
                val saveState = before["ciacola-app-bar-save-state"]
                assertNotNull(saveState, "at $w dp the save state is on the bar")
                if (saveState.widthDp > 32) sawLabel = true else sawIcon = true
                assertBarInsideItsGroup(before, "at $w dp, Saved")
                for (warning in saveWarnings) {
                    model = withIssues.copy(saveState = warning)
                    waitForIdle()
                    // The same bounds as with Saved, which are inside the group.
                    assertEquals(before, barLayout(), "at $w dp, ${warning.name}: the save state moved the bar")
                }
            }
            assertTrue(sawLabel, "the sweep covers widths where the save state shows its label")
            assertTrue(sawIcon, "the sweep covers widths where the save state is an icon")
        }

    @Test fun `a save state change under the Insights popup shows at once and moves nothing`() =
        assertSaveStateMovesNothingUnder(BarPopup.Insights)

    @Test fun `a save state change under the Insert menu shows at once and moves nothing`() =
        assertSaveStateMovesNothingUnder(BarPopup.Insert)

    @Test fun `a save state change under the agent menu shows at once and moves nothing`() =
        assertSaveStateMovesNothingUnder(BarPopup.Agent)

    @Test fun `a save state change under the overflow menu shows at once and moves nothing`() =
        assertSaveStateMovesNothingUnder(BarPopup.More)

    /**
     * Opens [popup] once in each layout the bar has between 2000 and 700 dp, and takes the save state
     * through every warning while it is open. Each layout is checked at the narrowest swept width that
     * has it: the bar has the least room to spare there, so a warning wider than Saved would show.
     */
    private fun assertSaveStateMovesNothingUnder(popup: BarPopup) =
        runDesktopComposeUiTest(width = 2_200, height = 600) {
            var width by mutableIntStateOf(2_000)
            var model by mutableStateOf(withIssues)
            showAppBar({ model }, { width })
            val narrowestWidths = linkedMapOf<Map<String, Pair<Int, Int>>, Int>()
            for (w in saveStateWidths) {
                width = w
                waitForIdle()
                narrowestWidths[barForms(barLayout())] = w
            }
            assertTrue(narrowestWidths.size > 1, "the sweep covers more than one bar layout")
            var opened = 0
            for (w in narrowestWidths.values) {
                width = w
                waitForIdle()
                val before = barLayout()
                val trigger = before[popup.trigger] ?: continue // In `⋯` at this width.
                val at = "${popup.name} at $w dp"
                onNodeWithTag(popup.trigger, useUnmergedTree = true).performClick()
                waitForIdle()
                assertEquals(1, popupCount(popup), "$at: the popup opens")
                opened++
                val id = onNodeWithTag(popup.popup).fetchSemanticsNode().id
                val popupBefore = onNodeWithTag(popup.popup).getBoundsInRoot()
                if (popup == BarPopup.Insights) {
                    assertEquals(trigger.right.value, popupBefore.right.value, 1f, "$at: the popup lines up with the chevron")
                } else {
                    onNodeWithTag(popup.popup).performKeyInput { pressKey(Key.DirectionDown) }
                    waitForIdle()
                }
                val focusBefore = focusInside(popup)
                assertNotNull(focusBefore, "$at: the open popup has the keyboard")
                val entriesBefore = overflowEntries()

                // A read-only deck takes no inserts, so it closes the Insert menu: checked on its own below.
                val closing = if (popup == BarPopup.Insert) StudioSaveState.ReadOnly else null
                for (warning in saveWarnings - setOfNotNull(closing)) {
                    // A save fails, or the file changes on disk, while the popup is open. Then it is saved again.
                    for (state in listOf(warning, StudioSaveState.Saved)) {
                        val where = "$at, ${warning.name}${if (state == warning) "" else " then Saved"}"
                        model = withIssues.copy(saveState = state)
                        waitForIdle()

                        onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true)
                            .assertContentDescriptionEquals("Save state: ${state.label}")
                        val layout = barLayout()
                        assertEquals(before, layout, "$where: the save state moved the bar")
                        assertBarInsideItsGroup(layout, where)
                        assertEquals(1, popupCount(popup), "$where: the popup is still open")
                        val after = onNodeWithTag(popup.popup)
                        assertEquals(id, after.fetchSemanticsNode().id, "$where: the popup was closed and opened again")
                        assertEquals(popupBefore, after.getBoundsInRoot(), "$where: the popup moved")
                        assertEquals(focusBefore, focusInside(popup), "$where: the popup lost the keyboard")
                        assertEquals(entriesBefore, overflowEntries(), "$where: `⋯` changed its entries")
                    }
                }
                // Close it while a warning shows: the end of the hold must not move the bar either.
                model = withIssues.copy(saveState = StudioSaveState.Failed)
                waitForIdle()
                onNodeWithTag(popup.popup).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                assertEquals(0, popupCount(popup), "$at: Esc closes the popup")
                assertEquals(before, barLayout(), "$at: the bar moved after the popup closed")
                model = withIssues
                waitForIdle()

                if (closing != null) {
                    onNodeWithTag(popup.trigger, useUnmergedTree = true).performClick()
                    waitForIdle()
                    assertEquals(1, popupCount(popup), "$at: the popup opens again")
                    model = withIssues.copy(saveState = closing)
                    waitForIdle()
                    onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true)
                        .assertContentDescriptionEquals("Save state: ${closing.label}")
                    assertEquals(0, popupCount(popup), "$at: the Insert menu stays open on a read-only deck")
                    assertEquals(before, barLayout(), "$at, ${closing.name}: the save state moved the bar")
                    model = withIssues
                }
            }
            assertTrue(opened > 0, "the ${popup.name} popup opens in at least one layout")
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
