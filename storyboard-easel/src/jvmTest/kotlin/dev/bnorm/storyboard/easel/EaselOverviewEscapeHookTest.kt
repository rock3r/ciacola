package dev.bnorm.storyboard.easel

import androidx.compose.material.Text
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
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

/** [OverviewVisibility.onUnhandledEscape] decides whether an unhandled Esc opens the overview. */
@OptIn(ExperimentalTestApi::class)
class EaselOverviewEscapeHookTest {
    private val deck = Storyboard.build(title = "EscHook") {
        scene(frames = listOf("a")) { Text("Scene 0") }
        scene(frames = listOf("b")) { Text("Scene 1") }
    }

    @Test
    fun aConsumingHookKeepsTheOverviewClosedAndADecliningOneOpensIt() = runComposeUiTest {
        val visibility = OverviewVisibility()
        var consume = true
        var calls = 0
        visibility.onUnhandledEscape = { calls++; consume }
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
        }
        waitForIdle()
        fun shown() = onAllNodesWithText("Scene 1").fetchSemanticsNodes().isNotEmpty()

        onRoot().performKeyInput { pressKey(Key.Escape) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(1, calls)
        assertEquals(false, visibility.isVisible)
        assertEquals(false, shown())

        consume = false
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "a declining hook lets Esc open the overview", timeoutMillis = 5_000) { shown() }
        mainClock.advanceTimeBy(1_000)

        // With the overview open, Esc closes it without asking the hook.
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitUntil(conditionDescription = "Esc closes the overview", timeoutMillis = 5_000) { !shown() }
        assertEquals(2, calls)
    }
}
