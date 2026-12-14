package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking

/**
 * Keyboard and selection moves in the timeline track list reveal their row at once, and only as far
 * as they must (#214). Each move is checked in the same frame it was made in: the frame clock never
 * advances, so an animated scroll could not have moved the list.
 */
@OptIn(ExperimentalTestApi::class)
class RevealItemInstantlyTest {

    private fun ComposeUiTest.list(): LazyListState {
        mainClock.autoAdvance = false
        lateinit var state: LazyListState
        setContent {
            state = rememberLazyListState()
            Box(Modifier.size(200.dp, 100.dp)) {
                LazyColumn(state = state) {
                    items(20) { Box(Modifier.fillMaxWidth().height(30.dp)) }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        return state
    }

    /** Reveals [index] and returns its `(start, end)` in the viewport, read before any frame passes. */
    private fun ComposeUiTest.reveal(state: LazyListState, index: Int): Pair<Int, Int> = runOnIdle {
        runBlocking { state.revealItemInstantly(index) }
        val item = assertNotNull(state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }, "row $index is on screen")
        item.offset to item.offset + item.size
    }

    @Test
    fun `a row below the list ends at its bottom edge at once`() = runComposeUiTest {
        val state = list()
        val viewportEnd = runOnIdle { state.layoutInfo.viewportEndOffset }

        // Row 3 is cut by the bottom edge; row 10 is far below it.
        assertEquals(viewportEnd, reveal(state, 3).second, "row 3 ends at the bottom edge")
        assertEquals(viewportEnd, reveal(state, 10).second, "row 10 ends at the bottom edge")
        // Near the end of the list, scrollToItem cannot put the row at the top edge.
        assertEquals(viewportEnd, reveal(state, 18).second, "row 18 ends at the bottom edge")
    }

    @Test
    fun `a row above the list starts at its top edge, and a row in full view does not move`() = runComposeUiTest {
        val state = list()
        reveal(state, 10)

        val (start, _) = reveal(state, 2)
        assertEquals(runOnIdle { state.layoutInfo.viewportStartOffset }, start, "row 2 starts at the top edge")

        val before = runOnIdle { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
        reveal(state, 3)
        assertEquals(before, runOnIdle { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }, "row 3 was in full view")
    }
}
