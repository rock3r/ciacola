package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Timeline rows select like a desktop list: a plain click selects one row, `⌘`/`Ctrl`-click toggles
 * a row, `Shift`-click selects a range, `⌘A` selects the slide's rows and `Esc` clears them. Delete
 * and the Animate tab's timing fields act on every selected animation in one undo step.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineMultiSelectionTest {

    private fun controllerOnFirstSlide(): DocumentTimelineController = TimelineFixtures.controller().apply {
        updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
    }

    /** The rows the panel shows for the first slide, in order. */
    private fun DocumentTimelineController.slideRows(): List<String> =
        filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "").map { it.trackId }

    private fun DocumentTimelineController.buildRow(nodeId: String): String =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == nodeId }.trackId

    private fun DocumentTimelineController.builds(nodeId: String): List<Build> =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == nodeId }.builds

    private fun DocumentTimelineController.duration(nodeId: String): Int? = (builds(nodeId).single() as Build.Enter).durationMs

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController, inspector: Boolean = false) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                // The panel's own inline inspector is the Animate tab when [inspector] is set.
                Box(Modifier.size(1_200.dp, if (inspector) 700.dp else 420.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = inspector)
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.row(trackId: String) = onNodeWithTag("ciacola-doc-track-row-$trackId", useUnmergedTree = true)

    private fun ComposeUiTest.clickRow(trackId: String, modifier: Key? = null) {
        val row = row(trackId)
        if (modifier != null) row.performKeyInput { keyDown(modifier) }
        row.performMouseInput { click() }
        if (modifier != null) row.performKeyInput { keyUp(modifier) }
        waitForIdle()
    }

    @Test
    fun `primary-modifier clicks toggle rows, Shift-click selects a range, a plain click selects one row`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        val rows = controller.slideRows()
        assertTrue(rows.size >= 3, "the first slide lists prose, aside and the pulse specimen: $rows")
        val stageSelections = mutableListOf<Pair<String?, List<String>>>()
        controller.onSelectedNodesChanged = { primary, ids -> stageSelections += primary to ids }
        showPanel(controller)

        clickRow(rows[0])
        assertEquals(listOf(rows[0]), controller.selectedTrackIds)

        clickRow(rows[2], PrimaryModifierKey)
        assertEquals(listOf(rows[0], rows[2]), controller.selectedTrackIds)
        assertEquals(rows[2], controller.selectedTrackRef()?.trackId, "the clicked row is primary")
        row(rows[0]).assertIsSelected()
        row(rows[2]).assertIsSelected()
        val (primary, nodes) = stageSelections.last()
        assertEquals(controller.snapshot.trackRefsByTrackId.getValue(rows[2]).referencedNodeId(), primary)
        assertEquals(2, nodes.size, "the stage selects both rows' elements")

        // ⌘-click on a selected row removes it.
        clickRow(rows[2], PrimaryModifierKey)
        assertEquals(listOf(rows[0]), controller.selectedTrackIds)
        assertFalse(controller.hasMultiRowSelection)

        // Shift-click selects from the anchor (the row clicked last without Shift) to the clicked row.
        clickRow(rows[2], Key.ShiftLeft)
        assertEquals(rows.subList(0, 3), controller.selectedTrackIds)

        // A plain click collapses the selection to that row, and the stage follows.
        clickRow(rows[1])
        assertEquals(listOf(rows[1]), controller.selectedTrackIds)
        assertEquals(1, stageSelections.last().second.size)
    }

    @Test
    fun `primary-A selects every row on the slide and Escape clears the selection`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        val rows = controller.slideRows()
        showPanel(controller)

        // Clicking a row moves keyboard focus into the timeline panel.
        clickRow(rows[0])
        val panel = onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true)
        panel.performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.A)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        assertEquals(rows, controller.selectedTrackIds)

        panel.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(DocumentTimelineSelection.None, controller.selection)
        assertEquals(emptyList(), controller.selectedTrackIds)
    }

    @Test
    fun `Delete removes every selected animation and one undo restores them all`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        val prose = controller.buildRow("s1:prose")
        val aside = controller.buildRow("s1:aside")
        showPanel(controller)

        clickRow(prose)
        clickRow(aside, PrimaryModifierKey)
        assertEquals(setOf(prose, aside), controller.selectedTrackIds.toSet())

        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performKeyInput { pressKey(Key.Delete) }
        waitForIdle()
        assertTrue(controller.builds("s1:prose").isEmpty())
        assertTrue(controller.builds("s1:aside").isEmpty())
        assertEquals(DocumentTimelineSelection.None, controller.selection)

        runOnIdle { controller.performUndo() }
        assertEquals(1, controller.builds("s1:prose").size, "one undo step restores both")
        assertEquals(1, controller.builds("s1:aside").size)
    }

    @Test
    fun `the row menu of a multi-selection deletes all selected animations`() {
        val controller = controllerOnFirstSlide()
        val rows = controller.slideRows()
        val prose = controller.buildRow("s1:prose")
        val aside = controller.buildRow("s1:aside")
        controller.selectRow(prose)
        controller.toggleTrackInSelection(aside, rows)

        val entries = trackRowMenuEntries(controller, controller.snapshot.trackRefsByTrackId.getValue(prose))
        val labels = entries.map { (it as CiacolaContextMenuEntry.Action).label }
        assertEquals(listOf("Delete 2 Animations"), labels)
        // "Ask Agent…" is about one animation, so a multi-row selection leaves it out.
        val withRequester = trackRowMenuEntries(
            controller,
            controller.snapshot.trackRefsByTrackId.getValue(prose),
            askAgent = dev.sebastiano.ciacola.review.ReviewAgentRequester { true },
        )
        assertEquals(labels, withRequester.map { (it as CiacolaContextMenuEntry.Action).label })
        (entries.single() as CiacolaContextMenuEntry.Action).onClick()
        assertTrue(controller.builds("s1:prose").isEmpty() && controller.builds("s1:aside").isEmpty())
        controller.store.undo()
        assertEquals(1, controller.builds("s1:prose").size)
        assertEquals(1, controller.builds("s1:aside").size)
    }

    @Test
    fun `Animate shows the selected rows together and edits their shared timing in one undo step`() = runComposeUiTest {
        val controller = controllerOnFirstSlide()
        val prose = controller.buildRow("s1:prose")
        val aside = controller.buildRow("s1:aside")
        showPanel(controller, inspector = true)

        clickRow(prose)
        clickRow(aside, PrimaryModifierKey)
        onNodeWithText("2 animations selected", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-multi-track-row-$prose", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-multi-track-row-$aside", useUnmergedTree = true).assertIsDisplayed()

        // 300 ms and 200 ms: Mixed, not the primary's value.
        val duration = onNodeWithTag("ciacola-scrub-input-multi-duration", useUnmergedTree = true)
        duration.assertTextEquals("")
        onNodeWithTag("ciacola-scrub-placeholder-multi-duration", useUnmergedTree = true).assertTextEquals("Mixed")
        duration.performTextReplacement("500")
        duration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(500, controller.duration("s1:prose"))
        assertEquals(500, controller.duration("s1:aside"))
        assertTrue(controller.hasMultiRowSelection, "editing keeps both rows selected")

        fun delays() = listOf("s1:prose", "s1:aside").map { (controller.builds(it).single() as Build.Enter).delayMs }
        val delaysBefore = delays()
        val delay = onNodeWithTag("ciacola-scrub-input-multi-delay", useUnmergedTree = true)
        delay.performTextReplacement("120")
        delay.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(120, 120), delays())

        runOnIdle { controller.store.undo() }
        assertEquals(delaysBefore, delays())
        runOnIdle { controller.store.undo() }
        assertEquals(300, controller.duration("s1:prose"), "one undo step per shared edit")
        assertEquals(200, controller.duration("s1:aside"))

        // Picking a row in the list selects it alone.
        onNodeWithTag("ciacola-animate-multi-track-row-$aside", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(aside), controller.selectedTrackIds)
        assertIs<DocumentTimelineSelection.Track>(controller.selection)
    }

    @Test
    fun `select all keeps the primary row, a document edit keeps the rows, and Delete skips rows that are not animations`() {
        val controller = controllerOnFirstSlide()
        val rows = controller.slideRows()
        val aside = controller.buildRow("s1:aside")
        controller.selectRow(aside)
        assertTrue(controller.selectAllTracks(rows))
        assertEquals(rows, controller.selectedTrackIds)
        assertEquals(aside, (controller.selection as DocumentTimelineSelection.Track).trackId)
        assertEquals(2, controller.selectedBuildTracks().size, "the specimen loop row is not an animation")

        assertTrue(controller.updateBuildTiming("s001", "s1:prose", 0, durationMs = 640))
        assertEquals(rows, controller.selectedTrackIds, "an edit keeps the rows selected")

        assertTrue(controller.deleteSelectedBuilds())
        assertTrue(controller.builds("s1:prose").isEmpty() && controller.builds("s1:aside").isEmpty())
        assertTrue(controller.snapshot.trackRefsByTrackId.values.any { it is DocumentTimelineTrackRef.LoopTrackBar }, "the specimen loop row stays")
    }

    @Test
    fun `Delete removes the selected animations when a typed value adds a Change before them`() {
        val doc = TimelineFixtures.deck()
        val enter = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400)
        val exit = Build.Exit(beat = 1, effect = "dissolve", durationMs = 200)
        val typed = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })
        fun DeckDocument.withProse(builds: (List<Build>) -> List<Build>) = copy(
            slides = slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds(it.builds)) else it }) },
        )
        val controller = TimelineFixtures.controller(doc.withProse { listOf(enter, pulse, exit) })
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val rows = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .filter { it.slideId == "s001" && it.nodeId == "s1:prose" }.sortedBy { it.buildIndex }.map { it.trackId }
        controller.selectRow(rows[0])
        controller.toggleTrackInSelection(rows[1], rows) { it }
        assertEquals(2, controller.selectedBuildTracks().size)
        controller.onBeforeBuildStepEdit = { controller.store.edit("Opacity") { d -> d.withProse { listOf(typed) + it } } }

        assertTrue(controller.deleteSelectedBuilds())
        assertEquals(listOf(typed, exit), controller.builds("s1:prose"))
    }
}
