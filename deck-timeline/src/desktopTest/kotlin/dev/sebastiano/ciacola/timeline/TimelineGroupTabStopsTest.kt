package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The header band and the track list are one Tab stop each (#510): the arrow keys move inside them,
 * `Enter` (and `Space` in the header band) does what a click does, and Tab leaves them.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineGroupTabStopsTest {

    private val band = "ciacola-timeline-header-band"
    private val tracks = "ciacola-doc-timeline-track-list"

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 320.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.state(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.focusedTag(): String? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun ComposeUiTest.focusedNode(): SemanticsNode? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()

    @Test
    fun `no header item or track row is a Tab stop of its own`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        val stops = mutableListOf<String?>()
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        repeat(4) {
            stops += focusedTag()
            onNodeWithTag(band, useUnmergedTree = true).performKeyInput { pressKey(Key.Tab) }
            waitForIdle()
        }
        assertEquals(band, stops[0])
        assertEquals(tracks, stops[1], "Tab from the header band goes straight to the track list: $stops")
        val leaked = stops.filter { tag ->
            tag != null && (tag.startsWith("ciacola-header-") || tag.startsWith("ciacola-doc-track-row-") || tag == "ciacola-doc-timeline-insert-beat")
        }
        assertTrue(leaked.isEmpty(), "header items and rows are never Tab stops: $stops")
    }

    @Test
    fun `Shift+Tab goes back from the track list to the header band and on to the transport`() = runComposeUiTest {
        showPanel(TimelineFixtures.controller())
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()
        onNodeWithTag(tracks, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        assertEquals(band, focusedTag())
        onNodeWithTag(band, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        val before = focusedTag()
        assertFalse(before == band || before?.startsWith("ciacola-header-") == true, "Shift+Tab leaves the band: $before")
        assertTrue(focusedNode() != null, "Shift+Tab lands on the transport")
    }

    @Test
    fun `arrows move through the header band and Enter or Space does what a click does`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        // Slide 1's two build steps, its `+`, the seam to slide 2, slide 2's steps, the dissolve, slide 3's steps.
        assertTrue(state(band)!!.endsWith("1 of 9"), "starts on the active slide's first step: ${state(band)}")
        press(band, Key.DirectionRight)
        assertTrue(state(band)!!.endsWith("2 of 9"), state(band))
        assertEquals(DocumentTimelineSelection.None, controller.selection, "arrows only move the highlight")

        press(band, Key.DirectionRight)
        assertEquals("Add Build Step or Animation to Intro, 3 of 9", state(band))
        press(band, Key.DirectionRight)
        press(band, Key.Enter)
        assertEquals(DocumentTimelineSelection.TransitionHeader("s001", "s002"), controller.selection)
        // A selected transition hides the `+`: the highlight stays on the transition.
        assertEquals("Add transition (Slide 1 → 2), 3 of 8", state(band))

        press(band, Key.DirectionLeft)
        press(band, Key.Spacebar)
        assertEquals(DocumentTimelineSelection.BeatHeader("s001", 1), controller.selection)

        // Up and Down neither move the highlight nor change the selection inside the band.
        val highlighted = state(band)
        press(band, Key.DirectionDown)
        press(band, Key.DirectionUp)
        assertEquals(highlighted, state(band))
        assertEquals(DocumentTimelineSelection.BeatHeader("s001", 1), controller.selection)

        // The `+` is back; Enter on it opens its menu, as a click does.
        press(band, Key.DirectionRight)
        assertTrue(state(band)!!.startsWith("Add Build Step or Animation"), state(band))
        press(band, Key.Enter)
        onNodeWithTag("ciacola-timeline-add-menu", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `End reaches the last step of the deck and the band scrolls to it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck(slideCount = 20))
        showPanel(controller)
        runOnIdle { controller.viewport.zoomBy(factor = 8f, anchorX = 0f, surface = TimelineSurface.Docked) }
        waitForIdle()
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        press(band, Key.MoveEnd)
        // 20 slides of two steps, 19 transitions and the active slide's `+`.
        assertEquals("Build Step 2 of Slide 19, 60 of 60", state(band))
        press(band, Key.Enter)
        val selection = controller.selection as DocumentTimelineSelection.BeatHeader
        assertEquals("big-19", selection.slideId)
        onNodeWithTag("ciacola-header-beat-big-19-${selection.beatIndex}", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Up and Down select tracks in the focused list and Enter does what a click does`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()

        press(tracks, Key.DirectionDown)
        val first = (controller.selection as DocumentTimelineSelection.Track).trackId
        assertTrue(state(tracks)!!.endsWith(", 1 of ${rowCount(controller)}"), state(tracks))
        press(tracks, Key.DirectionDown)
        val second = (controller.selection as DocumentTimelineSelection.Track).trackId
        assertTrue(first != second, "Down selects the next row")
        assertTrue(state(tracks)!!.endsWith(", 2 of ${rowCount(controller)}"), state(tracks))
        press(tracks, Key.DirectionUp)
        assertEquals(first, (controller.selection as DocumentTimelineSelection.Track).trackId)

        assertEquals(0, pointerSelections)
        press(tracks, Key.Enter)
        assertEquals(1, pointerSelections, "Enter tells the host, as a click does (it opens Animate)")
        assertEquals(first, (controller.selection as DocumentTimelineSelection.Track).trackId)

        // Space still plays and pauses, as it did on a focused row.
        assertFalse(controller.isPlaying)
        press(tracks, Key.Spacebar)
        assertTrue(controller.isPlaying)
        press(tracks, Key.Spacebar)
        assertFalse(controller.isPlaying)
    }

    @Test
    fun `the track list highlight survives rows shrinking under it and Enter stays in range`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        runOnIdle {
            // Give the second slide fewer rows than the first: drop its looping specimen.
            controller.store.edit("Trim") { doc ->
                doc.copy(slides = doc.slides.map { if (it.id == "s002") it.copy(nodes = it.nodes.filterNot { n -> n.id == "wave" }) else it })
            }
            controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        }
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()
        // Down selects each row in turn; stop on the slide's last row.
        press(tracks, Key.DirectionDown)
        repeat(position(tracks).second - 1) { press(tracks, Key.DirectionDown) }
        val (introIndex, introRows) = position(tracks)
        assertEquals(introRows, introIndex, "the last of the first slide's rows: ${state(tracks)}")

        // The playhead moves to a slide with fewer rows while the list keeps focus.
        runOnIdle { controller.seekToMs(controller.snapshot.beatHeader("s002", 0)!!.startMs, allowCrossSlide = true) }
        waitForIdle()
        assertEquals(tracks, focusedTag(), "the list keeps focus")
        val (middleIndex, middleRows) = position(tracks)
        assertTrue(middleRows in 1 until introRows, "the second slide has fewer rows: ${state(tracks)}")
        assertEquals(middleRows, middleIndex, "the highlight is clamped to the last row: ${state(tracks)}")

        press(tracks, Key.Enter)
        assertEquals(1, pointerSelections, "Enter activates the clamped row instead of reading past the end")
        assertTrue(controller.selection is DocumentTimelineSelection.Track || controller.selection is DocumentTimelineSelection.Loop, "${controller.selection}")
    }

    @Test
    fun `the track list highlight stays on the same track when a row above it goes away`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()
        press(tracks, Key.DirectionDown)
        press(tracks, Key.DirectionDown)
        press(tracks, Key.DirectionDown)
        val before = state(tracks)!!
        val rows = position(tracks).second
        val name = before.substringBeforeLast(", ")
        runOnIdle {
            controller.store.edit("Delete") { doc ->
                doc.copy(slides = doc.slides.map { slide ->
                    if (slide.id == "s001") slide.copy(nodes = slide.nodes.filterNot { it.id == "s1:prose" }) else slide
                })
            }
        }
        waitForIdle()
        // The deleted line of prose was a row above it: the highlight moves up one with its track.
        assertEquals("$name, 2 of ${rows - 1}", state(tracks))
    }

    @Test
    fun `an empty track list is no Tab stop and Enter there does nothing`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        runOnIdle {
            controller.store.edit("Add slide") { doc -> doc.copy(slides = doc.slides + SlideSpec(id = "s004", title = "Empty", beats = listOf(BeatSpec()))) }
            controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        }
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()
        press(tracks, Key.DirectionDown)
        runOnIdle { controller.seekToMs(controller.snapshot.beatHeader("s004", 0)!!.startMs, allowCrossSlide = true) }
        waitForIdle()
        // The empty slide shows no track list at all, so nothing is left to focus or activate.
        assertTrue(onAllNodes(SemanticsMatcher("track list") { it.config.getOrNull(SemanticsProperties.TestTag) == tracks }, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val before = pointerSelections
        onRoot().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(before, pointerSelections, "no row, nothing to activate")
    }

    @Test
    fun `the header band highlight stays on its item when steps or slides change under it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        repeat(5) { press(band, Key.DirectionRight) }
        assertEquals("Build Step 2 of Middle, 6 of 9", state(band))

        // A step is added to the first slide while the band is focused: the highlight keeps its item.
        runOnIdle {
            controller.store.edit("Add step") { doc ->
                doc.copy(slides = doc.slides.map { if (it.id == "s001") it.copy(beats = it.beats + BeatSpec()) else it })
            }
        }
        waitForIdle()
        assertEquals("Build Step 2 of Middle, 7 of 10", state(band))

        // The highlighted slide is deleted: the highlight is clamped, and Enter acts on a real item.
        runOnIdle { controller.store.edit("Delete slide") { doc -> doc.copy(slides = doc.slides.filterNot { it.id == "s002" }) } }
        waitForIdle()
        val (index, count) = position(band)
        assertTrue(index in 1..count, "${state(band)}")
        press(band, Key.Enter)
        assertTrue(controller.selection != DocumentTimelineSelection.None, "Enter activates the clamped item: ${controller.selection}")
    }

    @Test
    fun `Down and Up walk the whole track list through loop rows in both directions`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        runOnIdle { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()

        press(tracks, Key.DirectionDown)
        val rows = position(tracks).second
        val down = mutableListOf(position(tracks).first)
        val loops = mutableListOf<Int>()
        repeat(rows - 1) {
            if (controller.selection is DocumentTimelineSelection.Loop) loops += down.last()
            press(tracks, Key.DirectionDown)
            down += position(tracks).first
        }
        // The fixture's first slide ends with a loop row, and other slides' rows follow it.
        assertTrue(loops.any { it < rows }, "a loop row with rows after it: loops at $loops of $rows")
        assertEquals((1..rows).toList(), down, "Down steps past every loop row to the next one")
        press(tracks, Key.DirectionDown)
        assertEquals(rows, position(tracks).first, "Down on the last row stays there")

        val up = mutableListOf(position(tracks).first)
        repeat(rows - 1) {
            press(tracks, Key.DirectionUp)
            up += position(tracks).first
        }
        assertEquals((rows downTo 1).toList(), up, "Up steps past every loop row to the one before")
    }

    @Test
    fun `Tab back into a scrolled track list brings the highlighted row into view`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck(slideCount = 20))
        runOnIdle { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
        showPanel(controller)
        onNodeWithTag(tracks, useUnmergedTree = true).requestFocus()
        waitForIdle()
        press(tracks, Key.DirectionDown)
        val trackId = (controller.selection as DocumentTimelineSelection.Track).trackId
        val row = "ciacola-doc-track-row-$trackId"
        assertTrue(position(tracks).second > 20, "a list much taller than the panel: ${state(tracks)}")

        // Leave the list, scroll the highlighted row away with the wheel, and Tab back in.
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        onNodeWithTag(tracks, useUnmergedTree = true).performScrollToIndex(position(tracks).second - 1)
        waitForIdle()
        assertFalse(isInside(row, tracks), "the row is scrolled out of view")
        onNodeWithTag(band, useUnmergedTree = true).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()

        assertEquals(tracks, focusedTag())
        assertTrue(state(tracks)!!.endsWith(", 1 of ${position(tracks).second}"), "the highlight is restored: ${state(tracks)}")
        // The ring is drawn on the highlighted row while the list holds focus; the row must be on screen.
        assertTrue(isInside(row, tracks), "Tab in scrolls the highlighted row into view")

        // Arrow moves deep into the list keep the highlighted row in view.
        repeat(15) { press(tracks, Key.DirectionDown) }
        val moved = (controller.selection as DocumentTimelineSelection.Track).trackId
        assertTrue(state(tracks)!!.endsWith(", 16 of ${position(tracks).second}"), state(tracks))
        assertTrue(isInside("ciacola-doc-track-row-$moved", tracks), "Down keeps the highlighted row in view")
    }

    @Test
    fun `Tab back into a scrolled header band brings the highlighted step into view`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck(slideCount = 20))
        showPanel(controller)
        runOnIdle { controller.viewport.zoomBy(factor = 8f, anchorX = 0f, surface = TimelineSurface.Docked) }
        waitForIdle()
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        assertTrue(state(band)!!.startsWith("Build Step 1 of Slide 0, "), state(band))
        val tick = "ciacola-header-beat-big-0-0"
        assertTrue(isInside(tick, band), "the first slide's step starts in view")

        // Leave the band, scroll it to the end of the deck, and Shift+Tab back in.
        onNodeWithTag(band, useUnmergedTree = true).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        runOnIdle { controller.viewport.scrollHorizontallyTo(1_000_000f, TimelineSurface.Docked) }
        waitForIdle()
        assertFalse(isInside(tick, band), "the step is scrolled out of view")
        onNodeWithTag(tracks, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()

        assertEquals(band, focusedTag())
        assertTrue(state(band)!!.startsWith("Build Step 1 of Slide 0, "), state(band))
        assertTrue(isInside(tick, band), "Tab in scrolls the highlighted step into view")
    }

    /** Whether the node tagged [child] exists and lies fully inside the bounds of the node tagged [parent]. */
    private fun ComposeUiTest.isInside(child: String, parent: String): Boolean {
        val node = onAllNodes(SemanticsMatcher("tag $child") { it.config.getOrNull(SemanticsProperties.TestTag) == child }, useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull() ?: return false
        val outer = onNodeWithTag(parent, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val inner = node.boundsInRoot
        return inner.width > 0f && inner.left >= outer.left - 0.5f && inner.right <= outer.right + 0.5f &&
            inner.top >= outer.top - 0.5f && inner.bottom <= outer.bottom + 0.5f
    }

    /** The highlighted position, `index of count`, read from the group's state description. */
    private fun ComposeUiTest.position(tag: String): Pair<Int, Int> =
        state(tag)!!.substringAfterLast(", ").split(" of ").map(String::toInt).let { it[0] to it[1] }

    private fun ComposeUiTest.rowCount(controller: DocumentTimelineController): Int =
        onAllNodes(SemanticsMatcher("track row") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("ciacola-doc-track-row-") == true
        }, useUnmergedTree = true).fetchSemanticsNodes().size.also { check(it > 0) { "rows for ${controller.store.document.id}" } }
}
