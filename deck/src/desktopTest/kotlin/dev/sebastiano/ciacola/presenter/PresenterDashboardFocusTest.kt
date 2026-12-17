package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.studio.shortcutTestHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Presenter window's dashboard holds the keyboard for the presenter keys when none of its
 * controls does, but it is not a Tab stop: it covers the whole window and draws no focus ring.
 */
@OptIn(ExperimentalTestApi::class)
class PresenterDashboardFocusTest {

    private fun ComposeUiTest.showPresenterWindow(): Animatic {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val presenterWindow = rememberPresenterWindow(
                animatic = animatic,
                isStudioOpenProvider = { false },
                isInspectOpenProvider = { false },
            )
            Box(Modifier.size(1120.dp, 680.dp).shortcutTestHost()) { presenterWindow.Content() }
        }
        waitForIdle()
        return animatic
    }

    @Test
    fun `the dashboard is not a Tab stop`() = runComposeUiTest {
        showPresenterWindow()
        val node = onNodeWithTag("ciacola-presenter-dashboard").fetchSemanticsNode()
        assertFalse(SemanticsProperties.Focused in node.config, "the dashboard must not be focusable by traversal")
        assertFalse(SemanticsActions.RequestFocus in node.config, "the dashboard must have no focus action")
    }

    @Test
    fun `the presenter keys work when the window opens with no control focused`() = runComposeUiTest {
        val animatic = showPresenterWindow()
        assertEquals(null, focusedNode(), "no control holds the keyboard: the dashboard does")
        val before = animatic.currentIndex
        onRoot().performKeyInput { pressKey(Key.PageDown) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(animatic.currentIndex > before, "Page Down steps forward ($before -> ${animatic.currentIndex})")
    }

    @Test
    fun `Tab and Shift+Tab stop only on controls that show focus`() = runComposeUiTest {
        showPresenterWindow()
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        for (shift in listOf(false, true)) {
            repeat(TAB_PRESSES) { press ->
                onRoot().performKeyInput {
                    if (shift) withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } else pressKey(Key.Tab)
                }
                waitForIdle()
                val walk = if (shift) "Shift+Tab" else "Tab"
                val node = assertNotNull(focusedNode(), "$walk press ${press + 1} stops on a control that shows focus")
                val bounds = node.boundsInRoot
                assertFalse(
                    bounds.width >= root.width * 0.9f && bounds.height >= root.height * 0.9f,
                    "$walk press ${press + 1} stops on a window-sized node: ${node.config.getOrNull(SemanticsProperties.TestTag)}",
                )
            }
        }
    }

    private fun ComposeUiTest.focusedNode(): SemanticsNode? =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstOrNull()

    private companion object {
        const val TAB_PRESSES = 10
    }
}
