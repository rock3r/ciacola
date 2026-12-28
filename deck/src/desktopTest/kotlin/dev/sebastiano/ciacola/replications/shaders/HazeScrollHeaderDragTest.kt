package dev.sebastiano.ciacola.replications.shaders

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

/** Drags in the frosted header specimen of a slide. The loop stands still, so only the drags move the feed. */
@OptIn(ExperimentalTestApi::class)
class HazeScrollHeaderDragTest {

    @Test
    fun aDragBackFromTheEndOfTheFeedMovesItAtOnce() = runDesktopComposeUiTest(width = 800, height = 600) {
        showFeed()
        val start = feedY()
        repeat(5) { onNodeWithTag(TAG).performTouchInput { swipeUp() } }
        val end = feedY()
        assertTrue(end < start - 400f, "the drags must reach the end of the feed: $start to $end")

        dragBy(130f)

        assertTrue(feedY() > end + 60f, "the feed must follow the drag back: $end to ${feedY()}")
    }

    @Test
    fun aDragBackFromTheStartOfTheFeedMovesItAtOnce() = runDesktopComposeUiTest(width = 800, height = 600) {
        showFeed()
        val start = feedY()
        repeat(3) { onNodeWithTag(TAG).performTouchInput { swipeDown() } }

        dragBy(-130f)

        assertTrue(feedY() < start - 60f, "the feed must follow the drag back: $start to ${feedY()}")
    }

    private fun ComposeUiTest.showFeed() {
        setContent {
            HazeScrollHeaderSpecimen(
                loopMillis = 0L,
                isInteractive = true,
                modifier = Modifier.size(800.dp, 600.dp).testTag(TAG),
            )
        }
    }

    private fun ComposeUiTest.dragBy(y: Float) {
        onNodeWithTag(TAG).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, y / 10f)) }
            up()
        }
        waitForIdle()
    }

    /** Where the second section title of the feed is. The sticky header can show the same text, but higher up. */
    private fun ComposeUiTest.feedY(): Float =
        onAllNodesWithText("Header: 1").fetchSemanticsNodes().maxOf { it.positionInRoot.y }

    private companion object {
        const val TAG = "haze-feed"
    }
}
