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
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An animation that plays whole has no stagger controls. So a stagger from when it played in pieces
 * must not change how it plays, or make the deck check report it.
 */
@OptIn(ExperimentalTestApi::class)
class WholeBuildStaggerTest {

    private fun chart(build: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(0.0, 0.0, 600.0, 400.0),
        chart = ChartPayload(
            type = ChartType.Bar,
            categories = listOf("A", "B", "C"),
            series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(3.0, 2.0, 1.0))),
        ),
        builds = listOf(build),
    )

    private fun text(build: Build) = NodeSpec(
        id = "n",
        frame = FrameSpec(0.0, 0.0, 800.0, 80.0),
        text = TextPayload(RichTextValue.Plain("one two three")),
        builds = listOf(build),
    )

    private fun controller(node: NodeSpec) = TimelineFixtures.controller(
        DeckDocument(
            id = "whole",
            title = "Whole",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        ),
    )

    private fun DocumentTimelineController.ref() =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single()

    private fun DocumentTimelineController.enter() = store.document.slides.single().nodes.single().builds.single() as Build.Enter

    private fun DocumentTimelineController.reports(code: String) = DeckDocumentCodec.validate(store.document).any { it.code == code }

    private fun ComposeUiTest.inspect(node: NodeSpec): DocumentTimelineController {
        val c = controller(node)
        c.updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
        c.selectTrack(c.ref().trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = c) }
            }
        }
        waitForIdle()
        return c
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    /** Picks [unit] in "Deliver by", which is a menu when it has many units. */
    private fun ComposeUiTest.deliverBy(unit: String) {
        val tag = "ciacola-track-by-$unit"
        if (onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) click("ciacola-track-by-menu")
        click(tag)
    }

    private fun ComposeUiTest.pickEffect(id: String) {
        click("ciacola-track-effect")
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput(id)
        waitForIdle()
        click("ciacola-effect-browser-enter-$id")
    }

    @Test
    fun `a chart that plays whole again drops a reverse without a gap`() = runComposeUiTest {
        val c = inspect(chart(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series, stagger = Stagger(reverse = true))))
        assertFalse(c.reports("STAGGER_REVERSE_NO_SPREAD"), "the pieces of a chart have a gap of their own")
        val before = c.store.document

        deliverBy("whole")

        assertEquals(DeliveryBy.Whole, c.enter().by)
        assertNull(c.enter().stagger)
        assertFalse(c.reports("STAGGER_REVERSE_NO_SPREAD"))
        runOnIdle { c.store.undo() }
        assertEquals(before, c.store.document, "one undo step")
    }

    @Test
    fun `a whole animation keeps the gap and the order for its next pieces`() = runComposeUiTest {
        val stagger = Stagger(ms = 90, order = StaggerOrder.TopToBottom, reverse = true)
        val c = inspect(text(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Word, stagger = stagger)))
        deliverBy("whole")
        assertEquals(DeliveryBy.Whole, c.enter().by)
        assertEquals(stagger, c.enter().stagger)
    }

    @Test
    fun `typing that plays whole again uses the typing speed`() = runComposeUiTest {
        val expected = controller(text(Build.Enter(beat = 1, effect = "keyboard"))).ref().trackPlan.durationMs
        val c = inspect(text(Build.Enter(beat = 1, effect = "keyboard", by = DeliveryBy.Word, stagger = Stagger(ms = 400))))
        deliverBy("whole")
        assertEquals(DeliveryBy.Whole, c.enter().by)
        assertNull(c.enter().stagger)
        assertEquals(expected, c.ref().trackPlan.durationMs)
    }

    @Test
    fun `a whole animation that becomes typing uses the typing speed`() = runComposeUiTest {
        val expected = controller(text(Build.Enter(beat = 1, effect = "keyboard"))).ref().trackPlan.durationMs
        val c = inspect(text(Build.Enter(beat = 1, effect = "dissolve", stagger = Stagger(ms = 400))))
        pickEffect("keyboard")
        assertEquals("keyboard", c.enter().effect)
        assertNull(c.enter().stagger)
        assertEquals(expected, c.ref().trackPlan.durationMs)
    }

    /** Whole typing fits into its duration also with a spring. Any other animation with a spring takes its own time. */
    private val typingWithASpring =
        Build.Enter(beat = 1, effect = "keyboard", durationMs = 1500, curve = Curve.Spring(damping = 0.7, stiffness = 300.0))

    @Test
    fun `typing with a spring that becomes another effect drops its duration`() = runComposeUiTest {
        val c = inspect(text(typingWithASpring))
        pickEffect("dissolve")
        assertEquals("dissolve", c.enter().effect)
        assertNull(c.enter().durationMs)
        assertTrue(c.enter().curve is Curve.Spring)
        assertFalse(c.reports("DURATION_WITH_SPRING"))
    }

    @Test
    fun `typing with a spring that plays in pieces drops its duration`() = runComposeUiTest {
        val c = inspect(text(typingWithASpring))
        deliverBy("word")
        assertEquals(DeliveryBy.Word, c.enter().by)
        assertNull(c.enter().durationMs)
        assertFalse(c.reports("DURATION_WITH_SPRING"))
    }

    private fun ComposeUiTest.turnIntoChange() {
        click("ciacola-track-effect")
        click("ciacola-effect-browser-to-change")
    }

    private fun DocumentTimelineController.change() = store.document.slides.single().nodes.single().builds.single() as Build.Change

    @Test
    fun `typing with a spring that becomes a Change drops its duration`() = runComposeUiTest {
        val c = inspect(text(typingWithASpring))
        assertFalse(c.reports("DURATION_WITH_SPRING"), "typing fits into its duration")
        turnIntoChange()
        assertEquals(typingWithASpring.curve, c.change().curve)
        assertNull(c.change().durationMs)
        assertFalse(c.reports("DURATION_WITH_SPRING"))
    }

    @Test
    fun `typing without a spring that becomes a Change keeps its duration`() = runComposeUiTest {
        val c = inspect(text(typingWithASpring.copy(curve = Curve.EaseOut)))
        turnIntoChange()
        assertEquals(Curve.EaseOut, c.change().curve)
        assertEquals(1500, c.change().durationMs)
    }
}
