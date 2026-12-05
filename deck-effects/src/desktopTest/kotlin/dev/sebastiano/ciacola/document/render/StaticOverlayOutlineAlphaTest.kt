package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.STAGE_NOT_VISIBLE_ALPHA
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.visibleAlphaOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * During a Magic Move, a node that leaves draws in the static overlay. Studio multiplies each
 * node's registered alpha by the content alpha of its ancestors, so the overlay registers each
 * node's own alpha and not the alpha of its ancestors again.
 */
class StaticOverlayOutlineAlphaTest {

    private fun rect(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 40.0, h = 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
    )

    /** A container at opacity 0.05 with an opaque child, and an opaque grandchild in a nested stack. */
    private val faint = NodeSpec(
        id = "faint",
        frame = FrameSpec(x = 20.0, y = 20.0, w = 200.0, h = 120.0),
        opacity = 0.05,
        stack = ContainerPayload(
            children = listOf(
                rect("child"),
                NodeSpec(
                    id = "group",
                    frame = FrameSpec(x = 60.0, y = 0.0, w = 100.0, h = 100.0),
                    stack = ContainerPayload(children = listOf(rect("grandchild"))),
                ),
            ),
        ),
    )

    private val doc = DeckDocument(
        id = "static-overlay-alpha",
        stage = compactStage(320, 200),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(faint),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = emptyList()),
        ),
    )

    @Test
    fun `an opaque child of a faint container that leaves keeps the container's alpha`() {
        val registry = StageInspectionRegistry()
        DocumentStageHarness(doc, inspectionRegistry = registry).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), 0.02f)
            h.onUiThread {
                val faintAlpha = registry.effectiveAlphaOf("faint")
                assertTrue(faintAlpha > 0.04f && faintAlpha <= 0.05f, "the container is drawn at about 0.05, was $faintAlpha")
                val child = registry.visibleAlphaOf("child", listOf("faint"))
                val grandchild = registry.visibleAlphaOf("grandchild", listOf("faint", "group"))
                assertEquals(faintAlpha, child, 0.001f, "the opaque child shows the container's alpha")
                assertEquals(faintAlpha, grandchild, 0.001f, "the opaque grandchild shows the container's alpha")
                assertTrue(child > STAGE_NOT_VISIBLE_ALPHA, "the child's outline stays visible, was $child")
            }
        }
    }
}
