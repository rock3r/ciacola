package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardReorder
import dev.bnorm.storyboard.easel.overview.LocalOverviewSelectionToggle
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideKeyProvider
import dev.bnorm.storyboard.easel.overview.OverviewSelection
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Selecting several slides in the overview, with the mouse and with the keyboard. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class EaselOverviewSelectionTest {
    private val visibility = OverviewVisibility(initiallyVisible = true)
    private val selection get() = visibility.selection
    private val moves = mutableListOf<Pair<Int, Int>>()

    /** The slides of the deck, by key. A deck of more than 12 slides opens as a grid, and a shorter one as a strip. */
    private var slides by mutableStateOf(emptyList<String>())
    private var selectsSeveral by mutableStateOf(true)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    private fun ComposeUiTest.showOverview(count: Int) {
        slides = List(count) { "s$it" }
        setContent {
            val shown = slides
            val deck = remember(shown) {
                Storyboard.build(title = "Selection") {
                    repeat(shown.size) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
                }
            }
            animatic = rememberAnimatic(storyboard = { deck })
            scope = rememberCoroutineScope()
            val isToggle: (PointerKeyboardModifiers) -> Boolean = { it.isCtrlPressed }
            CompositionLocalProvider(
                LocalOverviewSelectionToggle provides if (selectsSeveral) isToggle else null,
                LocalOverviewSlideKeyProvider provides { index -> shown.getOrNull(index) },
                LocalOverviewCardReorder provides { from, to -> moves += from to to },
            ) {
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

    private fun ComposeUiTest.gridCard(index: Int) = onNodeWithTag("easel-overview-grid-card-$index", useUnmergedTree = true)

    /** Checks that of the grid cards in [of], exactly those at [indices] are selected. */
    private fun ComposeUiTest.assertSelected(vararg indices: Int, of: IntRange) {
        for (index in of) if (index in indices) gridCard(index).assertIsSelected() else gridCard(index).assertIsNotSelected()
    }

    private fun ComposeUiTest.stripCard(index: Int) = onNodeWithTag("easel-overview-strip-card-$index-0", useUnmergedTree = true)

    private fun ComposeUiTest.click(card: SemanticsNodeInteraction, modifier: Key? = null) {
        card.performMultiModalInput {
            if (modifier != null) key { keyDown(modifier) }
            mouse { click() }
            if (modifier != null) key { keyUp(modifier) }
        }
        settle()
    }

    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        onRoot().performKeyInput { if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key) }
        settle()
    }

    private fun keys(vararg indices: Int): Set<Any> = indices.map { "s$it" }.toSet()

    @Test
    fun `a range starts at the same slide until the selection is cleared`() {
        val order = List(6) { "s$it" }
        val selection = OverviewSelection()
        selection.extend(order, current = "s2", to = "s4")
        assertEquals(keys(2, 3, 4), selection.keys)
        selection.extend(order, current = "s4", to = "s0")
        assertEquals(keys(0, 1, 2), selection.keys)
        selection.extend(order, current = "s0", to = "s2")
        assertEquals(emptySet(), selection.keys, "one slide is not several")

        assertFalse(selection.clear())
        selection.extend(order, current = "s5", to = "s4")
        assertEquals(keys(4, 5), selection.keys)
        assertTrue(selection.clear())
    }

    @Test
    fun `adding and removing one slide always leaves one`() {
        val order = List(6) { "s$it" }
        val selection = OverviewSelection()
        assertEquals("s1", selection.toggle(order, current = "s1", slide = "s1"), "the only slide stays")
        assertEquals("s5", selection.toggle(order, current = "s1", slide = "s5"))
        assertEquals("s4", selection.toggle(order, current = "s5", slide = "s4"))
        assertEquals(keys(1, 4, 5), selection.keys)
        assertEquals("s4", selection.toggle(order, current = "s4", slide = "s1"), "another slide goes, the current one stays")
        assertEquals("s5", selection.toggle(order, current = "s4", slide = "s4"), "the nearest selected slide is next")
        assertEquals(emptySet(), selection.keys)
    }

    @Test
    fun `only slides that are there count, and only with the current one among them`() {
        val selection = OverviewSelection()
        selection.select(listOf("s0", "s1", "s2"))
        assertEquals(keys(0, 1, 2), selection.among(listOf("s0", "s1", "s2", "s3"), current = "s1"))
        val left = listOf("s1", "s2", "s3")
        assertEquals(keys(1, 2), selection.among(left, current = "s1"))
        assertEquals(emptySet(), selection.among(left, current = "s3"), "the current slide is not one of them")
        assertEquals(emptySet(), selection.among(left, current = "s0"), "the current slide is gone")
        assertEquals(emptySet(), selection.among(listOf("s1", "s3"), current = "s1"), "one slide is not several")

        selection.toggle(left, current = "s1", slide = "s3")
        assertEquals(keys(1, 2, 3), selection.keys, "a click forgets the slides that are gone")
        selection.extend(left, current = "s2", to = "s1")
        assertEquals(keys(1, 2, 3), selection.keys, "the range starts at the last clicked slide")
        selection.select(listOf("s0", "s1"))
        selection.extend(left, current = "s3", to = "s2")
        assertEquals(keys(2, 3), selection.keys, "the range starts at the current slide")
    }

    @Test
    fun `clicks in the grid select a range, one more card, and one card alone`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(2), Key.ShiftLeft)
        assertEquals(keys(0, 1, 2), selection.keys)
        for (index in 0..2) gridCard(index).assertIsSelected()
        gridCard(3).assertIsNotSelected()

        click(gridCard(5), Key.CtrlLeft)
        assertEquals(keys(0, 1, 2, 5), selection.keys)
        click(gridCard(1), Key.CtrlLeft)
        assertEquals(keys(0, 2, 5), selection.keys)
        gridCard(1).assertIsNotSelected()
        assertTrue(visibility.isVisible)

        click(gridCard(3))
        assertEquals(emptySet(), selection.keys)
        gridCard(3).assertIsSelected()
        gridCard(5).assertIsNotSelected()
        assertTrue(visibility.isVisible, "a click on another card only selects it")
        assertEquals(emptyList(), moves)

        click(gridCard(3))
        assertFalse(visibility.isVisible, "a click on the current card opens it")
    }

    @Test
    fun `a modifier click on the only selected card keeps it and does not open it`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(0), Key.CtrlLeft)
        click(gridCard(0), Key.ShiftLeft)
        assertTrue(visibility.isVisible)
        gridCard(0).assertIsSelected()
        assertEquals(emptySet(), selection.keys)
    }

    @Test
    fun `clicks in the strip select several slides too`() = runComposeUiTest {
        showOverview(4)
        click(stripCard(1), Key.ShiftLeft)
        assertEquals(keys(0, 1), selection.keys)
        stripCard(0).assertIsSelected()
        stripCard(1).assertIsSelected()

        click(stripCard(2), Key.CtrlLeft)
        assertEquals(keys(0, 1, 2), selection.keys)
        click(stripCard(1))
        assertEquals(emptySet(), selection.keys)
        assertTrue(visibility.isVisible)
        stripCard(1).assertIsSelected()
        stripCard(2).assertIsNotSelected()
    }

    @Test
    fun `Shift with an arrow key extends the selection and a plain one ends it`() = runComposeUiTest {
        showOverview(14)
        press(Key.DirectionRight, shift = true)
        press(Key.DirectionRight, shift = true)
        assertEquals(keys(0, 1, 2), selection.keys)
        press(Key.DirectionLeft, shift = true)
        assertEquals(keys(0, 1), selection.keys)
        press(Key.DirectionRight)
        assertEquals(emptySet(), selection.keys)
        gridCard(2).assertIsSelected()
        gridCard(1).assertIsNotSelected()
    }

    @Test
    fun `Shift with an arrow key works in the strip`() = runComposeUiTest {
        showOverview(4)
        press(Key.DirectionRight, shift = true)
        assertEquals(keys(0, 1), selection.keys)
        press(Key.DirectionLeft)
        assertEquals(emptySet(), selection.keys)
    }

    @Test
    fun `Esc goes back to one slide before it closes the overview, also when it is held`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(2), Key.ShiftLeft)
        repeat(3) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
            settle()
        }
        assertTrue(visibility.isVisible, "a held Esc takes one step")
        assertEquals(emptySet(), selection.keys)
        gridCard(2).assertIsSelected()
        onRoot().performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyUp))
        settle()

        press(Key.Escape)
        assertFalse(visibility.isVisible)
    }

    @Test
    fun `closing the overview ends the selection`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(2), Key.ShiftLeft)
        runOnIdle { visibility.close() }
        settle()
        assertEquals(emptySet(), selection.keys)
    }

    @Test
    fun `a slide that the deck loses leaves the selection`() = runComposeUiTest {
        showOverview(16)
        click(gridCard(2))
        click(gridCard(0), Key.ShiftLeft)
        assertSelected(0, 1, 2, of = 0..4)
        runOnIdle { slides = slides - "s1" }
        settle()
        assertSelected(0, 1, of = 0..4)
        click(gridCard(3), Key.CtrlLeft)
        assertEquals(keys(0, 2, 4), selection.keys, "the click knows which slides the cards show now")

        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 0)) } }
        settle()
        runOnIdle { slides = slides - "s2" - "s4" }
        settle()
        assertSelected(0, of = 0..4)
        press(Key.Escape)
        assertFalse(visibility.isVisible, "one slide is selected, so Esc closes the overview")
    }

    @Test
    fun `slides selected long before the overview has them are selected when they come`() = runComposeUiTest {
        showOverview(14)
        // The current slide can get there before the new slides or after them.
        for (slideFirst in listOf(false, true)) {
            val new = listOf("new-$slideFirst-1", "new-$slideFirst-2")
            runOnIdle {
                scope.launch { animatic.jumpTo(Storyboard.Index(0, 0)) }
                selection.select(new)
            }
            // Many more frames than any edit needs.
            repeat(10) { settle() }
            assertSelected(0, of = 0..4)

            fun moveToNewSlide() = runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 0)) } }
            if (slideFirst) moveToNewSlide()
            repeat(10) { settle() }
            runOnIdle { slides = slides.take(1) + new + slides.drop(1) }
            repeat(10) { settle() }
            if (!slideFirst) moveToNewSlide()
            settle()
            assertSelected(1, 2, of = 0..4)
        }
    }

    @Test
    fun `selected slides that never come change nothing`() = runComposeUiTest {
        showOverview(14)
        runOnIdle { selection.select(listOf("s0", "gone")) }
        settle()
        assertSelected(0, of = 0..4)
        click(gridCard(2), Key.CtrlLeft)
        assertEquals(keys(0, 2), selection.keys)
        assertSelected(0, 2, of = 0..4)
    }

    @Test
    fun `a selection has no effect while the current slide is not in it`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(2), Key.ShiftLeft)
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(4, 0)) } }
        settle()
        assertSelected(4, of = 0..5)
        press(Key.DirectionRight, shift = true)
        assertSelected(4, 5, of = 0..5)
    }

    @Test
    fun `without the hook, clicks and arrow keys with a modifier work as plain ones`() = runComposeUiTest {
        selectsSeveral = false
        showOverview(14)
        press(Key.DirectionRight, shift = true)
        assertEquals(emptySet(), selection.keys)
        gridCard(1).assertIsSelected()
        click(gridCard(3), Key.ShiftLeft)
        assertEquals(emptySet(), selection.keys)
        gridCard(3).assertIsSelected()
        gridCard(1).assertIsNotSelected()
    }

    @Test
    fun `taking the hook away ends the selection`() = runComposeUiTest {
        showOverview(14)
        click(gridCard(2), Key.ShiftLeft)
        runOnIdle { selectsSeveral = false }
        settle()
        assertEquals(emptySet(), selection.keys)
    }
}
