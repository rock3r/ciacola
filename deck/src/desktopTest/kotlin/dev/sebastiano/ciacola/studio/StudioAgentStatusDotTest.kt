package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.review.ReviewAgentStatus
import dev.sebastiano.ciacola.review.ReviewRequestCounts
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The App Bar agent status is a dot only; its words live in the tooltip and the a11y label. */
@OptIn(ExperimentalTestApi::class)
class StudioAgentStatusDotTest {

    private val now: Instant = Instant.parse("2026-12-04T10:00:00Z")

    @Test
    fun theDotShowsNoTextButNamesTheStatusForAccessibility() = runComposeUiTest {
        val snapshot = ReviewAgentSnapshot(
            status = ReviewAgentStatus.Working(1, now),
            checkedAt = now,
            requests = ReviewRequestCounts(withAgent = 1, waiting = 1),
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                AgentStatusAppBarButton(snapshot, StudioMode.Edit, "agent-dot", AgentStatusActions())
            }
        }

        onNodeWithTag("agent-dot")
            .assert(hasContentDescription("Agent status: Agent working on 1 request, 1 waiting"))
        assertEquals(
            0,
            onAllNodes(hasText("Agent", substring = true)).fetchSemanticsNodes().size,
            "no status text on the bar itself",
        )
    }

    @Test
    fun theTooltipDetailExplainsThenSaysWhatAClickDoes() {
        val detail = agentTooltipDetail("No coding agent has connected to this deck yet.", needsConnecting = true)
        assertTrue(detail.startsWith("No coding agent has connected"))
        assertTrue(detail.endsWith("Click to see how to connect one."))
        assertTrue(agentTooltipDetail("Connected.", needsConnecting = false).endsWith("Click for agent options."))
    }

    @Test
    fun theTooltipDetailNamesTheAskAgentKey() {
        val detail = agentTooltipDetail("Connected.", needsConnecting = false, askAgentShortcut = "⌥⌘M")
        assertTrue(detail.endsWith("Click for agent options. Press ⌥⌘M to ask the agent."), detail)
    }

    @Test
    fun theMenuCannotOpenTheReviewPanelWhilePresenting() {
        val snapshot = ReviewAgentSnapshot(status = ReviewAgentStatus.Listening(now), checkedAt = now, requests = ReviewRequestCounts())
        for ((mode, expected) in listOf(StudioMode.Edit to 1, StudioMode.Present to 0)) runComposeUiTest {
            var opened = 0
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    AgentStatusAppBarButton(snapshot, mode, "agent-dot", AgentStatusActions(onOpenReviewPanel = { opened++ }))
                }
            }
            onNodeWithTag("agent-dot").performClick()
            waitForIdle()
            onNodeWithTag("ciacola-agent-status-open-panel", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(expected, opened, "Open Review Panel in $mode")
        }
    }

    @Test
    fun theDotIsAStockButtonThatTheKeyboardOpens() {
        val snapshot = ReviewAgentSnapshot(status = ReviewAgentStatus.Listening(now), checkedAt = now, requests = ReviewRequestCounts())
        for (dark in listOf(true, false)) {
            for (key in listOf(Key.Spacebar, Key.Enter)) runComposeUiTest {
                setContent {
                    CiacolaJewelTheme(isDark = dark) {
                        AgentStatusAppBarButton(snapshot, StudioMode.Edit, "agent-dot", AgentStatusActions(onOpenReviewPanel = {}))
                    }
                }
                val button = onNodeWithTag("agent-dot")
                assertEquals(Role.Button, button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role), "the tag is on the button")
                button.requestFocus()
                waitForIdle()
                assertEquals(true, button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused))
                button.performKeyInput { pressKey(key) }
                waitForIdle()
                assertEquals(1, onAllNodes(hasTestTag("ciacola-agent-status-explanation")).fetchSemanticsNodes().size, "$key opens the menu, dark=$dark")
            }
        }
    }
}
