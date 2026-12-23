package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardReorder
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dragging cards and moving the selection with the keyboard in the grid of a long deck. */
@OptIn(ExperimentalTestApi::class)
class EaselOverviewGridInteractionTest {
    private val deck = Storyboard.build(title = "Grid") {
        repeat(60) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
    }
    private val visibility = OverviewVisibility(initiallyVisible = true)
    private val moves = mutableListOf<Pair<Int, Int>>()

    /** A change gives the grid a new reorder handler, as a recomposition of the host does. */
    private var handlerVersion by mutableIntStateOf(0)

    /** Shows the grid with four cards in a row. */
    private fun ComposeUiTest.showGrid() {
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val version = handlerVersion
            val onMove: (Int, Int) -> Unit = { from, to -> if (version >= 0) moves += from to to }
            CompositionLocalProvider(LocalOverviewCardReorder provides onMove) {
                Box(Modifier.size(1_000.dp, 640.dp)) {
                    EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
                }
            }
        }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.grid(): SemanticsNodeInteraction = onNodeWithTag("easel-overview-grid", useUnmergedTree = true)

    private fun ComposeUiTest.card(index: Int): SemanticsNodeInteraction =
        onNodeWithTag("easel-overview-grid-card-$index", useUnmergedTree = true)

    /** Presses the card at [from] and moves the pointer to the card at [to] in one event, without a release. */
    private fun ComposeUiTest.dragCard(from: Int, to: Int) {
        val start = card(from).getUnclippedBoundsInRoot()
        val end = card(to).getUnclippedBoundsInRoot()
        card(from).performMouseInput {
            moveTo(center)
            press()
            moveBy(Offset((end.left - start.left).toPx(), (end.top - start.top).toPx()))
        }
        waitForIdle()
    }

    private fun ComposeUiTest.release() {
        grid().performMouseInput { release() }
        settle()
    }

    @Test
    fun `a card dropped after one quick move lands on the card under the pointer`() = runComposeUiTest {
        showGrid()
        dragCard(from = 1, to = 2)
        release()
        assertEquals(listOf(1 to 2), moves)
    }

    @Test
    fun `a card dropped after a scroll lands on the card that is under the pointer now`() = runComposeUiTest {
        showGrid()
        dragCard(from = 1, to = 2)
        // Row 5 takes the place of row 0, under a pointer that does not move.
        grid().performScrollToIndex(20)
        settle()
        release()
        assertEquals(listOf(1 to 22), moves)
    }

    @Test
    fun `a new reorder handler does not end the drag in progress`() = runComposeUiTest {
        showGrid()
        dragCard(from = 1, to = 2)
        runOnIdle { handlerVersion++ }
        settle()
        release()
        assertEquals(listOf(1 to 2), moves)
    }

    @Test
    fun `Esc cancels a drag, and only the next Esc closes the overview`() = runComposeUiTest {
        showGrid()
        dragCard(from = 1, to = 2)
        onRoot().performKeyInput { pressKey(Key.Escape) }
        settle()
        assertTrue(visibility.isVisible, "Esc cancels the drag and leaves the overview open")
        release()
        assertEquals(emptyList(), moves, "the release moves nothing")

        onRoot().performKeyInput { pressKey(Key.Escape) }
        settle()
        assertEquals(false, visibility.isVisible, "the next Esc closes the overview")
    }

    @Test
    fun `the arrows show the whole selected card`() = runComposeUiTest {
        showGrid()
        val view = grid().getUnclippedBoundsInRoot()
        val cut = card(12).getUnclippedBoundsInRoot()
        assertTrue(cut.top < view.bottom && cut.bottom > view.bottom, "row 3 starts cut off at the bottom edge")

        for (selected in listOf(4, 8, 12)) {
            onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            settle()
            val bounds = card(selected).getUnclippedBoundsInRoot()
            assertTrue(bounds.top >= view.top && bounds.bottom <= view.bottom, "Down shows all of card $selected")
        }
        for (selected in listOf(8, 4, 0)) {
            onRoot().performKeyInput { pressKey(Key.DirectionUp) }
            settle()
            val bounds = card(selected).getUnclippedBoundsInRoot()
            assertTrue(bounds.top >= view.top && bounds.bottom <= view.bottom, "Up shows all of card $selected")
        }
    }
}
