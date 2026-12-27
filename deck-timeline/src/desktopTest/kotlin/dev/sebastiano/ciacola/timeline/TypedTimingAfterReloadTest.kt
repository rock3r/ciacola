package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A reload of the deck file while a time is being typed: the time goes to the animation or the Build Step it
 * was typed for, wherever that is now, and nowhere when the reload removed it.
 */
@OptIn(ExperimentalTestApi::class)
class TypedTimingAfterReloadTest {

    private val stageFocus = FocusRequester()

    private val enter = Build.Enter(beat = 1, effect = "fadeMove", delayMs = 10, durationMs = 300)
    private val pulse = Build.Emphasis(beat = 2, effect = "pulse", delayMs = 20, durationMs = 400)
    private val exit = Build.Exit(beat = 2, effect = "dissolve", delayMs = 30, durationMs = 500)
    private val shake = Build.Emphasis(beat = 1, effect = "shake", delayMs = 40, durationMs = 600)

    private fun DeckDocument.withSlide(edit: (SlideSpec) -> SlideSpec): DeckDocument =
        copy(slides = slides.map { if (it.id == "s001") edit(it) else it })

    private fun DeckDocument.withBuilds(vararg builds: Build): DeckDocument = withSlide { slide ->
        slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds.toList()) else it })
    }

    private val deck = TimelineFixtures.deck()
        .withSlide { it.copy(beats = listOf(BeatSpec(), BeatSpec(notes = "first"), BeatSpec(notes = "second"), BeatSpec(notes = "third"))) }
        .withBuilds(enter, pulse, exit)

    private fun addStepBefore(doc: DeckDocument) = DeckStructureEdits.insertBeat(doc, "s001", 1, DeckSpecimenRegistry.Empty)

    private fun removeStepBefore(doc: DeckDocument) = DeckStructureEdits.deleteBeat(doc, "s001", 1, DeckSpecimenRegistry.Empty)

    private fun removeOwnStep(doc: DeckDocument) = doc.withBuilds(enter).withSlide { it.copy(beats = it.beats - it.beats[2]) }

    /** Types [text] in [field] after [select], reloads the deck as [reload] leaves it, and leaves the field. */
    private fun ComposeUiTest.typeThenReload(
        field: String,
        text: String,
        select: DocumentTimelineController.() -> Unit,
        reload: (DeckDocument) -> DeckDocument,
        replanned: Boolean = true,
    ): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deck)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 2)
        controller.select()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    Box(Modifier.size(40.dp).focusRequester(stageFocus).focusable())
                    Box(Modifier.size(360.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$field").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$field").performTextInput(text)
        waitForIdle()
        runOnIdle {
            controller.store.applyExternalChange(reload(controller.store.document))
            if (replanned) controller.refreshSnapshot()
        }
        waitForIdle()
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.row(buildIndex: Int): String =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" && it.buildIndex == buildIndex }.trackId

    private fun DocumentTimelineController.selectPulse() = selectTrack(row(1))

    private fun DocumentTimelineController.slide(): SlideSpec = store.document.slides.first { it.id == "s001" }

    /** Each animation of the text as `effect delay/duration`. */
    private fun DocumentTimelineController.times(): List<String> = slide().nodes.first { it.id == "s1:prose" }.builds.map { build ->
        val effect = when (build) {
            is Build.Enter -> build.effect
            is Build.Emphasis -> build.effect
            is Build.Exit -> build.effect
            else -> error("unexpected build")
        }
        "$effect ${build.delayMs}/${build.durationMs}"
    }

    /** Each Build Step after the first as `note stagger`. */
    private fun DocumentTimelineController.staggers(): List<String> = slide().beats.drop(1).map { "${it.notes} ${it.stagger?.ms}" }

    private fun delayAfter(reload: (DeckDocument) -> DeckDocument, vararg expected: String) = runComposeUiTest {
        assertEquals(expected.toList(), typeThenReload("track-delay", "70", { selectPulse() }, reload).times())
    }

    private fun durationAfter(reload: (DeckDocument) -> DeckDocument, vararg expected: String) = runComposeUiTest {
        assertEquals(expected.toList(), typeThenReload("track-duration", "700", { selectPulse() }, reload).times())
    }

    private fun staggerAfter(reload: (DeckDocument) -> DeckDocument, vararg expected: String) = runComposeUiTest {
        assertEquals(expected.toList(), typeThenReload("beat-stagger", "70", { selectBeatHeader("s001", 2) }, reload).staggers())
    }

    @Test
    fun `a typed delay follows its animation when one is added before it`() =
        delayAfter({ it.withBuilds(shake, enter, pulse, exit) }, "shake 40/600", "fadeMove 10/300", "pulse 70/400", "dissolve 30/500")

    @Test
    fun `a typed delay follows its animation when the one before it is removed`() =
        delayAfter({ it.withBuilds(pulse, exit) }, "pulse 70/400", "dissolve 30/500")

    @Test
    fun `a typed delay goes nowhere when its animation is removed`() =
        delayAfter({ it.withBuilds(enter, exit) }, "fadeMove 10/300", "dissolve 30/500")

    @Test
    fun `a typed delay follows its animation when the field is left before the timeline shows the reload`() = runComposeUiTest {
        val controller = typeThenReload("track-delay", "70", { selectPulse() }, { it.withBuilds(pulse, exit) }, replanned = false)
        assertEquals(listOf("pulse 70/400", "dissolve 30/500"), controller.times())
    }

    @Test
    fun `a typed duration follows its animation when one is added before it`() =
        durationAfter({ it.withBuilds(shake, enter, pulse, exit) }, "shake 40/600", "fadeMove 10/300", "pulse 20/700", "dissolve 30/500")

    @Test
    fun `a typed duration follows its animation when the one before it is removed`() =
        durationAfter({ it.withBuilds(pulse, exit) }, "pulse 20/700", "dissolve 30/500")

    @Test
    fun `a typed duration goes nowhere when its animation is removed`() =
        durationAfter({ it.withBuilds(enter, exit) }, "fadeMove 10/300", "dissolve 30/500")

    @Test
    fun `a delay typed for two animations follows both when one is added before them`() = runComposeUiTest {
        val controller = typeThenReload("multi-delay", "70", { selectAllTracks(listOf(row(1), row(2))) }, { it.withBuilds(shake, enter, pulse, exit) })
        assertEquals(listOf("shake 40/600", "fadeMove 10/300", "pulse 70/400", "dissolve 70/500"), controller.times())
    }

    @Test
    fun `a typed stagger follows its step when one is added before it`() =
        staggerAfter(::addStepBefore, "null null", "first null", "second 70", "third null")

    @Test
    fun `a typed stagger follows its step when the one before it is removed`() =
        staggerAfter(::removeStepBefore, "second 70", "third null")

    @Test
    fun `a typed stagger goes nowhere when its step is removed`() =
        staggerAfter(::removeOwnStep, "first null", "third null")
}
