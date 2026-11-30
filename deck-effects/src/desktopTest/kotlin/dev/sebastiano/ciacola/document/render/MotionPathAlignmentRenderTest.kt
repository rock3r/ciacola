package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Align to path" through the document evaluator: rotation along the path, determinism, reduced motion. */
class MotionPathAlignmentRenderTest {

    private fun doc(align: Boolean, offset: Double? = null) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "align-render",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "car",
                        frame = FrameSpec(100.0, 100.0, 80.0, 40.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject {
                                    put("frame", buildJsonObject { put("x", 300); put("y", 300) })
                                    put("rotation", 90)
                                },
                                path = "M 0 0 C 100 0 200 100 200 200",
                                alignToPath = align,
                                alignOffset = offset,
                                durationMs = 1000,
                                curve = Curve.Linear,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun frame(d: DeckDocument, t: Float, reducedMotion: Boolean = false): EvaluatedNodeFrame {
        val slide = d.slides.single()
        return DocumentMotionEvaluator.evaluateNode(
            rawNode = slide.nodes.single(),
            slide = slide,
            clock = DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = 1000f),
            segmentPlan = SegmentPlanner.planSegment(d, "s0", beat = 1, reducedMotion = reducedMotion),
            stageSize = Size(1920f, 1080f),
            densityValue = 1f,
            colorResolver = DocumentColorResolver(themeSpec = d.themes["t"], baseTheme = resolveDeckTheme(d, "t")),
            reducedMotion = reducedMotion,
        )
    }

    @Test
    fun `aligned nodes turn with the path while plain ones interpolate`() {
        val aligned = doc(align = true)
        assertEquals(0.0, frame(aligned, 0.5f).resolvedNode.rotation, 0.5)
        assertEquals(90.0, frame(aligned, 999.9f).resolvedNode.rotation, 0.5)
        val mid = frame(aligned, 500f).resolvedNode.rotation
        assertTrue(mid in 20.0..70.0, "$mid")
        // Without alignment the same build tweens rotation linearly.
        assertEquals(45.0, frame(doc(align = false), 500f).resolvedNode.rotation, 1e-6)
    }

    @Test
    fun `alignment is deterministic under scrubbing`() {
        val d = doc(align = true, offset = 90.0)
        val times = listOf(0f, 100f, 333f, 500f, 777f, 999f, 1000f)
        val forward = times.map { frame(d, it).resolvedNode.rotation }
        val backward = times.reversed().map { frame(d, it).resolvedNode.rotation }.reversed()
        assertEquals(forward, backward)
        assertEquals(forward, times.map { frame(d, it).resolvedNode.rotation })
    }

    @Test
    fun `reduced motion skips the path and its alignment`() {
        val rotation = frame(doc(align = true), 500f, reducedMotion = true).resolvedNode.rotation
        val plain = frame(doc(align = false), 500f, reducedMotion = true).resolvedNode.rotation
        assertEquals(plain, rotation)
    }
}
