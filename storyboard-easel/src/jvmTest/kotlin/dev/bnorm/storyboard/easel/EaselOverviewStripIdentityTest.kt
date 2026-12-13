package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Overview strip keys its columns and build frames, so when a slide edit rebuilds the deck each
 * strip item keeps its layout node and composition; only the slide content inside restarts (#235).
 */
@OptIn(ExperimentalTestApi::class)
class EaselOverviewStripIdentityTest {

    private fun buildDeck(gen: Int): Storyboard = Storyboard.build(title = "Identity-$gen") {
        scene(frames = listOf("1a", "1b")) { Text("Slide 1 ($gen)") }
        scene(frames = listOf("2a")) { Text("Slide 2 ($gen)") }
        scene(frames = listOf("3a")) { Text("Slide 3 ($gen)") }
    }

    /** Semantics ids of the strip items, which live as long as their layout nodes do. */
    private fun ComposeUiTest.stripItemIds(): Map<String, Int> =
        listOf("0-0", "0-1", "1-0", "2-0").associateWith { tag ->
            onNodeWithTag("easel-overview-strip-item-$tag", useUnmergedTree = true).fetchSemanticsNode().id
        }

    @Test
    fun aSlideEditKeepsTheStripItems() = runComposeUiTest {
        var generation by mutableIntStateOf(0)
        setContent {
            val sb = remember(generation) { buildDeck(generation) }
            val animatic = rememberAnimatic(storyboard = { sb })
            Box(Modifier.size(1400.dp, 700.dp)) {
                EaselOverview(animatic) { Easel(animatic) }
            }
        }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Escape) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        val before = stripItemIds()

        // An edit to the second slide rebuilds the whole deck.
        runOnIdle { generation = 1 }
        waitForIdle()
        mainClock.advanceTimeBy(300)
        waitForIdle()

        onAllNodes(hasText("Slide 2 (1)") and hasAnyAncestor(hasTestTag("easel-overview-strip-item-1-0")), useUnmergedTree = true)
            .assertCountEquals(1)
        assertEquals(before, stripItemIds(), "every strip item keeps its node across the rebuild")
    }
}
