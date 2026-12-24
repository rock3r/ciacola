package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Multi-selection when one row has several bars. The bars can be different animations of one element
 * (an Enter and an Exit), and then the selection keeps the ones the author picked. They can also be
 * the steps of one animation (a chart that enters piece by piece), and then it counts once.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineSeveralBarsSelectionTest {

    private val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)
    private val exit = Build.Exit(beat = 2, effect = "dissolve", durationMs = 400)
    private val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 250)
    private val spin = Build.Emphasis(beat = 3, effect = "spin", durationMs = 250)

    /** Enters one bar of the chart on each of the steps 1, 2 and 3. */
    private val chartEnter =
        Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300)

    private fun text(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(id)),
        builds = builds.toList(),
    )

    private fun chart(vararg builds: Build) = NodeSpec(
        id = "chart",
        frame = FrameSpec(x = 0.0, y = 200.0, w = 800.0, h = 450.0),
        chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
        builds = builds.toList(),
    )

    private fun controller(vararg nodes: NodeSpec): DocumentTimelineController {
        val deck = DeckDocument(
            id = "several-bars",
            title = "Several bars",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = List(4) { BeatSpec() }, nodes = nodes.toList())),
        )
        return DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)).apply {
            updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 1)
            setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        }
    }

    /** `a` and `c` enter on step 1 and exit on step 2; `b` only enters. */
    private fun mergedRows() = controller(text("a", enter, exit), text("b", enter), text("c", enter, exit))

    private fun DocumentTimelineController.rows(): List<TimelineTrackRow> = groupTrackRowsByElement(
        rows = filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, activeSceneIndex = 0, query = ""),
        refs = snapshot.trackRefsByTrackId,
    ) { null }

    /** The tracks of one animation, in step order. */
    private fun DocumentTimelineController.bars(nodeId: String, buildIndex: Int = 0): List<String> =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .filter { it.nodeId == nodeId && it.buildIndex == buildIndex }.sortedBy { it.beatIndex }.map { it.trackId }

    private fun DocumentTimelineController.bar(nodeId: String, buildIndex: Int = 0): String = bars(nodeId, buildIndex).single()

    private fun DocumentTimelineController.builds(nodeId: String): List<Build> =
        store.document.slides.single().nodes.single { it.id == nodeId }.builds

    private fun DocumentTimelineController.primaryId(): String? = (selection as? DocumentTimelineSelection.Track)?.trackId

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController, inspector: Boolean = false) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_280.dp, if (inspector) 700.dp else 420.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = inspector)
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.clickBar(trackId: String) {
        onNodeWithTag("ciacola-doc-track-bar-$trackId", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /** Clicks the label of a row while the primary modifier is down. */
    private fun ComposeUiTest.toggleRow(rowId: String) {
        val row = onNodeWithTag("ciacola-doc-track-row-$rowId", useUnmergedTree = true)
        row.performKeyInput { keyDown(PrimaryModifierKey) }
        row.performMouseInput { click(Offset(20f, height / 2f)) }
        row.performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()
    }

    private fun ComposeUiTest.selectAll() {
        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.A)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
    }

    private fun ComposeUiTest.pressDelete() {
        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performKeyInput { pressKey(Key.Delete) }
        waitForIdle()
    }

    // ── Different animations in one row ──────────────────────────────────────────────────────────

    @Test
    fun `adding a row keeps the selected Exit, and Delete removes that Exit`() = runComposeUiTest {
        val controller = mergedRows()
        showPanel(controller)

        clickBar(controller.bar("a", buildIndex = 1))
        toggleRow(controller.bar("b"))

        assertEquals(listOf(controller.bar("a", buildIndex = 1), controller.bar("b")), controller.selectedTrackIds)
        assertEquals(controller.bar("b"), controller.primaryId(), "the clicked row is primary")

        pressDelete()
        assertEquals(listOf<Build>(enter), controller.builds("a"), "the Exit goes and the Enter stays")
        assertTrue(controller.builds("b").isEmpty())

        runOnIdle { controller.performUndo() }
        assertEquals(listOf(enter, exit), controller.builds("a"), "one undo step restores both")
        assertEquals(listOf<Build>(enter), controller.builds("b"))
    }

    @Test
    fun `a shared duration edit after adding a row changes the selected Exit`() = runComposeUiTest {
        val controller = mergedRows()
        showPanel(controller, inspector = true)

        clickBar(controller.bar("a", buildIndex = 1))
        toggleRow(controller.bar("b"))
        val duration = onNodeWithTag("ciacola-scrub-input-multi-duration", useUnmergedTree = true)
        duration.performTextReplacement("500")
        duration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals(listOf(enter, exit.copy(durationMs = 500)), controller.builds("a"))
        assertEquals(listOf<Build>(enter.copy(durationMs = 500)), controller.builds("b"))
    }

    @Test
    fun `leaving one row out of Select All keeps every bar of the other rows`() = runComposeUiTest {
        val controller = mergedRows()
        showPanel(controller)
        val aExit = controller.bar("a", buildIndex = 1)
        clickBar(aExit)
        selectAll()
        assertEquals(controller.rows().flatMap { it.memberTrackIds() }, controller.selectedTrackIds)

        val b = controller.bar("b")
        toggleRow(b)

        assertEquals(controller.rows().filter { it.trackId != b }.flatMap { it.memberTrackIds() }, controller.selectedTrackIds)
        assertEquals(4, controller.selectedTrackIds.size, "an Enter and an Exit in each of the two other rows")
        assertEquals(aExit, controller.primaryId(), "the primary bar stays primary")
    }

    @Test
    fun `removing the row added last goes back to the selected Exit`() {
        val controller = mergedRows()
        val rows = controller.rows()
        val rowIds = rows.map { it.trackId }
        val aExit = controller.bar("a", buildIndex = 1)
        controller.selectRow(aExit)

        controller.toggleTrackInSelection(controller.bar("b"), rowIds, rows::rowIdShowing)
        controller.toggleTrackInSelection(controller.bar("b"), rowIds, rows::rowIdShowing)

        assertEquals(listOf(aExit), controller.selectedTrackIds)
        assertEquals(aExit, controller.primaryId())
    }

    /** This did not change: a click on a merged row that is selected removes the whole row. */
    @Test
    fun `removing a merged row removes all of its bars`() = runComposeUiTest {
        val controller = controller(text("a", enter, exit), text("b", enter))
        showPanel(controller)
        clickBar(controller.bar("b"))
        selectAll()
        assertEquals(3, controller.selectedTrackIds.size)

        toggleRow(controller.bar("a"))

        assertEquals(listOf(controller.bar("b")), controller.selectedTrackIds)
    }

    // ── One animation with several bars ──────────────────────────────────────────────────────────

    @Test
    fun `Select All then Delete removes a chart that enters over several steps`() = runComposeUiTest {
        val controller = controller(chart(chartEnter), text("b", enter))
        assertEquals(3, controller.bars("chart").size, "one bar on each step")
        showPanel(controller)
        clickBar(controller.bars("chart").first())
        selectAll()
        assertEquals(4, controller.selectedTrackIds.size)

        pressDelete()

        assertTrue(controller.builds("chart").isEmpty())
        assertTrue(controller.builds("b").isEmpty())
        assertEquals("Delete 2 animations", controller.store.undoLabel)
        runOnIdle { controller.performUndo() }
        assertEquals(listOf<Build>(chartEnter), controller.builds("chart"), "one undo step restores both")
        assertEquals(listOf<Build>(enter), controller.builds("b"))
    }

    @Test
    fun `deleting the steps of a chart leaves its later animations`() {
        val controller = controller(chart(chartEnter, pulse, spin))
        assertTrue(controller.selectAllTracks(controller.bars("chart")))
        assertEquals(3, controller.selectedTrackIds.size)

        assertTrue(controller.deleteSelectedBuilds())

        assertEquals(listOf(pulse, spin), controller.builds("chart"))
    }

    @Test
    fun `the row menu counts a chart that enters over several steps once`() {
        val controller = controller(chart(chartEnter), text("b", enter))
        assertTrue(controller.selectAllTracks(controller.bars("chart") + controller.bar("b")))

        val entries = trackRowMenuEntries(controller, controller.snapshot.trackRefsByTrackId.getValue(controller.bar("b")))

        assertEquals(listOf("Delete 2 Animations"), entries.map { (it as CiacolaContextMenuEntry.Action).label })
    }

    @Test
    fun `Animate shows and edits a chart that enters over several steps as one animation`() = runComposeUiTest {
        val controller = controller(chart(chartEnter))
        showPanel(controller, inspector = true)
        clickBar(controller.bars("chart").first())
        selectAll()

        onNodeWithText("1 animation selected", useUnmergedTree = true).assertIsDisplayed()
        // The first bar brings the axes and one column, one after the other: two times 300 ms.
        val duration = onNodeWithTag("ciacola-scrub-input-multi-duration", useUnmergedTree = true)
        duration.assertTextEquals("600")
        duration.performTextReplacement("800")
        duration.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals(listOf<Build>(chartEnter.copy(durationMs = 400)), controller.builds("chart"), "the first bar is 800 ms long")
        assertEquals(controller.bars("chart"), controller.selectedTrackIds, "each step's bar stays selected")
    }

    /** The group edit still gets each bar, because each step keeps its own start offset. */
    @Test
    fun `a group move takes every bar of the chart and names it once`() {
        val controller = controller(chart(chartEnter), text("b", enter))
        val selected = controller.bars("chart") + controller.bar("b")
        assertTrue(controller.selectAllTracks(selected))

        val group = assertNotNull(controller.groupBarEditFor(controller.bar("b"), TimelineBarEdge.Move))

        assertEquals(selected.toSet(), group.members.map { it.trackId }.toSet())
        assertEquals("Move 2 animations", group.label())
    }
}
