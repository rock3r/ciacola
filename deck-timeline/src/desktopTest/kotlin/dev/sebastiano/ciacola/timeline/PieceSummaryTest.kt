package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** The Pieces line in the Animate pane says how many pieces there are and whether they wait for each other. */
@OptIn(ExperimentalTestApi::class)
class PieceSummaryTest {

    private val frame = FrameSpec(0.0, 0.0, 600.0, 400.0)

    /** Two series with three values each. */
    private fun chart(build: Build, type: ChartType = ChartType.Bar) = NodeSpec(
        id = "node",
        frame = frame,
        chart = ChartPayload(
            type = type,
            categories = listOf("A", "B", "C"),
            series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(3.0, 2.0, 1.0))),
        ),
        builds = listOf(build),
    )

    private fun table(build: Build) =
        NodeSpec(id = "node", frame = frame, table = TablePayload(rows = listOf(listOf("a", "b"), listOf("c", "d"))), builds = listOf(build))

    private fun enter(by: DeliveryBy, stagger: Stagger? = null) =
        Build.Enter(beat = 1, effect = "dissolve", by = by, durationMs = 300, stagger = stagger)

    /** Appear as Studio adds it: it takes no time. */
    private fun appear(by: DeliveryBy, stagger: Stagger? = null) =
        Build.Enter(beat = 1, effect = "appear", by = by, durationMs = 0, stagger = stagger)

    private fun assertSummary(expected: String, node: NodeSpec) = runComposeUiTest {
        val controller = TimelineFixtures.controller(
            DeckDocument(
                id = "pieces",
                title = "Pieces",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(SlideSpec(id = "s", beats = List(2) { BeatSpec() }, nodes = listOf(node))),
            ),
        )
        controller.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        controller.selectTrack(
            controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single().trackId,
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-fragment-summary", useUnmergedTree = true).assertTextEquals(expected)
    }

    @Test
    fun `the axes are not one of the series`() = assertSummary("2 series · one after another", chart(enter(DeliveryBy.Series)))

    @Test
    fun `the axes are not one of the sets`() = assertSummary("3 sets · one after another", chart(enter(DeliveryBy.Set)))

    @Test
    fun `the axes are not one of the values that leave`() = assertSummary(
        "6 pieces · one after another",
        chart(Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.ElementInSeries, durationMs = 300)),
    )

    @Test
    fun `the axes do not count with a stagger`() =
        assertSummary("2 series · 40ms cascade", chart(enter(DeliveryBy.Series, Stagger(ms = 40))))

    @Test
    fun `a pie counts its wedges`() = assertSummary("3 sets · one after another", chart(enter(DeliveryBy.Set), ChartType.Pie))

    @Test
    fun `chart pieces that appear in no time come together`() = assertSummary("2 series · together", chart(appear(DeliveryBy.Series)))

    @Test
    fun `table rows that appear in no time come together`() = assertSummary("2 rows · together", table(appear(DeliveryBy.Row)))

    @Test
    fun `table rows that appear with a stagger keep it`() =
        assertSummary("2 rows · 40ms cascade", table(appear(DeliveryBy.Row, Stagger(ms = 40))))

    private fun typed(
        by: DeliveryBy,
        stagger: Stagger? = null,
        durationMs: Int? = null,
        effect: String = "keyboard",
        value: String = "one two",
    ) = NodeSpec(
        id = "node",
        frame = frame,
        text = TextPayload(value = RichTextValue.Plain(value)),
        builds = listOf(Build.Enter(beat = 1, effect = effect, by = by, durationMs = durationMs, stagger = stagger)),
    )

    @Test
    fun `whole text that is typed counts its characters`() =
        assertSummary("3 characters · one after another", typed(DeliveryBy.Whole, value = "abc"))

    @Test
    fun `one typed character has nothing to wait for`() = assertSummary("1 character · together", typed(DeliveryBy.Whole, value = "a"))

    @Test
    fun `characters that are typed come one after another`() =
        assertSummary("3 characters · one after another", typed(DeliveryBy.Character, durationMs = 300, value = "abc"))

    @Test
    fun `words that are typed come one after another`() =
        assertSummary("2 words · one after another", typed(DeliveryBy.Word, durationMs = 300))

    @Test
    fun `typing with a total time still sets its own gaps`() =
        assertSummary("2 words · one after another", typed(DeliveryBy.Word, Stagger(totalMs = 600), durationMs = 300))

    @Test
    fun `typing with a stagger uses it`() =
        assertSummary("3 characters · 40ms cascade", typed(DeliveryBy.Whole, Stagger(ms = 40), value = "abc"))

    @Test
    fun `typing that fits a duration does not use the stagger`() =
        assertSummary("3 characters · one after another", typed(DeliveryBy.Whole, Stagger(ms = 40), durationMs = 900, value = "abc"))

    @Test
    fun `characters of another effect still come together`() =
        assertSummary("3 characters · together", typed(DeliveryBy.Character, durationMs = 300, effect = "dissolve", value = "abc"))

    @Test
    fun `an element with the id axes still counts`() = assertSummary(
        "2 elements · together",
        NodeSpec(
            id = "node",
            frame = frame,
            stack = ContainerPayload(
                children = listOf("axes", "two").map { NodeSpec(id = it, text = TextPayload(value = RichTextValue.Plain(it))) },
            ),
            builds = listOf(enter(DeliveryBy.Child)),
        ),
    )
}
