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
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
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

    /**
     * Presses [card] and moves the pointer to its column, [fromEdge] above the bottom of the grid or below its
     * top, without a release. The clock then stands still: [hold] moves it on.
     */
    private fun ComposeUiTest.dragToEdge(card: Int, bottom: Boolean, fromEdge: Dp = 8.dp) {
        val start = card(card).getUnclippedBoundsInRoot()
        val view = grid().getUnclippedBoundsInRoot()
        val y = if (bottom) view.bottom - fromEdge else view.top + fromEdge
        mainClock.autoAdvance = false
        card(card).performMouseInput {
            moveTo(center)
            press()
            moveBy(Offset(0f, (y - (start.top + start.bottom) / 2).toPx()))
        }
        pointerY = y
    }

    private var pointerY = 0.dp

    private fun ComposeUiTest.hold(millis: Long) = mainClock.advanceTimeBy(millis)

    private fun ComposeUiTest.topOf(index: Int): Dp = card(index).getUnclippedBoundsInRoot().top

    /** Drops the card and returns where it went, which must be the card at the pointer, or the last one before a gap. */
    private fun ComposeUiTest.dropFrom(card: Int): Int {
        grid().performMouseInput { release() }
        hold(100)
        val (from, to) = moves.single()
        assertEquals(card, from)
        val target = card(to).getUnclippedBoundsInRoot()
        assertTrue(pointerY > target.top - 20.dp && pointerY < target.bottom + 20.dp, "card $to is at the pointer")
        return to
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
    fun `holding a card at the bottom edge scrolls to slides that were not visible`() = runComposeUiTest {
        showGrid()
        dragToEdge(card = 1, bottom = true)
        hold(1_500)
        val to = dropFrom(card = 1)
        assertTrue(to >= 20, "row 5 starts below the grid, and the card went to $to")
        assertEquals(1, to % 4, "it stays in its column")
    }

    @Test
    fun `holding a card at the top edge scrolls back to slides that were not visible`() = runComposeUiTest {
        showGrid()
        grid().performScrollToIndex(40)
        settle()
        dragToEdge(card = 45, bottom = false)
        hold(1_500)
        val to = dropFrom(card = 45)
        assertTrue(to < 36, "row 8 starts above the grid, and the card went to $to")
    }

    @Test
    fun `the grid scrolls faster nearer to the edge, and stops when the pointer leaves it`() {
        fun scrolled(fromEdge: Dp): Dp {
            var distance = 0.dp
            runComposeUiTest {
                showGrid()
                dragToEdge(card = 1, bottom = true, fromEdge = fromEdge)
                val before = topOf(12)
                hold(320)
                distance = before - topOf(12)

                for ((place, x, y) in listOf(Triple("in the middle", 0.5f, 0.5f), Triple("below the grid", 0.5f, 1.02f), Triple("beside the grid", -0.02f, 0.98f))) {
                    grid().performMouseInput { moveTo(percentOffset(x, y)) }
                    hold(50)
                    val left = topOf(12)
                    hold(320)
                    assertEquals(left, topOf(12), "the pointer is $place")
                }
            }
            return distance
        }
        val near = scrolled(fromEdge = 4.dp)
        val far = scrolled(fromEdge = 40.dp)
        assertTrue(far > 0.dp && near > far * 1.5f, "near the edge $near, further away $far")
        assertEquals(0.dp, scrolled(fromEdge = 120.dp), "away from the edge")
    }

    @Test
    fun `the scroll of a drag ends at the last slide`() = runComposeUiTest {
        showGrid()
        dragToEdge(card = 1, bottom = true)
        mainClock.autoAdvance = true
        // Idle only once nothing scrolls anymore.
        waitForIdle()
        val last = card(59).getUnclippedBoundsInRoot()
        assertTrue(last.bottom <= grid().getUnclippedBoundsInRoot().bottom, "the last row shows completely")
        assertEquals(57, dropFrom(card = 1))
    }

    @Test
    fun `Esc stops the scroll of a drag and moves nothing`() = runComposeUiTest {
        showGrid()
        dragToEdge(card = 1, bottom = true)
        val before = topOf(12)
        hold(320)
        assertTrue(topOf(12) < before, "the grid scrolls")
        onRoot().performKeyInput { pressKey(Key.Escape) }
        hold(50)
        val stopped = topOf(12)
        hold(320)
        assertEquals(stopped, topOf(12), "the grid stands still")
        grid().performMouseInput { release() }
        hold(100)
        assertEquals(emptyList(), moves)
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
