package dev.bnorm.storyboard.easel

import androidx.compose.material.Text
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.keyDown
import androidx.compose.ui.test.keyUp
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import kotlin.test.Test
import kotlin.test.assertEquals

/** Esc opens the overview on key-down, unless the host binds Esc itself ([OverviewVisibility.opensOnEscape]). */
@OptIn(ExperimentalTestApi::class)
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
}
