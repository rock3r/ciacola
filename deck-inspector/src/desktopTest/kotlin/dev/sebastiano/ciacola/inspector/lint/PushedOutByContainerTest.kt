package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A container that zooms or moves pushes a part of its content off the slide. The check reports that only
 * when the element has a wrong place of its own.
 *
 * [zoomIn] shows the region from (1100, 500) to (1740, 860), three times as large.
 */
class PushedOutByContainerTest {

    private val outside = "STAGE_OUT_OF_BOUNDS"
    private val margin = "SAFE_AREA_BLEED"
    private val solid = Fill.Solid("#111111")
    private val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))))

    /** Inside the region of [zoomIn]. */
    private val inRegion = FrameSpec(1200.0, 600.0, 300.0, 60.0)

    /** Inside the slide, but not in the region of [zoomIn]. */
    private val elsewhere = FrameSpec(100.0, 100.0, 300.0, 60.0)

    /** Over the left side of the region of [zoomIn]. */
    private val halfInRegion = FrameSpec(1000.0, 600.0, 300.0, 60.0)

    private fun text(
        frame: FrameSpec,
        vararg builds: Build,
        color: String = "#F5F5F5",
        value: RichTextValue = RichTextValue.Plain("Label"),
    ) = NodeSpec(id = "label", frame = frame, text = TextPayload(value = value, size = 32.0, color = color), builds = builds.toList())

    private fun group(child: NodeSpec, vararg builds: Build) = NodeSpec(
        id = "group",
        frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = listOf(child)),
        builds = builds.toList(),
    )

    private fun pose(step: Int, scale: Double, x: Double, y: Double) = Build.Change(
        beat = step,
        set = buildJsonObject {
            put("scale", scale)
            putJsonObject("offset") {
                put("x", x)
                put("y", y)
            }
        },
    )

    private fun zoomIn(step: Int) = pose(step, 3.0, -3300.0, -1500.0)

    private fun zoomOut(step: Int) = pose(step, 1.0, 0.0, 0.0)

    private fun moveTo(step: Int, x: Double) =
        Build.Change(beat = step, set = buildJsonObject { putJsonObject("frame") { put("x", x) } })

    private fun appears(step: Int) = Build.Enter(beat = step, effect = "appear")

    private fun deck(node: NodeSpec, steps: Int, background: Fill = solid) = DeckDocument(
        id = "pushed-out",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
        slides = listOf(SlideSpec(id = "s", background = background, beats = List(steps) { BeatSpec() }, nodes = listOf(node))),
    )

    private fun check(node: NodeSpec, steps: Int, background: Fill = solid): List<DocumentLintIssue> =
        runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(deck(node, steps, background)).issues } }

    /** The steps, from 0, on which the label has a finding with one of [codes]. */
    private fun stepsWith(vararg codes: String, node: NodeSpec, steps: Int, background: Fill = solid): List<Int> =
        check(node, steps, background).filter { it.code in codes && it.nodeId == "label" }.map { it.beatIndex }.sorted()

    @Test
    fun `an element that a zoom pushes off the slide is not reported`() {
        for (frame in listOf(elsewhere, halfInRegion, inRegion)) {
            assertEquals(emptyList(), stepsWith(outside, margin, node = group(text(frame), zoomIn(1), zoomOut(2)), steps = 3), "$frame")
        }
    }

    @Test
    fun `an element that a zoom puts in the safe margin is not reported`() {
        // The zoom draws it from x 3 to 903.
        val label = text(FrameSpec(1101.0, 600.0, 300.0, 60.0))
        assertEquals(emptyList(), stepsWith(outside, margin, node = group(label, zoomIn(1)), steps = 2))
    }

    @Test
    fun `an element is not reported when its group moves without a zoom`() {
        assertEquals(emptyList(), stepsWith(outside, node = group(text(elsewhere), pose(1, 1.0, -1920.0, 0.0)), steps = 2))
        assertEquals(emptyList(), stepsWith(outside, node = group(text(elsewhere), moveTo(1, -300.0)), steps = 2))
    }

    @Test
    fun `a zoom of a container around the group counts too`() {
        val inner = group(text(elsewhere)).copy(id = "inner")
        assertEquals(emptyList(), stepsWith(outside, node = group(inner, zoomIn(1)), steps = 2))
    }

    @Test
    fun `a slide can start with the zoom`() {
        val zoomed = group(text(elsewhere), zoomOut(1)).copy(scale = ScaleValue.Uniform(3.0), offset = Vec2(-3300.0, -1500.0))
        assertEquals(emptyList(), stepsWith(outside, node = zoomed, steps = 2))
    }

    @Test
    fun `an element that no step shows inside is reported on each step`() {
        val label = text(FrameSpec(1800.0, 600.0, 300.0, 60.0))
        assertEquals(listOf(0, 1), stepsWith(outside, node = group(label, zoomIn(1)), steps = 2))
        // The same in a group that does not zoom or move.
        assertEquals(listOf(0, 1), stepsWith(outside, node = group(label), steps = 2))
    }

    @Test
    fun `an element that its own change moves outside is reported`() {
        // Without the zoom it would be outside as well.
        assertEquals(listOf(1), stepsWith(outside, node = group(text(inRegion, moveTo(1, 1800.0)), zoomIn(1)), steps = 2))
        // The zoom showed it, and then it moved out of the region, to a place that is inside the whole slide.
        assertEquals(listOf(2), stepsWith(outside, node = group(text(inRegion, moveTo(2, 200.0)), zoomIn(1)), steps = 3))
        // Its group has no build at all.
        assertEquals(listOf(1), stepsWith(outside, node = group(text(inRegion, moveTo(1, 1800.0))), steps = 2))
    }

    @Test
    fun `an element that appears outside while the zoom is on is reported until it is inside`() {
        val label = text(elsewhere, appears(1))
        assertEquals(listOf(1, 2), stepsWith(outside, node = group(label, zoomIn(1), zoomOut(3)), steps = 4))
    }

    @Test
    fun `an element that appears in the enlarged region can leave it later`() {
        val label = text(inRegion, appears(1))
        val other = pose(2, 3.0, 0.0, 0.0)
        assertEquals(emptyList(), stepsWith(outside, node = group(label, zoomIn(1), other, zoomOut(3)), steps = 4))
    }

    @Test
    fun `contrast is not checked where nobody sees the text`() {
        val gray = text(elsewhere, color = "#222222")
        assertEquals(listOf(0), stepsWith("LOW_CONTRAST", node = group(gray, zoomIn(1)), steps = 2))
        // The half that the slide still shows counts.
        val half = text(halfInRegion, color = "#222222")
        assertEquals(listOf(0, 1), stepsWith("LOW_CONTRAST", node = group(half, zoomIn(1)), steps = 2))
    }

    @Test
    fun `readable text over a gradient has no contrast finding while it is off the slide`() {
        val runs = RichTextValue.Runs(listOf(TextRun("White "), TextRun("words", color = "#EEEEEE")))
        val node = group(text(elsewhere, value = runs), zoomIn(1))
        assertEquals(emptyList(), stepsWith("LOW_CONTRAST", "CONTRAST_UNKNOWN", node = node, steps = 2, background = gradient))
    }

    @Test
    fun `the fix of an element that appears outside puts it in the enlarged region`() = runBlocking {
        val document = deck(group(text(elsewhere, appears(1)), zoomIn(1), zoomOut(2)), steps = 3)
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        try {
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertTrue(controller.fixIssue(controller.allIssues.single { it.code == outside }), "the issue has a fix")
            val label = checkNotNull(DocumentThemeResolver.findNode(controller.store.document.slides.single().nodes, "label"))
            assertEquals(listOf<Build>(appears(1)), label.builds, "the element itself moves, without an animation")
            controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark"))
            assertEquals(emptyList(), controller.allIssues.filter { it.code == outside || it.code == margin })
        } finally {
            controller.close()
        }
    }

    @Test
    fun `a finding is solved when an edit leaves only the zoom as its cause`() {
        val document = deck(group(text(elsewhere, appears(1)), zoomIn(1)), steps = 2)
        val controller = DocumentDeckLintController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
        try {
            runBlocking { controller.lintSlideNow(slideIndex = 0, themeNames = listOf("dark")) }
            controller.pauseForPresenting()
            val issue = controller.allIssues.single { it.code == outside }
            // Without its build, the element shows from the first step, where it is inside.
            controller.store.edit("Edit") { deck ->
                DocumentThemeResolver.updateNodeInSlide(deck, "s", "label") { it.copy(builds = emptyList()) }
            }
            val edited = controller.store.document
            assertFalse(controller.fixIssue(issue), "there is nothing to fix")
            assertEquals(edited, controller.store.document)
            assertTrue(controller.allIssues.none { it.id == issue.id }, "the issue leaves the list")
        } finally {
            controller.close()
        }
    }
}
