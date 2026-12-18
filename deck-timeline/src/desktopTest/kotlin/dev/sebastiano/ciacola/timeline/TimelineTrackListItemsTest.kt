package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The track list's items are worked out once per change (#235): one item per row, keyed by the
 * row's track, with the slide group headers in place and nothing from a skipped slide.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineTrackListItemsTest {

    /** The fixture deck with its middle slide skipped: slides `s001` and `s003` play. */
    private fun deckWithSkippedSlide(): DeckDocument = TimelineFixtures.deck().let { d ->
        d.copy(slides = d.slides.map { if (it.id == "s002") it.copy(skipped = true) else it })
    }

    private val skippedNodeIds = listOf("s2:body", "wave")

    @Test
    fun `items follow the rows with the same keys and leave out skipped slides`() {
        val controller = TimelineFixtures.controller(deckWithSkippedSlide())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        val model = controller.timelinePanelModel()

        assertTrue(model.rows.isNotEmpty())
        assertEquals(model.rows.map { it.label }, model.listItems.map { it.view.label }, "one item per row, in order")
        assertEquals(model.rows.map { it.trackId }, model.listItems.map { it.key }, "the keys are the rows' tracks")
        assertEquals(model.rows.map { it.trackId }, model.rowKeys)
        assertEquals(model.listItems.size, model.listItems.map { it.key }.toSet().size, "keys are unique")
        val leaked = model.listItems.filter { item -> skippedNodeIds.any { it in item.view.trackId } }
        assertTrue(leaked.isEmpty(), "no row of the skipped slide: ${leaked.map { it.key }}")

        // A group header opens each played slide, labelled by its place among the played slides: the
        // second is `s003` (named after its specimen), never the skipped `Middle`.
        val headers = model.listItems.mapNotNull { item -> item.groupHeaderScene?.let { it to item.groupHeaderLabel } }
        assertEquals(listOf(0 to "Slide 1 · Intro", 1 to "Slide 2 · Pulse field"), headers)
        model.listItems.forEach { item ->
            val ref = model.trackRefsByTrackId[item.key]
            assertEquals((ref as? DocumentTimelineTrackRef.LoopTrackBar)?.loopId, item.view.loopId, "loop of ${item.key}")
            val opensGroup = item.groupHeaderScene != null
            assertEquals(opensGroup, item.contentType.endsWith("-opening-group"), "content type of ${item.key}")
        }
        assertEquals(null, model.noTracksNote, "every played slide lists rows")
    }

    @Test
    fun `the slide scope has no group headers and one content type per row shape`() {
        val controller = TimelineFixtures.controller()
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        val model = controller.timelinePanelModel()

        assertTrue(model.listItems.isNotEmpty())
        assertTrue(model.listItems.all { it.groupHeaderScene == null && !it.noTracksNoteBefore })
        val types = model.listItems.associate { it.key to it.contentType }
        model.listItems.forEach { item ->
            val loop = model.trackRefsByTrackId[item.key] is DocumentTimelineTrackRef.LoopTrackBar
            val expected = if (loop) "loop-row" else "track-row"
            assertEquals(expected, types[item.key])
        }
    }

    @Test
    fun `the list shows the same rows and headers and hides the skipped slide`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(deckWithSkippedSlide())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 900.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
        val model = controller.timelinePanelModel()
        model.rows.forEach { row ->
            onNodeWithTag("ciacola-doc-track-row-${row.trackId}", useUnmergedTree = true).assertExists()
        }
        onNodeWithTag("ciacola-doc-timeline-slide-group-0", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-timeline-slide-group-1", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-timeline-slide-group-2", useUnmergedTree = true).assertDoesNotExist()
        val isTrackRow = SemanticsMatcher("is a track row") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-doc-track-row-") == true
        }
        val rowTags = onAllNodes(isTrackRow, useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(model.rows.size, rowTags, "the list shows exactly the model's rows")
    }
}
