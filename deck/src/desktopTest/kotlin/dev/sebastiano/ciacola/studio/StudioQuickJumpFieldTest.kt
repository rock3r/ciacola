package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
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
    @Test
    fun jewelQuickJumpFieldFiltersBySlideTextAndJumpsOnEnter() = runComposeUiTest {
        val deck = Storyboard.build(title = "JewelQuickJump") {
            repeat(20) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
        }
        lateinit var animatic: dev.bnorm.storyboard.easel.Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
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

        input.performKeyInput { pressKey(Key.Enter) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(13, animatic.currentIndex.sceneIndex, "Enter in the Jewel field jumps to the match")
    }
}
