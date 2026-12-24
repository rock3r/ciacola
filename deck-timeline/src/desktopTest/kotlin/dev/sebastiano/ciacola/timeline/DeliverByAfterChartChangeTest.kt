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
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A chart can change its type on a step. An animation after that step plays on the new type, so
 * "Deliver by" offers what the new type can be split into, and the unit stays when the new type has it.
 */
@OptIn(ExperimentalTestApi::class)
class DeliverByAfterChartChangeTest {

    private fun chart(id: String, first: ChartType, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 600.0, 400.0),
        chart = ChartPayload(
            type = first,
            categories = listOf("A", "B", "C"),
            series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(3.0, 2.0, 1.0))),
        ),
        builds = builds.toList(),
    )

    private fun changeTo(type: String) = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("chart") { put("type", type) } })

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "deliver",
        title = "Deliver",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = nodes.toList())),
    )

    private fun DeckDocument.exitOf(id: String) = slides.single().nodes.first { it.id == id }.builds.filterIsInstance<Build.Exit>().single()

    private val exit = Build.Exit(beat = 2, effect = "dissolve")
    private val exitBySeries = exit.copy(by = DeliveryBy.Series, stagger = Stagger(ms = 90))

    private fun ComposeUiTest.inspectExit(document: DeckDocument): DocumentTimelineController {
        val controller = TimelineFixtures.controller(document)
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 2)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.buildIndex == 1 }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.shows(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Whether the menu, or the segments when there are few units, has [unit]. */
    private fun ComposeUiTest.offers(unit: String): Boolean {
        if (!shows("ciacola-track-by-whole") && shows("ciacola-track-by-menu")) {
            onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).performClick()
            waitForIdle()
        }
        assertTrue(shows("ciacola-track-by-whole"), "Deliver by is open")
        return shows("ciacola-track-by-$unit")
    }

    @Test
    fun aBarChartThatBecameAPieIsNotDeliveredBySeries() = runComposeUiTest {
        inspectExit(deck(chart("chart", ChartType.Bar, changeTo("pie"), exit)))
        assertFalse(offers("series"), "a pie has one series")
        assertTrue(offers("set"), "a pie leaves wedge by wedge")
    }

    @Test
    fun aPieThatBecameABarChartIsDeliveredBySeries() = runComposeUiTest {
        inspectExit(deck(chart("chart", ChartType.Pie, changeTo("bar"), exit)))
        assertTrue(offers("series"))
    }

    @Test
    fun anotherEffectKeepsTheSeriesOfAPieThatBecameABarChart() = runComposeUiTest {
        val controller = inspectExit(deck(chart("chart", ChartType.Pie, changeTo("bar"), exitBySeries)))
        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput("zoom")
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-exit-zoom", useUnmergedTree = true).performClick()
        waitForIdle()
        val next = controller.store.document.exitOf("chart")
        assertEquals("zoom", next.effect)
        assertEquals(DeliveryBy.Series, next.by)
        assertEquals(90, assertIs<Stagger>(next.stagger).ms)
    }

    @Test
    fun aPastedAnimationIsDeliveredByWhatTheChartIsOnItsStep() {
        fun pastedOnto(target: NodeSpec): DeliveryBy {
            val document = deck(chart("source", ChartType.Bar, exitBySeries), target)
            val copied = CopiedBuilds("s", "source", listOf(exitBySeries))
            return DocumentTimelineBuildClipboard.paste(document, "s", target.id, copied).first.exitOf(target.id).by
        }
        assertEquals(DeliveryBy.Series, pastedOnto(chart("target", ChartType.Pie, changeTo("bar"))))
        assertEquals(DeliveryBy.Whole, pastedOnto(chart("target", ChartType.Bar, changeTo("pie"))))
    }
}
