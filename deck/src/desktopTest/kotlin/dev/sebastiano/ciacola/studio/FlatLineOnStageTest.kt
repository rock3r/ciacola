package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.element.NodeAlignment
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A line in a frame without a height or a width, over the real slide renderer: Studio picks it, outlines
 * it and moves it where it draws. Compose reports such an element as an empty box at the slide's corner.
 */
@OptIn(ExperimentalTestApi::class)
class FlatLineOnStageTest {

    private fun line(x: Double?, y: Double?, w: Double?, h: Double?, rotation: Double = 0.0) = NodeSpec(
        id = "line",
        frame = FrameSpec(x = x, y = y, w = w, h = h),
        rotation = rotation,
        shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FFFFFF", width = 4.0)),
    )

    private val box = NodeSpec(
        id = "other",
        frame = FrameSpec(x = 1000.0, y = 300.0, w = 200.0, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private val groupFrame = FrameSpec(x = 1000.0, y = 500.0, w = 600.0, h = 400.0)

    private fun stack(child: NodeSpec, rotation: Double = 0.0) =
        NodeSpec(id = "group", frame = groupFrame, rotation = rotation, stack = ContainerPayload(children = listOf(child)))

    /** ([x], [y]) turned [degrees] clockwise about ([cx], [cy]). */
    private fun turned(x: Double, y: Double, cx: Double, cy: Double, degrees: Double): Offset {
        val a = Math.toRadians(degrees)
        return Offset((cx + (x - cx) * cos(a) - (y - cy) * sin(a)).toFloat(), (cy + (x - cx) * sin(a) + (y - cy) * cos(a)).toFloat())
    }

    private class Stage(val store: DeckDocumentStore, val controller: DocumentElementInspectorController, val scale: Float) {
        val frame: FrameSpec
            get() = assertNotNull(assertNotNull(DocumentThemeResolver.findNode(store.document.slides.single().nodes, "line")).frame)
        val selected: Set<String> get() = controller.selectedNodeIds
    }

    private fun ComposeUiTest.mount(vararg nodes: NodeSpec): Stage {
        val document = DeckDocument(
            id = "flat-line",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val registry = StageInspectionRegistry()
        val controller = DocumentElementInspectorController(store)
        val scale = density.density * 0.5f
        setKeymapContent {
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(session = session, config = remember { DocumentRenderConfig(themeName = "dark") })
            val animatic = rememberAnimatic(storyboard = { storyboard })
            CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = scale) { Easel(animatic) }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectLocation("s1", 0) }
        waitForIdle()
        return Stage(store, controller, scale)
    }

    private fun ComposeUiTest.clickAt(stage: Stage, point: Offset) {
        onNodeWithTag(OVERLAY).performMouseInput { click(point * stage.scale) }
        waitForIdle()
    }

    /** Where the middle of the [handle] of the selected line is, in stage units. */
    private fun ComposeUiTest.handleAt(stage: Stage, handle: String): Offset =
        onNodeWithTag("ciacola-stage-resize-handle-line-$handle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center / stage.scale

    /** Drags the handle at the bottom right of [selection], or only presses it when [by] is zero. */
    private fun ComposeUiTest.dragHandle(stage: Stage, selection: String, by: Offset) {
        onNodeWithTag("ciacola-stage-resize-handle-$selection-SE", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            if (by != Offset.Zero) repeat(10) { moveBy(by * (stage.scale / 10f)) }
            release()
        }
        waitForIdle()
    }

    private fun assertNear(expected: Offset, actual: Offset, slack: Float, message: String) =
        assertTrue((expected - actual).getDistance() <= slack, "$message: expected about $expected, but was $actual")

    @Test
    fun `a dragged rectangle selects a flat line that it crosses`() {
        val lines = listOf(line(400.0, 300.0, 400.0, 0.0), line(400.0, 300.0, 400.0, null), line(400.0, 300.0, 0.0, 400.0), line(400.0, 300.0, null, 400.0))
        for (node in lines) runComposeUiTest {
            val stage = mount(node)
            onNodeWithTag(OVERLAY).performMouseInput {
                moveTo(Offset(340f, 240f) * stage.scale)
                press()
                for (step in 1..6) moveTo(Offset(340f + step * 20f, 240f + step * 20f) * stage.scale)
                release()
            }
            waitForIdle()
            assertEquals(setOf("line"), stage.selected, "${node.frame}")
        }
    }

    /** The container places these lines, so their place comes from what the stage measures. */
    @Test
    fun `a flat line that its container places is picked and outlined where it draws`() {
        val row = NodeSpec(id = "group", frame = groupFrame, row = ContainerPayload(children = listOf(line(null, null, 400.0, 0.0))))
        val column = NodeSpec(id = "group", frame = groupFrame, column = ContainerPayload(children = listOf(line(null, null, 0.0, 300.0))))
        // The node, the middle of the line, and its end at the bottom right.
        val cases = listOf(
            Triple(stack(line(null, null, 400.0, 0.0)), Offset(1200f, 500f), Offset(1400f, 500f)),
            Triple(row, Offset(1200f, 500f), Offset(1400f, 500f)),
            Triple(column, Offset(1000f, 650f), Offset(1000f, 800f)),
            Triple(stack(line(null, null, 400.0, 0.0), rotation = 30.0), turned(1200.0, 500.0, 1300.0, 700.0, 30.0), turned(1400.0, 500.0, 1300.0, 700.0, 30.0)),
        )
        for ((node, middle, end) in cases) runComposeUiTest {
            val stage = mount(node)
            clickAt(stage, middle + Offset(0f, 1f))
            assertEquals(setOf("line"), stage.selected, "a click on the line in ${node.kind} ${node.frame}")
            assertNear(end, handleAt(stage, "SE"), slack = 60f, message = "the end handle in ${node.kind} ${node.frame}")
        }
    }

    @Test
    fun `centring a flat line that its group places leaves its height on the slide alone`() = runComposeUiTest {
        val stage = mount(stack(line(null, null, 400.0, 0.0)))
        runOnIdle {
            stage.controller.selectNode("line")
            DocumentElementArrangeOps.alignSelected(stage.controller, NodeAlignment.CenterH)
        }
        waitForIdle()
        assertEquals(-240.0, stage.frame.x, "the middle of the 1920 wide slide, from the group's left edge at 1000")
        assertEquals(0.0, stage.frame.y ?: 0.0)
    }

    @Test
    fun `a turned flat line has its handles on the line and takes clicks only near it`() {
        val across = line(400.0, 300.0, 400.0, 0.0, rotation = 30.0)
        // The node, its centre, and the ends of the line before the turn.
        val cases = listOf(
            across to Offset(600f, 300f),
            across.copy(frame = FrameSpec(x = 400.0, y = 300.0, w = 400.0)) to Offset(600f, 300f),
            stack(line(100.0, 100.0, 400.0, 0.0, rotation = 30.0)) to Offset(1300f, 600f),
        )
        for ((node, centre) in cases) runComposeUiTest {
            val stage = mount(node)
            // Inside the level box around the line, and more than 100 units from the line itself.
            clickAt(stage, centre + Offset(100f, -80f))
            assertTrue("line" !in stage.selected, "a click away from the line in ${node.kind} ${node.frame}")
            clickAt(stage, centre + Offset(87f, 50f))
            assertEquals(setOf("line"), stage.selected, "a click on the line in ${node.kind} ${node.frame}")
            val along = Offset(cos(Math.toRadians(30.0)).toFloat(), sin(Math.toRadians(30.0)).toFloat())
            // The handle sits just outside the end. The level box around the line has this corner 200 units above it.
            assertNear(centre + along * 200f, handleAt(stage, "NE"), slack = 40f, message = "the end handle in ${node.kind} ${node.frame}")
        }
    }

    @Test
    fun `the end handle of a turned flat line makes it longer and leaves the other end in place`() {
        val along = Offset(cos(Math.toRadians(30.0)).toFloat(), sin(Math.toRadians(30.0)).toFloat())
        for (vertical in listOf(false, true)) runComposeUiTest {
            // The upright line is the same line, drawn from a frame without a width.
            val stage = mount(if (vertical) line(600.0, 100.0, 0.0, 400.0, rotation = -60.0) else line(400.0, 300.0, 400.0, 0.0, rotation = 30.0))
            runOnIdle { stage.controller.selectNode("line") }
            waitForIdle()
            dragHandle(stage, "line", along * 100f)
            val frame = stage.frame
            val length = assertNotNull(if (vertical) frame.h else frame.w)
            assertEquals(500.0, length, 1.0, "$frame")
            assertEquals(0.0, if (vertical) frame.w else frame.h, "the line stays flat: $frame")
            val centre = Offset((frame.x!! + frame.w!! / 2).toFloat(), (frame.y!! + frame.h!! / 2).toFloat())
            assertNear(Offset(600f, 300f) - along * 200f, centre - along * (length / 2).toFloat(), slack = 1f, message = "the other end")
        }
    }

    /** The clickable area is 16 pixels wide, 32 units at this scale: 16 units on each side of the middle. */
    @Test
    fun `a thin element takes clicks on both sides, inside its outline`() {
        val across = Offset(0f, 1f)
        val tilt = Math.toRadians(5.0)
        val along = Offset(cos(tilt).toFloat(), sin(tilt).toFloat())
        // The node, a point on the middle of the thin side, and the direction across it.
        val cases = listOf(
            Triple(line(400.0, 300.0, 400.0, 0.0), Offset(600f, 300f), across),
            Triple(line(400.0, 298.0, 400.0, 4.0), Offset(600f, 300f), across),
            Triple(line(400.0, 300.0, 0.0, 400.0), Offset(400f, 500f), Offset(1f, 0f)),
            // Near the end of the line, where the level box around it leaves out one side.
            Triple(line(400.0, 300.0, 400.0, 0.0, rotation = 5.0), Offset(600f, 300f) + along * 195f, Offset(-along.y, along.x)),
        )
        for ((node, middle, side) in cases) runComposeUiTest {
            val stage = mount(node)
            for ((distance, hit) in listOf(-20f to false, -14f to true, 20f to false, 14f to true)) {
                runOnIdle { stage.controller.selectNode(null) }
                clickAt(stage, middle + side * distance)
                assertEquals(if (hit) setOf("line") else emptySet(), stage.selected, "$distance units off ${node.frame} turned ${node.rotation}")
            }
            val corners = listOf("NW", "NE", "SE", "SW").map { handleAt(stage, it) }
            val frame = assertNotNull(node.frame)
            val centre = Offset((frame.x!! + frame.w!! / 2).toFloat(), (frame.y!! + frame.h!! / 2).toFloat())
            assertNear(centre, (corners[0] + corners[2]) / 2f, slack = 1.5f, message = "the middle of the handles of $frame")
            assertNear(centre, (corners[1] + corners[3]) / 2f, slack = 1.5f, message = "the middle of the handles of $frame")
        }
    }

    @Test
    fun `a box beside a flat line keeps the clicks outside the line's area`() = runComposeUiTest {
        // The line runs 5 pixels above the box.
        val stage = mount(box.copy(frame = FrameSpec(x = 400.0, y = 300.0, w = 400.0, h = 200.0)), line(400.0, 290.0, 400.0, 0.0))
        clickAt(stage, Offset(600f, 310f))
        assertEquals(setOf("other"), stage.selected, "10 pixels below the line")
        clickAt(stage, Offset(600f, 303f))
        assertEquals(setOf("line"), stage.selected, "in both: the smaller one")
    }

    @Test
    fun `the handles of a flat line write its real frame`() = runComposeUiTest {
        val stage = mount(line(400.0, 300.0, 400.0, 0.0))
        val before = stage.store.document
        runOnIdle { stage.controller.selectNode("line") }
        waitForIdle()
        dragHandle(stage, "line", Offset.Zero)
        assertEquals(before, stage.store.document, "a handle pressed and released")
        dragHandle(stage, "line", Offset(100f, 0f))
        assertEquals(FrameSpec(x = 400.0, y = 300.0, w = 500.0, h = 0.0), stage.frame)
    }

    @Test
    fun `a flat line resized together with another element stays flat`() {
        // Next to a second line at the same height, the two are flat together too, so the drag down changes nothing.
        val flat = line(1000.0, 300.0, 200.0, 0.0).copy(id = "other")
        val turned = line(1100.0, 200.0, 0.0, 200.0, rotation = 90.0).copy(id = "other")
        for ((second, by) in listOf(box to Offset(100f, 0f), flat to Offset(100f, 60f), turned to Offset(100f, 60f))) runComposeUiTest {
            val stage = mount(line(400.0, 300.0, 400.0, 0.0), second)
            runOnIdle { stage.controller.selectNodes(setOf("line", "other")) }
            waitForIdle()
            dragHandle(stage, "selection", by)
            assertEquals(FrameSpec(x = 400.0, y = 300.0, w = 450.0, h = 0.0), stage.frame, "next to ${second.frame}")
        }
    }

    private companion object {
        const val OVERLAY = "ciacola-doc-stage-direct-edit"
    }
}
