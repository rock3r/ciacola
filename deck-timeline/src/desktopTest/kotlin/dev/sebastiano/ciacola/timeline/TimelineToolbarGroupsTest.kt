package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The timeline toolbar's groups (#156): playback toggles are Jewel toggle buttons, the track scope
 * is a Jewel segmented control, and Fit is a split button. None of them is a hand-rolled chip.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineToolbarGroupsTest {

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 260.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.toggleState(tag: String): ToggleableState? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)

    @Test
    fun `the playback toggles are toggle buttons that show and flip their state`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.playCurrentSlideOnly = false
        controller.previewLoopsLive = false
        showPanel(controller)

        assertEquals(ToggleableState.Off, toggleState("ciacola-timeline-this-slide-only"))
        assertEquals(ToggleableState.Off, toggleState("ciacola-timeline-preview-loops"))

        onNodeWithTag("ciacola-timeline-this-slide-only").performClick()
        waitForIdle()
        assertTrue(controller.playCurrentSlideOnly)
        assertEquals(ToggleableState.On, toggleState("ciacola-timeline-this-slide-only"))

        onNodeWithTag("ciacola-timeline-preview-loops").performClick()
        waitForIdle()
        assertTrue(controller.previewLoopsLive)
        assertEquals(ToggleableState.On, toggleState("ciacola-timeline-preview-loops"))
    }

    @Test
    fun `the track scope is one segmented control with self-describing options`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        showPanel(controller)

        // Each segment is a radio button that reads its own label.
        for (label in listOf("This Slide", "All Slides")) {
            val segment = onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Role))
                .fetchSemanticsNode()
            assertEquals(Role.RadioButton, segment.config[SemanticsProperties.Role])
        }
        assertEquals(
            true,
            onNode(hasText("This Slide") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Role))
                .fetchSemanticsNode().config[SemanticsProperties.Selected],
        )

        // The tags are in the merged tree, where window-level automation looks for them.
        onNodeWithTag("ciacola-timeline-filter-current").assertExists()
        onNodeWithTag("ciacola-timeline-filter-all").performClick()
        waitForIdle()
        assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)

        // One Tab stop: the arrows move between the two options.
        val group = onNode(
            hasAnyAncestor(hasTestTag("ciacola-timeline-track-scope")) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup),
            useUnmergedTree = true,
        )
        group.requestFocus()
        waitForIdle()
        group.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
    }

    @Test
    fun `fit is a split button whose menu fits the slide or the deck`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        showPanel(controller)

        val fit = onNodeWithTag("ciacola-doc-timeline-fit-all").fetchSemanticsNode()
        assertEquals("Fit", fit.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text })
        // The old separate "Fit slide" chip is gone: both fits live in the split button's menu.
        assertTrue(
            onAllNodesWithTagCount("ciacola-doc-timeline-fit-slide") == 0,
            "Fit Slide shows only in the Fit menu",
        )
    }

    private fun ComposeUiTest.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `stagger order labels use words, not arrow glyphs`() {
        for (order in StaggerOrder.entries) {
            val label = staggerOrderChipLabel(order)
            assertFalse(label.any { it in "↓↑→←▾▸" }, "$order label: $label")
            assertNotNull(staggerOrderLabel(order))
        }
    }
}
