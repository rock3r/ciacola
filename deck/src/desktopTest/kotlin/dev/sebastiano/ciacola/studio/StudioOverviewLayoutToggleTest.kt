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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewLayoutToggle
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Overview's `Strip | Grid` control in Studio is Jewel's stock segmented control (#152): one
 * control named "Overview layout", with the selection in each option's semantics, never in its name.
 * The arrow keys switch the layout and keep the keyboard on the control. A pointer click switches
 * the layout and gives the keyboard to the slides, so the arrows then move between slides.
 */
@OptIn(ExperimentalTestApi::class)
class StudioOverviewLayoutToggleTest {

    private fun deckOf(slides: Int, title: String = "OverviewLayoutToggle") = Storyboard.build(title = title) {
        repeat(slides) { scene(frames = listOf(0)) { Box(Modifier.fillMaxSize()) } }
    }

    /** An edit in Studio builds the deck's storyboard again, under the same title. */
    private var deck by mutableStateOf(deckOf(8))

    private fun ComposeUiTest.showOverview(isDark: Boolean): () -> Animatic {
        lateinit var animatic: Animatic
        setContent {
            val shown = deck
            animatic = rememberAnimatic(storyboard = { shown })
            val visibility = rememberOverviewVisibility(initiallyVisible = true)
            CiacolaJewelTheme(isDark = isDark) {
                CompositionLocalProvider(LocalOverviewLayoutToggle provides StudioOverviewLayoutToggleSlot) {
                    Box(Modifier.size(1_100.dp, 720.dp).shortcutTestHost()) {
                        EaselOverview(animatic = animatic, visibility = visibility) { Easel(animatic) }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        return { animatic }
    }

    /** The control's one focus target: Jewel puts it inside the tagged control. */
    private fun ComposeUiTest.focusTarget(): SemanticsNodeInteraction = onNode(
        hasAnyAncestor(hasTestTag("ciacola-overview-layout")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
    )

    @Test
    fun theLayoutControlIsAJewelSegmentedControlWithPlainNames() = runComposeUiTest {
        showOverview(isDark = true)
        val control = onNodeWithTag("ciacola-overview-layout")
        assertEquals("Overview layout", control.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single())
        // A small deck opens in Strip.
        onNodeWithTag("easel-overview-strip-toggle").assertIsSelected()
        onNodeWithTag("easel-overview-grid-toggle").assertIsNotSelected()
        // Each option is a Jewel segment: a selectable button named by its label only.
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        val segments = walk(onNodeWithTag("ciacola-overview-layout").fetchSemanticsNode())
            .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            .sortedBy { it.boundsInRoot.left }
        assertEquals(
            listOf("Strip", "Grid"),
            segments.map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text } },
        )
        for (segment in segments) {
            val description = segment.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()
            assertEquals(false, "selected" in description.lowercase(), "no selection in the accessible name: $description")
        }
    }

    @Test
    fun theArrowsSwitchTheLayoutAndKeepTheKeyboard() = runComposeUiTest {
        val animatic = showOverview(isDark = false)
        val control = focusTarget()
        control.requestFocus()
        waitForIdle()
        control.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        onNodeWithTag("easel-overview-grid-toggle").assertIsSelected()
        onNodeWithTag("easel-overview-grid").assertExists()
        control.assertIsFocused()
        // A press past the last option changes nothing and does not move a slide.
        control.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        onNodeWithTag("easel-overview-grid-toggle").assertIsSelected()
        assertEquals(0, animatic().currentIndex.sceneIndex, "the arrows on the control never move between slides")

        control.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        onNodeWithTag("easel-overview-strip-toggle").assertIsSelected()
        control.assertIsFocused()
        assertEquals(0, animatic().currentIndex.sceneIndex, "the arrows on the control never move between slides")
    }

    @Test
    fun aClickSwitchesTheLayoutAndGivesTheKeyboardToTheSlides() = runComposeUiTest {
        val animatic = showOverview(isDark = true)
        onNodeWithTag("easel-overview-grid-toggle").performClick()
        mainClock.advanceTimeBy(100)
        waitForIdle()
        onNodeWithTag("easel-overview-grid-toggle").assertIsSelected()
        focusTarget().assertIsNotFocused()

        // The slides have the keyboard: → moves to the next slide.
        onNodeWithTag("easel-overview-grid").performKeyInput { pressKey(Key.DirectionRight) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(1, animatic().currentIndex.sceneIndex)
    }

    @Test
    fun anEditKeepsTheChosenLayoutAndAnotherDeckStartsOver() = runComposeUiTest {
        showOverview(isDark = true)
        onNodeWithTag("easel-overview-grid-toggle").performClick()
        waitForIdle()

        deck = deckOf(7)
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onNodeWithTag("easel-overview-grid-toggle").assertIsSelected()
        onNodeWithTag("easel-overview-grid").assertExists()

        deck = deckOf(8, title = "Another deck")
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onNodeWithTag("easel-overview-strip-toggle").assertIsSelected()
    }
}
