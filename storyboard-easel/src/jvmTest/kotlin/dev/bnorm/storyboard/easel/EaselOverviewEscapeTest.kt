package dev.bnorm.storyboard.easel

import androidx.compose.material.Text
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import kotlin.test.Test
import kotlin.test.assertEquals

/** Esc opens the overview on key-down, unless the host binds Esc itself ([OverviewVisibility.opensOnEscape]). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class EaselOverviewEscapeTest {
    private val deck = Storyboard.build(title = "Esc") {
        scene(frames = listOf("a")) { Text("Scene 0") }
        scene(frames = listOf("b")) { Text("Scene 1") }
    }

    @Test
    fun escOpensTheOverviewOnKeyDownAndItsReleaseKeepsItOpen() = runComposeUiTest {
        val visibility = OverviewVisibility()
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        fun shown() = onAllNodesWithText("Scene 1").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyInput { keyDown(Key.Escape) }
        waitForIdle()
        assertEquals(true, visibility.isVisible, "the key-down opens the overview")

        onRoot().performKeyInput { keyUp(Key.Escape) }
        waitUntil(conditionDescription = "the overview shows", timeoutMillis = 5_000) { shown() }
        mainClock.advanceTimeBy(1_000)
        assertEquals(true, visibility.isVisible, "the release of the same press does not close it")
    }

    @Test
    fun aHostThatBindsEscOpensTheOverviewItselfAndEscStillClosesIt() = runComposeUiTest {
        val visibility = OverviewVisibility().apply { opensOnEscape = false }
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        fun shown() = onAllNodesWithText("Scene 1").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyInput { pressKey(Key.Escape) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(false, visibility.isVisible)
        assertEquals(false, shown())

        runOnIdle { visibility.open() }
        waitUntil(conditionDescription = "open() shows the overview", timeoutMillis = 5_000) { shown() }
        mainClock.advanceTimeBy(1_000)

        // With the overview open, Esc closes it.
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "Esc closes the overview", timeoutMillis = 5_000) { !shown() }
        assertEquals(false, visibility.isVisible)
    }

    @Test
    fun aHeldEscOpensTheOverviewOnceAndItsRepeatsDoNotToggleIt() = runComposeUiTest {
        val visibility = OverviewVisibility()
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        fun shown() = onAllNodesWithText("Scene 1").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
        waitUntil(conditionDescription = "the key-down opens the overview", timeoutMillis = 5_000) { shown() }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        // Auto-repeat after the entry animation: still the same press.
        repeat(3) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            mainClock.advanceTimeBy(500)
            waitForIdle()
            assertEquals(true, visibility.isVisible, "a repeat of the opening Esc must not close the overview")
        }

        // Once released, the next press closes it.
        onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyUp))
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "a new Esc press closes the overview", timeoutMillis = 5_000) { !shown() }
    }

    @Test
    fun aHeldEscThatClosesTheQuickJumpFieldDoesNotCloseTheOverview() = runComposeUiTest {
        val visibility = OverviewVisibility(initiallyVisible = true)
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        assertEquals(true, visibility.isQuickJumpOpen)

        onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(false, visibility.isQuickJumpOpen, "the press closes the quick jump field")
        repeat(3) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            mainClock.advanceTimeBy(500)
            waitForIdle()
            assertEquals(true, visibility.isVisible, "its repeats must not close the overview")
        }
        onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(false, visibility.escapePressHeld)

        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(false, visibility.isVisible, "the next press closes the overview")
    }
}
