package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Paths with several arcs after one `a`, written without separators as icon editors do. */
@OptIn(ExperimentalTestApi::class)
class SvgArcPathTest {

    @Test
    fun `a circle made of two compact arcs is drawn whole`() {
        val disc = NodeSpec(
            id = "disc",
            frame = FrameSpec(20.0, 40.0, 100.0, 100.0),
            shape = ShapePayload(
                geometry = ShapeGeometry.Path("M50 0a50 50 0 100 100 50 50 0 000-100z"),
                fill = Fill.Solid("#FFFFFF"),
            ),
        )
        val doc = DeckDocument(
            id = "arc-disc",
            stage = compactStage(),
            slides = listOf(SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = listOf(BeatSpec()), nodes = listOf(disc))),
        )
        val frame = DocumentStageHarness(doc).use { it.settle(4) }
        // The disc is centred on (70, 90) with a radius of 50.
        assertTrue(frame.pixelRgba(40, 90)[0] > 200, "the left half is filled")
        assertTrue(frame.pixelRgba(100, 90)[0] > 200, "the right half is filled")
        assertTrue(frame.pixelRgba(115, 45)[0] < 50, "outside the circle stays empty")
    }

    @Test
    fun `a move follows every arc of its path`() = runComposeUiTest {
        val end = sampleSvgPathOffset("M0 0a10 10 0 0120 0 10 10 0 0120 0", 1f)
        assertEquals(40f, end.x, 0.05f)
        assertEquals(0f, end.y, 0.05f)
    }
}
