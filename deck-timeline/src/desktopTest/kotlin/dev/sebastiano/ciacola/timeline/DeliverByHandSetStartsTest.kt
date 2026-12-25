package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Deliver by" cuts an element into other pieces. The starts that the author gave the old pieces by hand
 * name pieces that are gone, or by chance a different piece, so they go. So do the starts of a chart on
 * the steps where it no longer plays, also when another effect is what ends its delivery step by step.
 */
@OptIn(ExperimentalTestApi::class)
class DeliverByHandSetStartsTest {

    private fun deck(steps: List<BeatSpec>, vararg nodes: NodeSpec) = DeckDocument(
        id = "deliver",
        title = "Deliver",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", beats = steps, nodes = nodes.toList())),
    )

    private fun text(id: String, vararg builds: Build) =
        NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 600.0, 120.0), text = TextPayload(RichTextValue.Plain("a cat")), builds = builds.toList())

    private fun DeckDocument.buildsOf(id: String) = slides.single().nodes.first { it.id == id }.builds

    /** The Animate pane on the first animation of [nodeId], narrow enough that Deliver by is a menu. */
    private fun ComposeUiTest.inspectFirstAnimation(document: DeckDocument, nodeId: String): DocumentTimelineController {
        val controller = TimelineFixtures.controller(document)
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == nodeId && it.buildIndex == 0 }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.deliverBy(unit: String) {
        if (onAllNodesWithTag("ciacola-track-by-$unit", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).performClick()
            waitForIdle()
        }
        onNodeWithTag("ciacola-track-by-$unit", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun `other pieces do not get the starts of the old ones`() = runComposeUiTest {
        val byWord = Stagger(ms = 40, manual = mapOf("a#0" to 700, "cat#0" to 900))
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Word, stagger = byWord, durationMs = 300)
        val exit = Build.Exit(beat = 2, effect = "dissolve", by = DeliveryBy.Word, stagger = byWord)
        val before = deck(List(3) { BeatSpec() }, text("title", enter, exit), text("other", enter))
        fun DeckDocument.pieceStarts() = SegmentPlanner.planSegment(this, "s", 1).tracks.first { it.nodeId == "title" }.pieces!!.slots
            .associate { it.address to it.startMs }
        assertEquals(mapOf("a#0" to 700, "cat#0" to 900), before.pieceStarts(), "both words are placed by hand")

        val controller = inspectFirstAnimation(before, "title")
        deliverBy("word")
        assertEquals(before, controller.store.document, "the unit it has already changes nothing")

        deliverBy("character")
        val after = controller.store.document
        assertEquals(0, after.pieceStarts()["a#0"], "the letter a is not the word a")
        assertEquals(listOf(enter.copy(by = DeliveryBy.Character, stagger = Stagger(ms = 40)), exit), after.buildsOf("title"))
        assertEquals(before.buildsOf("other"), after.buildsOf("other"))

        controller.store.undo()
        assertEquals(before, controller.store.document)
    }

    private fun starts(vararg starts: Pair<String, Int>) = BeatSpec(stagger = Stagger(manual = mapOf(*starts)))

    /** `chart` builds in on steps 1, 2 and 3, with a hand-set start on the first two. `other` enters on step 2. */
    private fun chartOverSteps(): DeckDocument {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300)
        val chart = NodeSpec(
            id = "chart",
            frame = FrameSpec(0.0, 0.0, 600.0, 400.0),
            chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(enter),
        )
        return deck(listOf(BeatSpec(), starts("chart" to 200), starts("chart" to 350, "other" to 90), BeatSpec()), chart, text("other", enter.copy(beat = 2, by = DeliveryBy.Whole, perBeat = false)))
    }

    @Test
    fun `a chart that built in over several steps enters once as an object`() = runComposeUiTest {
        val before = chartOverSteps()
        fun DeckDocument.stepsOfChart() = (0..3).filter { step -> SegmentPlanner.planSegment(this, "s", step).tracks.any { it.nodeId == "chart" } }
        assertEquals(listOf(1, 2, 3), before.stepsOfChart())

        val controller = inspectFirstAnimation(before, "chart")
        deliverBy("whole")
        val after = controller.store.document
        assertEquals(listOf(1), after.stepsOfChart())
        assertEquals(emptyList(), DeckDocumentCodec.validate(after).filter { it.code.startsWith("BUILD_PER_BEAT") })
        assertEquals(listOf(BeatSpec(), starts("chart" to 200), starts("other" to 90), BeatSpec()), after.slides.single().beats)

        controller.store.undo()
        assertEquals(before, controller.store.document)
    }

    @Test
    fun `another effect keeps the starts of the steps where the chart still plays`() = runComposeUiTest {
        val before = chartOverSteps()
        val controller = inspectFirstAnimation(before, "chart")
        fun click(tag: String) {
            onNodeWithTag(tag, useUnmergedTree = true).performClick()
            waitForIdle()
        }
        /** The starts on each step after [choose] picks something in the effect browser, which one Undo takes back. */
        fun startsAfter(choose: () -> Unit): List<Map<String, Int>> {
            click("ciacola-track-effect")
            choose()
            val after = controller.store.document
            assertNotEquals(before.buildsOf("chart"), after.buildsOf("chart"))
            controller.store.undo()
            waitForIdle()
            assertEquals(before, controller.store.document)
            return after.slides.single().beats.map { it.stagger?.manual.orEmpty() }
        }
        fun pick(kind: String, effect: String) = startsAfter {
            click("ciacola-effect-browser-group-$kind")
            onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput(effect)
            waitForIdle()
            click("ciacola-effect-browser-$kind-$effect")
        }

        val firstStepOnly = listOf(emptyMap(), mapOf("chart" to 200), mapOf("other" to 90), emptyMap())
        assertEquals(
            mapOf(
                "an effect that splits the chart" to before.slides.single().beats.map { it.stagger?.manual.orEmpty() },
                "an effect that keeps it whole" to firstStepOnly,
                "an exit" to firstStepOnly,
                "an emphasis" to firstStepOnly,
                "a change" to firstStepOnly,
            ),
            mapOf(
                "an effect that splits the chart" to pick("enter", "zoom"),
                "an effect that keeps it whole" to pick("enter", "trace"),
                "an exit" to pick("exit", "dissolve"),
                "an emphasis" to pick("emphasis", "pulse"),
                "a change" to startsAfter { click("ciacola-effect-browser-to-change") },
            ),
        )
    }

    @Test
    fun `an element that waited for the chart on a later step does not jump to an old start`() = runComposeUiTest {
        // The start of `other` on step 2 does not count: it waits for the bar that the chart shows there.
        val before = chartOverSteps().let { deck ->
            deck.copy(
                slides = deck.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map { node ->
                            if (node.id == "other") node.copy(builds = node.builds.map { (it as Build.Enter).copy(after = "chart") }) else node
                        },
                    )
                },
            )
        }
        fun DeckDocument.startOfOther() = SegmentPlanner.planSegment(this, "s", 2).tracks.single { it.nodeId == "other" }.startMs
        assertEquals(650, before.startOfOther())

        val controller = inspectFirstAnimation(before, "chart")
        deliverBy("whole")
        assertEquals(0, controller.store.document.startOfOther())

        controller.store.undo()
        assertEquals(before, controller.store.document)
    }
}
