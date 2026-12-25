package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.SpecimenTrackOverride
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A specimen says in its code on which step each of its tracks plays. The deck has no `beat` for such a track,
 * and still the track has to move along when a step is added before it or an earlier step goes.
 */
@OptIn(ExperimentalTestApi::class)
class DeclaredSpecimenStepsTest {

    private val specimens = deckSpecimens {
        specimen("grower", "Grower") {
            track(name = "first", beat = 0, durationMs = 300)
            track(name = "grow", beat = 1, durationMs = 300)
            track(name = "late", beat = 2, durationMs = 300)
            content {}
        }
        specimen("closer", "Closer") {
            track(name = "close", beat = 2, durationMs = 300)
            content {}
        }
    }

    private fun specimen(id: String, ref: String, vararg tracks: Pair<String, SpecimenTrackOverride>, builds: List<Build> = emptyList()) =
        NodeSpec(
            id = id,
            frame = FrameSpec(1100.0, 200.0, 400.0, 300.0),
            specimen = SpecimenPayload(ref = ref, tracks = tracks.toMap()),
            builds = builds,
        )

    private fun text(id: String, vararg builds: Build) =
        NodeSpec(id = id, frame = FrameSpec(100.0, 100.0, 400.0, 80.0), text = TextPayload(value = RichTextValue.Plain(id)), builds = builds.toList())

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 200)

    private fun on(beat: Int) = SpecimenTrackOverride(beat = beat)

    private fun steps(count: Int) = List(count) { BeatSpec() }

    private fun deck(beats: List<BeatSpec>, vararg nodes: NodeSpec, more: List<SlideSpec> = emptyList()) = DeckDocument(
        id = "declared-steps",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(SlideSpec(id = "s", beats = beats, nodes = nodes.toList())) + more,
    )

    private fun controller(document: DeckDocument) =
        DocumentTimelineController(store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded), specimens = specimens)

    private fun DocumentTimelineController.slide(id: String = "s") = store.document.slides.single { it.id == id }

    private fun SlideSpec.tracks(nodeId: String = "sp"): Map<String, SpecimenTrackOverride> {
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == nodeId) it else find(it.children) }
        return checkNotNull(find(nodes)?.specimen).tracks
    }

    /** The specimen tracks that play on each step of the slide. */
    private fun DocumentTimelineController.played(): List<Set<String>> = slide().beats.indices.map { step ->
        SegmentPlanner.planSegment(store.document, "s", step, specimens = specimens).tracks
            .filter { it.kind == TrackKind.SpecimenTrack }
            .mapNotNullTo(LinkedHashSet<String>()) { it.buildId }
    }

    @Test
    fun `a step added in the middle moves the tracks that are declared after it`() {
        val before = deck(steps(3), specimen("sp", "grower"))
        val controller = controller(before)
        assertEquals(listOf(setOf("first"), setOf("grow"), setOf("late")), controller.played())

        assertTrue(controller.insertBeat("s", 1))
        assertEquals(listOf(setOf("first"), emptySet(), setOf("grow"), setOf("late")), controller.played())
        assertEquals(mapOf("grow" to on(2), "late" to on(3)), controller.slide().tracks(), "nothing is written for the track that stays")

        controller.store.undo()
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `an entry with only a duration keeps it when its track moves`() {
        val sized = arrayOf("grow" to SpecimenTrackOverride(durationMs = 900), "first" to SpecimenTrackOverride(delayMs = 40))
        val controller = controller(deck(steps(3), specimen("sp", "grower", *sized)))
        assertTrue(controller.insertBeat("s", 1))
        assertEquals(
            mapOf("grow" to SpecimenTrackOverride(beat = 2, durationMs = 900), "first" to SpecimenTrackOverride(delayMs = 40), "late" to on(3)),
            controller.slide().tracks(),
        )
    }

    @Test
    fun `a step added at the end writes nothing, and the track that is declared there plays on it`() {
        val before = deck(steps(2), specimen("sp", "grower"))
        val controller = controller(before)
        assertTrue(controller.insertBeat("s", 2))
        assertEquals(before.slides.single().nodes, controller.slide().nodes)
        assertEquals(listOf(setOf("first"), setOf("grow"), setOf("late")), controller.played())
    }

    @Test
    fun `a track declared on a deleted step plays on the step before, like one with a beat in the deck`() {
        val controller = controller(deck(steps(3), specimen("sp", "grower")))
        assertTrue(controller.deleteBeat("s", 1))
        assertEquals(listOf(setOf("first", "grow"), setOf("late")), controller.played())
        assertEquals(mapOf("grow" to on(0), "late" to on(1)), controller.slide().tracks())
    }

    @Test
    fun `a merged step takes its auto-advance and manual delays as for tracks with a beat in the deck`() {
        val beats = listOf(
            BeatSpec(),
            BeatSpec(),
            BeatSpec(autoAdvanceMs = 500, stagger = Stagger(manual = mapOf("closer" to 120, "both" to 80))),
        )
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200)
        // "closer" animates only on the deleted step. "both" already has a track on the step before.
        fun deleted(vararg nodes: NodeSpec) = controller(deck(beats, text("title", enter(1)), *nodes)).also { assertTrue(it.deleteBeat("s", 2)) }.slide().beats
        val written = deleted(
            specimen("closer", "closer", "close" to on(2)),
            specimen("both", "grower", "grow" to on(1), "late" to on(2), builds = listOf(pulse)),
        )
        val declared = deleted(specimen("closer", "closer"), specimen("both", "grower", builds = listOf(pulse)))
        assertEquals(500, written[1].autoAdvanceMs)
        assertEquals(mapOf("closer" to 120), written[1].stagger?.manual)
        assertEquals(written, declared)
        // Without a build on the deleted step, only the declared track says that the deleted step animated.
        assertEquals(500, deleted(specimen("closer", "closer"))[1].autoAdvanceMs)
    }

    @Test
    fun `a track of a specimen that is not on the slide yet does not count for a merged step`() {
        val beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec())
        fun merged(node: NodeSpec): BeatSpec {
            val controller = controller(deck(beats, text("title", enter(1)), node))
            assertTrue(controller.deleteBeat("s", 2))
            return controller.slide().beats[1]
        }
        val hidden = NodeSpec(
            id = "stack",
            frame = FrameSpec(0.0, 0.0, 800.0, 600.0),
            stack = ContainerPayload(children = listOf(specimen("closer", "closer"))),
            builds = listOf(enter(3)),
        )
        // "close" is declared on the deleted step, but the specimen enters on the step after it.
        assertEquals(null, merged(specimen("closer", "closer", builds = listOf(enter(3)))).autoAdvanceMs)
        assertEquals(null, merged(specimen("closer", "closer", "close" to on(2), builds = listOf(enter(3)))).autoAdvanceMs)
        assertEquals(null, merged(hidden).autoAdvanceMs)
        assertEquals(500, merged(specimen("closer", "closer", builds = listOf(enter(2)))).autoAdvanceMs)
    }

    @Test
    fun `an element that enters on the merged step keeps its delay, although a track is declared before`() {
        val beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("sp" to 80))))
        // "grow" is declared on step 1, where the specimen is not on the slide yet.
        val controller = controller(deck(beats, text("title", enter(1)), specimen("sp", "grower", builds = listOf(enter(2)))))
        assertTrue(controller.deleteBeat("s", 2))
        assertEquals(mapOf("sp" to 80), controller.slide().beats[1].stagger?.manual)
    }

    @Test
    fun `a specimen in a container moves too`() {
        val stack = NodeSpec(id = "stack", frame = FrameSpec(0.0, 0.0, 800.0, 600.0), stack = ContainerPayload(children = listOf(specimen("sp", "grower"))))
        val controller = controller(deck(steps(3), stack))
        assertTrue(controller.insertBeat("s", 1))
        assertEquals(mapOf("grow" to on(2), "late" to on(3)), controller.slide().tracks())
    }

    @Test
    fun `a specimen that is not in the registry stays as it is`() {
        val before = deck(steps(3), specimen("sp", "gone", "grow" to SpecimenTrackOverride(durationMs = 900)))
        val controller = controller(before)
        assertTrue(controller.insertBeat("s", 1))
        assertEquals(before.slides.single().nodes, controller.slide().nodes)
    }

    @Test
    fun `a return slide keeps its override and shows the moved tracks finished`() {
        val patch = buildJsonObject {
            putJsonObject("specimen") { putJsonObject("tracks") { putJsonObject("grow") { put("durationMs", 700) } } }
        }
        val back = SlideSpec(id = "back", reprise = "s", overrides = mapOf("sp" to patch))
        val controller = controller(deck(steps(3), specimen("sp", "grower"), more = listOf(back)))
        assertTrue(controller.insertBeat("s", 1))

        assertEquals(back, controller.slide("back"))
        val shown = ZoomNavigation.resolveReprise(back, controller.store.document.slides.associateBy { it.id })
        assertEquals(3, shown.settledFromBeat)
        assertEquals(mapOf("grow" to SpecimenTrackOverride(beat = 2, durationMs = 700), "late" to on(3)), shown.tracks())
    }

    @Test
    fun `a copied slide keeps the moved steps, and moves its own`() {
        val controller = controller(deck(steps(3), specimen("sp", "grower")))
        assertTrue(controller.insertBeat("s", 1))
        var copyId = ""
        assertTrue(controller.store.edit("Duplicate slide") { doc -> DeckSlideEdits.duplicateSlide(doc, "s").also { copyId = it.second }.first })
        val moved = mapOf("grow" to on(2), "late" to on(3))
        fun copied() = checkNotNull(controller.slide(copyId).nodes.single().specimen).tracks
        assertEquals(moved, copied())

        assertTrue(controller.insertBeat(copyId, 1))
        assertEquals(mapOf("grow" to on(3), "late" to on(4)), copied())
        assertEquals(moved, controller.slide().tracks())
    }

    /** Picks [start] in the Start row for the animation of element "b". */
    private fun pickStart(document: DeckDocument, start: String, check: (DocumentTimelineController) -> Unit) = runComposeUiTest {
        val controller = controller(document)
        val beat = document.slides.first().nodes.single { it.id == "b" }.builds.single().beat
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = beat)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single { it.nodeId == "b" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-track-start-$start", useUnmergedTree = true).performClick()
        waitForIdle()
        runOnIdle { check(controller) }
    }

    @Test
    fun `on click moves the tracks after the new step and leaves those on the split one`() =
        pickStart(deck(steps(3), text("a", enter(1)), text("b", enter(1)), specimen("sp", "grower")), "onclick") { controller ->
            assertEquals(4, controller.slide().beats.size)
            assertEquals(mapOf("late" to on(3)), controller.slide().tracks())
            assertEquals(listOf(setOf("first"), setOf("grow"), emptySet(), setOf("late")), controller.played())
        }

    @Test
    fun `with previous takes the tracks of the merged step along`() =
        pickStart(deck(steps(3), text("a", enter(1)), text("b", enter(2)), specimen("sp", "grower")), "withprevious") { controller ->
            assertEquals(2, controller.slide().beats.size)
            assertEquals(mapOf("late" to on(1)), controller.slide().tracks())
            assertEquals(listOf(setOf("first"), setOf("grow", "late")), controller.played())
        }
}
