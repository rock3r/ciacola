package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewQuickJumpField
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideSearchTextProvider
import dev.bnorm.storyboard.easel.overview.OverviewSlideSearchText
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StudioQuickJumpFieldTest {
    private fun deckOf(slides: Int) = Storyboard.build(title = "JewelQuickJump") {
        repeat(slides) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
    }

    @Test
    fun jewelQuickJumpFieldFiltersBySlideTextAndJumpsOnEnter() = runComposeUiTest {
        var deck by mutableStateOf(deckOf(20))
        lateinit var animatic: dev.bnorm.storyboard.easel.Animatic
        setContent {
            val shown = deck
            animatic = rememberAnimatic(storyboard = { shown })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(
                    LocalOverviewQuickJumpField provides StudioQuickJumpFieldSlot,
                    LocalOverviewSlideSearchTextProvider provides { idx ->
                        if (idx == 13) OverviewSlideSearchText(body = "TAKE ADVANTAGE\nOF COMPOSE!") else null
                    },
                ) {
                    Box(Modifier.size(1_100.dp, 720.dp)) {
                        EaselOverview(animatic = animatic, visibility = visibility) { Easel(animatic) }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()

        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        val input = onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true)
        input.performTextInput("advantage")
        waitForIdle()

        onNodeWithTag("easel-overview-quick-jump-count", useUnmergedTree = true).assertTextEquals("1/20")
        onNodeWithTag("easel-overview-grid-snippet-13", useUnmergedTree = true).assertTextEquals("TAKE ADVANTAGE OF COMPOSE!")

        // An edit, for example one from an agent, keeps the field open with its text.
        deck = deckOf(21)
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onNodeWithTag("easel-overview-quick-jump-count", useUnmergedTree = true).assertTextEquals("1/21")

        input.performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(13, animatic.currentIndex.sceneIndex, "Enter in the Jewel field jumps to the match")
    }

    @Test
    fun arrowsMoveThroughTheResultsAndTypingStartsAgainFromTheFirst() = runComposeUiTest {
        val deck = deckOf(60)
        lateinit var animatic: dev.bnorm.storyboard.easel.Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalOverviewQuickJumpField provides StudioQuickJumpFieldSlot) {
                    Box(Modifier.size(1_100.dp, 720.dp)) {
                        EaselOverview(animatic, visibility = visibility, slideTitle = { "Topic ${it + 1}" }) { Easel(animatic) }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        val input = onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true)
        input.performTextInput("topic")
        waitForIdle()
        onNodeWithTag("easel-overview-grid-card-45", useUnmergedTree = true).assertDoesNotExist()

        input.performKeyInput { repeat(45) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        onNodeWithTag("easel-overview-grid-card-45", useUnmergedTree = true).assertIsDisplayed()

        // "topic 1" finds slides 1, 10, 11 and so on.
        input.performTextInput(" 1")
        waitForIdle()
        input.performKeyInput {
            repeat(2) { pressKey(Key.DirectionDown) }
            pressKey(Key.DirectionUp)
        }
        waitForIdle()
        input.performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(9, animatic.currentIndex.sceneIndex, "Enter jumps to the second result, slide 10")
    }

    @Test
    fun clearingTheSearchWithAClickKeepsTheKeyboardInTheField() = runComposeUiTest {
        val deck = deckOf(20)
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalOverviewQuickJumpField provides StudioQuickJumpFieldSlot) {
                    Box(Modifier.size(1_100.dp, 720.dp)) {
                        EaselOverview(animatic, visibility = visibility, slideTitle = { "Topic ${it + 1}" }) { Easel(animatic) }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
        waitForIdle()
        val input = onNodeWithTag("easel-overview-quick-jump-input", useUnmergedTree = true)
        input.performTextInput("topic 1")
        waitForIdle()

        onNodeWithTag("Jewel.Search.Clear", useUnmergedTree = true).performClick()
        waitForIdle()
        input.assertIsFocused()
    }
}
