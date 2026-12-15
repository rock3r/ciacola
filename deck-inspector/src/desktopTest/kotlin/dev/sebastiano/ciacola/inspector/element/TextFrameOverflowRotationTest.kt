package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The overflow marker follows the frame's own axes (#284): when the frame or a group above it is
 * turned, the text spills along the turned frame, so the dashed outline and the marker do too.
 */
@OptIn(ExperimentalTestApi::class)
class TextFrameOverflowRotationTest {

    private fun assertNear(expected: Offset, actual: Offset, tolerance: Float = 0.5f, what: String = "") {
        assertEquals(expected.x, actual.x, tolerance, "$what x (expected $expected, was $actual)")
        assertEquals(expected.y, actual.y, tolerance, "$what y (expected $expected, was $actual)")
    }

    /** A 400 × 100 frame centred on (300, 150), turned [degrees] clockwise about its centre. */
    private fun turnedFrame(degrees: Double): StageQuad {
        val r = degrees * PI / 180.0
        val ux = Offset((400 * cos(r)).toFloat(), (400 * sin(r)).toFloat())
        val uy = Offset((-100 * sin(r)).toFloat(), (100 * cos(r)).toFloat())
        return StageQuad(Offset(300f, 150f) - ux / 2f - uy / 2f, ux, uy)
    }

    @Test
    fun `a level frame spills straight down`() {
        val p = textOverflowMarkerPlacement(StageQuad(Offset(100f, 100f), Offset(400f, 0f), Offset(0f, 100f)), 0.5f, 6f, 16f, 12f)
        assertEquals(listOf(Offset(100f, 200f), Offset(100f, 250f), Offset(500f, 250f), Offset(500f, 200f)), p.spill)
        assertNear(Offset(300f, 262f), p.markerCenter, what = "the marker")
        assertEquals(0f, p.angleDegrees)
    }

    @Test
    fun `a frame turned 90 degrees spills to the left, its own down`() {
        val p = textOverflowMarkerPlacement(turnedFrame(90.0), 0.5f, 6f, 16f, 12f)
        // Turned a quarter clockwise, the frame's bottom edge is its left side, at x 250, from y -50 to 350.
        assertNear(Offset(250f, -50f), p.spill[0], what = "bottom-left")
        assertNear(Offset(200f, -50f), p.spill[1], what = "far bottom-left")
        assertNear(Offset(200f, 350f), p.spill[2], what = "far bottom-right")
        assertNear(Offset(250f, 350f), p.spill[3], what = "bottom-right")
        // 50 px of spill, a 6 px gap and half the 12 px marker further left of that edge's middle.
        assertNear(Offset(188f, 150f), p.markerCenter, what = "the marker")
        assertEquals(90f, p.angleDegrees, 0.01f)
    }

    @Test
    fun `a frame turned 30 degrees spills along its turned y axis`() {
        val p = textOverflowMarkerPlacement(turnedFrame(30.0), 0.5f, 6f, 16f, 12f)
        val down = Offset(-sin(PI / 6).toFloat(), cos(PI / 6).toFloat())
        val bottomMiddle = Offset(300f, 150f) + down * 50f
        assertNear((p.spill[0] + p.spill[3]) / 2f, bottomMiddle, what = "the spill starts at the bottom edge")
        assertNear((p.spill[1] + p.spill[2]) / 2f, bottomMiddle + down * 50f, what = "and ends where the text ends")
        assertNear(bottomMiddle + down * 62f, p.markerCenter, what = "the marker")
        assertEquals(30f, p.angleDegrees, 0.01f)
    }

    @Test
    fun `a short spill still keeps the marker clear of the bottom handle`() {
        val p = textOverflowMarkerPlacement(turnedFrame(90.0), 0.01f, 6f, 16f, 12f)
        assertNear(Offset(250f - 16f - 6f, 150f), p.markerCenter)
    }

    // On the stage: 50 units per line, so three lines in a 100-high frame spill 50, half the frame.
    private val perLine = DocumentTextHeightMeasurer { payload, _ -> 50.0 * (payload.value.plainText.count { it == '\n' } + 1) }

    private fun tallText(id: String, frame: FrameSpec, rotation: Double = 0.0) =
        NodeSpec(id = id, frame = frame, rotation = rotation, text = TextPayload(value = RichTextValue.Plain("One\nTwo\nThree")))

    private fun markerCentreDp(nodes: List<NodeSpec>, selectId: String, test: ComposeUiTest): Offset = with(test) {
        val doc = DeckDocument(
            id = "overflow-turned",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = nodes)),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            textHeightMeasurer = perLine
            selectLocation("s1", 0)
            selectNode(selectId)
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) { DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f) }
            }
        }
        val b = onNodeWithTag(textOverflowMarkerTag(selectId)).fetchSemanticsNode().boundsInRoot
        Offset((b.left + b.right) / 2f, (b.top + b.bottom) / 2f) / density.density
    }

    // At half size the 50-unit spill is 25 dp; the marker centre sits 25 + 6 + 6 = 37 dp past the bottom edge's middle.

    @Test
    fun `on the stage, a frame turned 90 degrees puts the marker to its left`() = runComposeUiTest {
        // Frame centre (300, 150); its bottom edge's middle turns to (250, 150), and its down points left.
        val centre = markerCentreDp(listOf(tallText("t", FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0), rotation = 90.0)), "t", this)
        assertNear(Offset(125f - 37f, 75f), centre, tolerance = 1f, what = "marker centre in dp")
    }

    @Test
    fun `on the stage, a frame turned 30 degrees puts the marker along its turned down`() = runComposeUiTest {
        val centre = markerCentreDp(listOf(tallText("t", FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0), rotation = 30.0)), "t", this)
        val down = Offset(-sin(PI / 6).toFloat(), cos(PI / 6).toFloat())
        val bottomMiddleDp = (Offset(300f, 150f) + down * 50f) / 2f
        assertNear(bottomMiddleDp + down * 37f, centre, tolerance = 1f, what = "marker centre in dp")
    }

    @Test
    fun `on the stage, a frame in a turned group spills along the group's turn`() = runComposeUiTest {
        // The group (200..800 × 100..500) turns a quarter about its centre (500, 300). The child's bottom
        // edge's middle sits on that centre, so it stays put and the child's down points left.
        val child = tallText("t", FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0))
        val group = NodeSpec(
            id = "g",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 600.0, h = 400.0),
            rotation = 90.0,
            stack = ContainerPayload(children = listOf(child)),
        )
        val centre = markerCentreDp(listOf(group), "t", this)
        assertNear(Offset(250f - 37f, 150f), centre, tolerance = 1f, what = "marker centre in dp")
    }
}
