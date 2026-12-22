package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * The App Bar keeps its layout while a mouse button is down on it. A deck check can finish between
 * mouse down and mouse up. If the bar moved then, the pressed button would lose its click.
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarPressHoldTest {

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
    private val checked = unchecked.copy(issuesAudited = true, errorCount = 3, warningCount = 12, insightCount = 7)

    /** An App Bar on screen, with the state a test changes and the clicks the bar reported. */
    private inner class Bar {
        var model by mutableStateOf(unchecked)
        var width by mutableIntStateOf(1_400)
        var canInsert by mutableStateOf(true)
        val clicks = mutableListOf<String>()

        fun actions() = StudioAppBarActions(
            onUndo = { clicks += "undo" },
            onRedo = { clicks += "redo" },
            onSelectMode = {},
            onToggleTheme = { clicks += "theme" },
            onToggleIssues = { clicks += "issues" },
            onToggleTimeline = { clicks += "timeline" },
            onTogglePresenter = { clicks += "presenter" },
            onCheckDeckInsights = {},
            onSelectInsightsLevel = {},
            onInsertElement = if (canInsert) ({}) else null,
            onInsertSlide = if (canInsert) ({}) else null,
            agentActions = AgentStatusActions(onAskAgent = {}),
        )
    }

    private fun barTest(block: ComposeUiTest.(Bar) -> Unit) = runDesktopComposeUiTest(width = 1_600, height = 600) {
        val bar = Bar()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.fillMaxSize().testTag(Window)) {
                    Box(Modifier.width(bar.width.dp).height(60.dp)) {
                        StudioAppBar(bar.model, bar.actions(), deckSwitcher = { Text("Ciacola Foundation ▾") })
                    }
                }
            }
        }
        waitForIdle()
        block(bar)
    }

    /** Where each control of the bar's right-hand group sits. */
    private fun ComposeUiTest.barLayout(): Map<String, Rect> =
        onAllNodes(isBarControl, useUnmergedTree = true).fetchSemanticsNodes()
            .associate { it.config[SemanticsProperties.TestTag] to it.boundsInRoot }

    private val isBarControl = SemanticsMatcher("is an App Bar control") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag) in barControls
    }

    private val barControls = listOf("save-state", "undo", "redo", "theme", "insert", "issues", "insights-menu", "agent", "timeline", "presenter", "inspector", "overflow")
        .map { "ciacola-app-bar-$it" }

    /** The bar's layout for [model] at its current width, with nothing holding it. */
    private fun ComposeUiTest.layoutFor(bar: Bar, model: StudioAppBarModel): Map<String, Rect> {
        val shown = bar.model
        bar.model = model
        waitForIdle()
        val layout = barLayout()
        bar.model = shown
        waitForIdle()
        return layout
    }

    private fun ComposeUiTest.pressOn(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
        }
        waitForIdle()
    }

    /** Releases where the pointer is, through a node that no layout moves. */
    private fun ComposeUiTest.release(button: MouseButton = MouseButton.Primary) {
        onNodeWithTag(Window).performMouseInput { release(button) }
        waitForIdle()
    }

    private fun ComposeUiTest.popupCount(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size

    /**
     * Presses [tag] at every width where the check moves or changes that control, publishes the check
     * while the button is down, and expects one activation and no movement before the release.
     */
    private fun checkDuringPress(tag: String, activations: ComposeUiTest.(Bar) -> Int, reset: ComposeUiTest.(Bar) -> Unit = {}) = barTest { bar ->
        var pressed = 0
        for (w in 1_500 downTo 700 step 40) {
            bar.width = w
            bar.model = unchecked
            waitForIdle()
            val before = barLayout()
            val after = layoutFor(bar, checked)
            if (tag !in before || before[tag] == after[tag]) continue
            val start = activations(bar)

            pressOn(tag)
            bar.model = checked
            waitForIdle()
            val whilePressed = barLayout()
            release()

            assertEquals(1, activations(bar) - start, "$tag at $w dp: one click, one activation")
            assertEquals(before, whilePressed, "$tag at $w dp: the bar moved while the button was down")
            reset(bar)
            assertEquals(after, barLayout(), "$tag at $w dp: the bar shows the check's result after the click")
            pressed++
        }
        assertTrue(pressed > 0, "the sweep covers a check that would move $tag")
    }

    @Test fun `Presenter keeps its click when a check finishes during the press`() =
        checkDuringPress("ciacola-app-bar-presenter", { bar -> bar.clicks.count { it == "presenter" } })

    @Test fun `Theme keeps its click when a check finishes during the press`() =
        checkDuringPress("ciacola-app-bar-theme", { bar -> bar.clicks.count { it == "theme" } })

    @Test fun `Undo keeps its click when a check finishes during the press`() =
        checkDuringPress("ciacola-app-bar-undo", { bar -> bar.clicks.count { it == "undo" } })

    @Test fun `Redo keeps its click when a check finishes during the press`() =
        checkDuringPress("ciacola-app-bar-redo", { bar -> bar.clicks.count { it == "redo" } })

    @Test fun `Insert keeps its click when a check finishes during the press`() =
        checkDuringPress("ciacola-app-bar-insert", { popupCount("ciacola-app-bar-insert-menu") }) {
            onNodeWithTag("ciacola-app-bar-insert-menu").performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
        }

    @Test fun `a click that opens a popup hands the layout over with no layout in between`() = barTest { bar ->
        for ((trigger, popup) in mapOf(
            "ciacola-app-bar-insights-menu" to "ciacola-hector-popup",
            "ciacola-app-bar-insert" to "ciacola-app-bar-insert-menu",
            "ciacola-app-bar-agent" to "ciacola-agent-status-menu",
            "ciacola-app-bar-overflow" to "ciacola-app-bar-overflow-menu",
        )) {
            val before = barLayout()
            val after = layoutFor(bar, checked)
            assertNotEquals(before, after, "the check moves the bar")
            pressOn(trigger)
            bar.model = checked
            waitForIdle()

            mainClock.autoAdvance = false
            onNodeWithTag(Window).performMouseInput { release() }
            repeat(10) { frame ->
                mainClock.advanceTimeByFrame()
                waitForIdle()
                assertEquals(before, barLayout(), "$trigger: the bar moved in frame $frame after the release")
            }
            mainClock.autoAdvance = true
            waitForIdle()
            assertEquals(1, popupCount(popup), "$trigger: the popup opens")
            assertEquals(before, barLayout(), "$trigger: the open popup holds the bar")

            onNodeWithTag(popup).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertEquals(0, popupCount(popup), "$trigger: Esc closes the popup")
            assertEquals(after, barLayout(), "$trigger: the bar shows the check's result after the popup closed")
            bar.model = unchecked
            waitForIdle()
        }
    }

    @Test fun `a window resize during a press lays the bar out again`() = barTest { bar ->
        bar.width = 900
        waitForIdle()
        val narrow = barLayout()
        bar.width = 1_400
        waitForIdle()
        assertNotEquals(narrow, barLayout())

        pressOn("ciacola-app-bar-theme")
        bar.width = 900
        waitForIdle()
        assertEquals(narrow, barLayout(), "the bar fits its new width while the button is down")
        release()
        assertEquals(narrow, barLayout())
    }

    /** Runs [endPress] after a press on Theme during which a check finishes: the bar must take the check's layout. */
    private fun holdEndsAfter(endPress: ComposeUiTest.(Bar) -> Unit) = barTest { bar ->
        val before = barLayout()
        val after = layoutFor(bar, checked)
        assertNotEquals(before, after, "the check moves the bar")
        pressOn("ciacola-app-bar-theme")
        bar.model = checked
        waitForIdle()
        assertEquals(before, barLayout(), "the press holds the bar")
        endPress(bar)
        waitForIdle()
        assertEquals(emptyList(), bar.clicks, "the press was no click")
        assertEquals(after, barLayout(), "the hold ended")
    }

    @Test fun `dragging out and releasing ends the hold`() = holdEndsAfter {
        onNodeWithTag(Window).performMouseInput { moveTo(Offset(300f, 400f)) }
        release()
    }

    @Test fun `releasing outside the window ends the hold`() = holdEndsAfter {
        onNodeWithTag(Window).performMouseInput { moveTo(Offset(-50f, -50f)) }
        release()
    }

    @Test fun `a button that is disabled during the press does not keep the hold`() = barTest { bar ->
        val disabled = checked.copy(canUndo = false)
        val after = layoutFor(bar, disabled)
        pressOn("ciacola-app-bar-undo")
        bar.model = disabled
        waitForIdle()
        release()
        assertEquals(emptyList(), bar.clicks, "a disabled button does nothing")
        assertEquals(after, barLayout(), "the hold ended")
    }

    @Test fun `a button that leaves the bar during the press does not keep the hold`() = barTest { bar ->
        bar.canInsert = false
        val after = layoutFor(bar, checked)
        bar.canInsert = true
        waitForIdle()
        pressOn("ciacola-app-bar-insert")
        bar.canInsert = false
        bar.model = checked
        waitForIdle()
        release()
        assertEquals(0, popupCount("ciacola-app-bar-insert-menu"))
        assertEquals(after, barLayout(), "the hold ended")
    }

    /** A plain box with the modifier, and the hold it acquires, so a test can see every acquire and release. */
    private fun nodeTest(block: ComposeUiTest.(hold: AppBarLayoutHold, show: (Boolean) -> Unit) -> Unit) =
        runDesktopComposeUiTest(width = 400, height = 400) {
            val hold = AppBarLayoutHold()
            var shown by mutableStateOf(true)
            setContent {
                Box(Modifier.fillMaxSize().testTag(Window)) {
                    if (shown) Box(Modifier.size(100.dp).holdAppBarLayoutWhilePressed(hold).testTag("held"))
                }
            }
            waitForIdle()
            block(hold) { shown = it }
        }

    /** Compose Desktop's test input sends no cancel (its mouse `cancel()` does nothing), so this calls the node. */
    @Test fun `a cancelled press releases the hold at once`() = runDesktopComposeUiTest(width = 400, height = 400) {
        val hold = AppBarLayoutHold()
        val node = HoldLayoutWhilePressedNode(hold)
        setContent {
            Box(Modifier.fillMaxSize().testTag(Window)) {
                Box(Modifier.size(100.dp).then(NodeElement(node)).testTag("held"))
            }
        }
        pressOn("held")
        assertTrue(hold.held)
        runOnIdle { node.onCancelPointerInput() }
        assertFalse(hold.held)
        release()
        assertFalse(hold.held)
        hold.acquire()
        assertTrue(hold.held, "the late release did not release a second time")
    }

    private data class NodeElement(val node: HoldLayoutWhilePressedNode) : ModifierNodeElement<HoldLayoutWhilePressedNode>() {
        override fun create() = node
        override fun update(node: HoldLayoutWhilePressedNode) = Unit
    }

    @Test fun `a second mouse button neither ends nor doubles the hold`() = nodeTest { hold, _ ->
        pressOn("held")
        onNodeWithTag(Window).performMouseInput { press(MouseButton.Secondary) }
        waitForIdle()
        release(MouseButton.Secondary)
        assertTrue(hold.held, "the first button is still down")
        release()
        assertFalse(hold.held, "every button is up")

        pressOn("held")
        onNodeWithTag(Window).performMouseInput { press(MouseButton.Secondary) }
        release(MouseButton.Primary)
        assertTrue(hold.held, "the second button is still down")
        release(MouseButton.Secondary)
        assertFalse(hold.held, "every button is up")
    }

    @Test fun `a bar that goes away during a press releases the hold`() = nodeTest { hold, show ->
        pressOn("held")
        assertTrue(hold.held)
        show(false)
        waitForIdle()
        assertFalse(hold.held, "the bar went away with the button down")
        release()
        assertFalse(hold.held)
    }

    @Test fun `a bar that goes away right after a click releases the hold`() = nodeTest { hold, show ->
        pressOn("held")
        mainClock.autoAdvance = false
        onNodeWithTag(Window).performMouseInput { release() }
        assertTrue(hold.held, "the hold waits for the click's popup")
        show(false)
        mainClock.autoAdvance = true
        waitForIdle()
        assertFalse(hold.held)
    }

    @Test fun `a new press right after a click keeps the hold until its own release`() = nodeTest { hold, _ ->
        pressOn("held")
        mainClock.autoAdvance = false
        onNodeWithTag(Window).performMouseInput {
            release()
            press()
        }
        mainClock.autoAdvance = true
        waitForIdle()
        assertTrue(hold.held, "the first click's release does not end the second press's hold")
        release()
        assertFalse(hold.held)
    }

    @Test fun `a press and a popup count their holds apart`() = nodeTest { hold, _ ->
        pressOn("held")
        hold.acquire() // The popup's own hold.
        release()
        assertTrue(hold.held, "the popup still holds the layout after the press")
        onNodeWithTag("held").performClick()
        waitForIdle()
        assertTrue(hold.held, "another click does not end the popup's hold")
        hold.release()
        assertFalse(hold.held)
    }

    private companion object {
        const val Window = "window"
    }
}
