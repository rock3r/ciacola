package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/**
 * The `Slide` scope shows the element tracks of both transitions around the slide: the Magic Move
 * into it and the Magic Move out of it. Each element's bars share its row on the slide.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineIncomingTransitionRowsTest {

    private fun text(id: String, value: String, x: Double, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds,
    )

    /**
     * Slide 1 has a title and a card. A Magic Move moves the title into slide 2 and fades the card
     * out; a badge fades in on slide 2. On slide 2 the title jiggles on Build Step 2, then a second
     * Magic Move moves it into slide 3.
     */
    private fun deck(firstTransition: TransitionSpec = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600)) = DeckDocument(
        id = "incoming",
        title = "Incoming transition rows",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(text("title", "Title", 0.0, 0.0), text("card", "Card", 0.0, 400.0)),
                transition = firstTransition,
            ),
            SlideSpec(
                id = "s2",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "Title", 200.0, 100.0, builds = listOf(Build.Emphasis(beat = 1, effect = "jiggle", durationMs = 400))),
                    text("badge", "Badge", 600.0, 500.0),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 700),
            ),
            SlideSpec(id = "s3", nodes = listOf(text("title", "Title", 400.0, 300.0))),
        ),
    )

    private fun controller(doc: DeckDocument = deck()) =
        DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))

    private fun DocumentTimelineController.rowsOn(scene: Int, mode: TimelineTrackFilterMode = TimelineTrackFilterMode.CurrentSlide) =
        groupTrackRowsByElement(
            rows = filterTracksForScope(snapshot, mode, activeSceneIndex = scene, query = ""),
            refs = snapshot.trackRefsByTrackId,
        ) { ref -> timelineElementName(store.document, specimens, ref) }

    private fun DocumentTimelineController.transitionRefs(from: String, to: String) = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .filter { it.fromSlideId == from && it.toSlideId == to }

    private fun DocumentTimelineController.ref(from: String, nodeId: String) =
        transitionRefs(from, if (from == "s1") "s2" else "s3").single { it.nodeId == nodeId }

    private fun DocumentTimelineController.pulse() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.slideId == "s2" && it.nodeId == "title" }

    private fun List<TimelineTrackRow>.bars() = flatMap { it.blocks }

    @Test
    fun theSlideScopeDrawsTheIncomingMagicMoveInsideItsBand() {
        val controller = controller()
        val incoming = controller.transitionRefs("s1", "s2")
        assertEquals(
            setOf(TrackKind.TransitionMove, TrackKind.TransitionExit, TrackKind.TransitionEnter),
            incoming.map { it.trackPlan.kind }.toSet(),
            "The sample Magic Move moves, removes and adds an element",
        )
        val rows = controller.rowsOn(scene = 1)
        val bars = rows.bars().associateBy { it.trackId }
        val band = controller.snapshot.transitionHeader("s1", "s2")!!
        for (ref in incoming) {
            val bar = bars[ref.trackId]
            assertTrue(bar != null, "Slide 2 draws the incoming ${ref.trackPlan.kind} of ${ref.nodeId}")
            assertTrue(
                bar.startMs >= band.startMs && bar.startMs + bar.durationMs <= band.startMs + band.segmentMs,
                "The bar of ${ref.nodeId} (${bar.startMs}+${bar.durationMs}) is inside the band ${band.startMs}+${band.segmentMs}",
            )
        }

        // The transition out of slide 2 is still there, inside its own band.
        val outBand = controller.snapshot.transitionHeader("s2", "s3")!!
        val outgoing = controller.transitionRefs("s2", "s3")
        assertTrue(outgoing.isNotEmpty())
        for (ref in outgoing) {
            val bar = bars.getValue(ref.trackId)
            assertTrue(bar.startMs >= outBand.startMs && bar.startMs + bar.durationMs <= outBand.startMs + outBand.segmentMs)
        }

        // Nothing is listed twice.
        assertEquals(rows.bars().size, rows.bars().map { it.id }.toSet().size)
    }

    @Test
    fun aMovedElementKeepsOneRowAcrossBothTransitions() {
        val controller = controller()
        val rows = controller.rowsOn(scene = 1)
        val moveIn = controller.ref("s1", "title").trackId
        val moveOut = controller.ref("s2", "title").trackId
        val pulse = controller.pulse().trackId

        val titleRow = rows.single { moveIn in it.memberTrackIds() }
        assertEquals(setOf(moveIn, pulse, moveOut), titleRow.memberTrackIds().toSet(), "Move in, pulse and move out share the title's row")
        assertEquals(pulse, titleRow.trackId, "The row keeps the id of the slide's own track")
        assertEquals(1, titleRow.sceneIndex)
        assertEquals("Title", titleRow.label)
        assertEquals("Magic Move · Emphasis", titleRow.kind)
        assertEquals(listOf(moveIn, pulse, moveOut), titleRow.blocks.map { it.trackId }, "Bars run in time order")

        // The badge enters in the Magic Move in and leaves in the one out: one row, both bars.
        val badgeRow = rows.single { row -> row.memberTrackIds().any { controller.snapshot.trackRefsByTrackId[it]?.referencedNodeId() == "badge" } }
        val badgeIn = controller.ref("s1", "badge").trackId
        val badgeOut = controller.ref("s2", "badge").trackId
        assertEquals(listOf(badgeIn, badgeOut), badgeRow.blocks.map { it.trackId })
        assertEquals("Enter · Exit", badgeRow.kind, "The types run in time order")

        // The card is only on slide 1. Like an element that enters the next slide in the transition
        // out, it gets a row of its own, listed after the slide's rows.
        val cardRow = rows.single { row -> row.memberTrackIds().any { controller.snapshot.trackRefsByTrackId[it]?.referencedNodeId() == "card" } }
        assertEquals(listOf(controller.ref("s1", "card").trackId), cardRow.memberTrackIds())
        assertEquals(0, rows.indexOf(titleRow), "The slide's own rows come first")
    }

    @Test
    fun theFirstSlideAndTheAllScopeAreUnchanged() {
        val controller = controller()
        val firstSlide = filterTracksForScope(controller.snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "")
        assertTrue(firstSlide.none { row -> (controller.snapshot.trackRefsByTrackId[row.trackId] as? DocumentTimelineTrackRef.TransitionTrackBar)?.toSceneIndex == 0 })
        assertEquals(controller.snapshot.snapshot.tracks, filterTracksForScope(controller.snapshot, TimelineTrackFilterMode.AllSlides, 1, ""))

        // In the `All` scope the Magic Move into slide 2 stays with slide 1, where it starts.
        val all = controller.rowsOn(scene = 1, mode = TimelineTrackFilterMode.AllSlides)
        val moveIn = controller.ref("s1", "title").trackId
        assertEquals(0, all.single { moveIn in it.memberTrackIds() }.sceneIndex)
    }

    @Test
    fun aSlideWideTransitionIntoTheSlideAddsNoRow() {
        val controller = controller(deck(firstTransition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 500)))
        val incoming = controller.transitionRefs("s1", "s2")
        assertTrue(incoming.isNotEmpty() && incoming.all { it.isSlideWide() }, "A dissolve moves the whole slide")
        val rows = filterTracksForScope(controller.snapshot, TimelineTrackFilterMode.CurrentSlide, 1, "")
        assertTrue(rows.none { row -> incoming.any { it.trackId == row.trackId } }, "The slide-wide track stays with slide 1")
    }

    @Test
    fun theIncomingBarsAreDrawnAndSelectableInTheSlideScope() = runComposeUiTest {
        val controller = controller()
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        controller.updatePresentedLocation(slideId = "s2", sceneIndex = 1, beatIndex = 1)
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        waitForIdle()
        val rowTags = onAllNodes(SemanticsMatcher("track row") { node ->
            node.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("ciacola-doc-track-row-")
        }, useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.TestTag] }
        assertEquals(controller.rowsOn(scene = 1).size, rowTags.size, "Rows: $rowTags")

        for (ref in controller.transitionRefs("s1", "s2")) {
            onNodeWithTag("ciacola-doc-track-bar-${ref.trackId}", useUnmergedTree = true).assertExists()
        }

        // Clicking the incoming move selects it, and the slide stays the presented one.
        val moveIn = controller.ref("s1", "title").trackId
        onNodeWithTag("ciacola-doc-track-bar-$moveIn", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(moveIn, (controller.selection as DocumentTimelineSelection.Track).trackId)
        assertEquals("s2", controller.currentPresentedSlideId)
        assertEquals("title", controller.highlightedNodeId)
        onNodeWithTag("ciacola-doc-track-bar-$moveIn", useUnmergedTree = true).assertExists()
    }
}
