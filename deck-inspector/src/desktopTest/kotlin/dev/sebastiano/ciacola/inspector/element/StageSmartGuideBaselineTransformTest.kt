package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.render.DocumentTextBaselineMeasurer
import dev.sebastiano.ciacola.document.render.DocumentTextBaselines
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StageSmartGuideBaselineTransformTest {

    // The heading is drawn at twice its size about its centre; the body at half its size about its top-left corner,
    // then moved 10 units down.
    private val heading = NodeSpec(
        id = "heading",
        frame = FrameSpec(x = 600.0, y = 300.0, w = 300.0, h = 100.0),
        scale = ScaleValue.Uniform(2.0),
        text = TextPayload(value = RichTextValue.Plain("Heading"), size = 60.0),
    )
    private val body = NodeSpec(
        id = "body",
        frame = FrameSpec(x = 100.0, y = 500.0, w = 200.0, h = 80.0),
        scale = ScaleValue.Uniform(0.5),
        origin = Vec2(0.0, 0.0),
        offset = Vec2(0.0, 10.0),
        text = TextPayload(value = RichTextValue.Plain("Body"), size = 40.0),
    )

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "baseline-transform",
            title = "Baselines",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 0)
            // An unscaled baseline sits one font size below the top of the frame.
            textBaselineMeasurer = DocumentTextBaselineMeasurer { payload, _ ->
                val size = payload.size ?: return@DocumentTextBaselineMeasurer null
                DocumentTextBaselines(first = size, last = size)
            }
            // One line, as tall as its font size.
            textHeightMeasurer = DocumentTextHeightMeasurer { payload, _ -> payload.size ?: 0.0 }
        }
    }

    private fun frameRect(n: NodeSpec): Rect {
        val f = n.frame!!
        return Rect(f.x!!.toFloat(), f.y!!.toFloat(), (f.x!! + f.w!!).toFloat(), (f.y!! + f.h!!).toFloat())
    }

    @Test
    fun scaledTextSnapsByTheBaselinesTheStageDraws() {
        val c = controller(heading, body)
        // Heading: 50 + (60 - 50) * 2 = 70 below its frame top. Body: 40 * 0.5 + 10 = 30 below its frame top.
        assertEquals(BaselineOffsets(70f, 70f), textBaselineOffsets(c, heading, frameRect(heading)))
        val bodyOffsets = textBaselineOffsets(c, body, frameRect(body))
        assertEquals(BaselineOffsets(30f, 30f), bodyOffsets)

        val space = buildStageSmartGuideSpace(
            controller = c,
            nodes = listOf(heading, body),
            nodeRect = ::frameRect,
            alphaOf = { 1f },
            movingIds = setOf("body"),
            stageWidth = 1920f,
            stageHeight = 1080f,
        )
        // Raw top 341.5 puts the rendered body baseline 1.5 above the heading's rendered baseline (370). The
        // untransformed baselines (360 and 40) would ask for a top of 320, far outside the threshold.
        val result = StageSmartGuideEngine.move(space, frameRect(body), Offset(0f, -158.5f), 1f, baselines = bodyOffsets)
        assertEquals(340f, result.bounds.top, 0.01f)
        val guide = result.guides.alignment.single { it.kind == AlignmentGuideKind.Baseline }
        assertEquals(370f, guide.position, 0.01f)
    }

    /** A text of [size] units in a frame 80 units tall. */
    private fun aligned(verticalAlign: String?, size: Double = 40.0) = NodeSpec(
        id = "aligned",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain("Aligned"), size = size, verticalAlign = verticalAlign),
    )

    private fun baselineOf(node: NodeSpec, inspector: DocumentElementInspectorController = controller(node)): Float? =
        textBaselineOffsets(inspector, node, Rect(100f, 100f, 300f, 180f))?.also { assertEquals(it.first, it.last) }?.first

    @Test
    fun middleAndBottomTextSnapByTheBaselinesTheStageDraws() {
        // 40 of the 80 units are free: the middle moves the text down by 20 and the bottom by 40.
        assertEquals(40f, baselineOf(aligned(null)))
        assertEquals(40f, baselineOf(aligned(TextVerticalAligns.TOP)))
        assertEquals(60f, baselineOf(aligned(TextVerticalAligns.MIDDLE)))
        assertEquals(80f, baselineOf(aligned(TextVerticalAligns.BOTTOM)))

        val bottom = aligned(TextVerticalAligns.BOTTOM)
        assertEquals(BaselineOffsets(180f, 180f), stageTextBaselines(controller(bottom), bottom, frameRect(bottom)))
    }

    @Test
    fun scaleAndOffsetApplyAfterTheVerticalAlignment() {
        val middle = aligned(TextVerticalAligns.MIDDLE).copy(scale = ScaleValue.Uniform(0.5), origin = Vec2(0.0, 0.0), offset = Vec2(0.0, 10.0))
        // (40 + 20) * 0.5 + 10.
        assertEquals(40f, baselineOf(middle))
    }

    @Test
    fun textTallerThanItsFrameStartsAtTheTopWhateverItsAlignment() {
        for (align in listOf(null, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM)) {
            assertEquals(100f, baselineOf(aligned(align, size = 100.0)), "$align")
        }
    }

    @Test
    fun aTextBoxOrAFrameWithoutAHeightIgnoresTheVerticalAlignment() {
        val bottom = aligned(TextVerticalAligns.BOTTOM)
        assertEquals(40f, baselineOf(bottom.copy(text = bottom.text!!.copy(layout = TextLayouts.BOX))))
        assertEquals(40f, baselineOf(bottom.copy(frame = bottom.frame!!.copy(h = null))))
    }

    @Test
    fun textThatShrinksToFitSnapsByItsFittedSizeOrNotAtAll() {
        fun shrinking(align: String?) = aligned(align, size = 100.0).let { it.copy(text = it.text!!.copy(autofit = true)) }
        val top = shrinking(null)
        assertNull(baselineOf(top), "the fitted size is not known")

        fun fittingController(node: NodeSpec) = controller(node).apply {
            val plain = textBaselineMeasurer!!
            textBaselineMeasurer = object : DocumentTextBaselineMeasurer by plain {
                override fun fitted(payload: TextPayload, frameWidth: Double, frameHeight: Double) = payload.copy(size = 30.0)
            }
        }
        assertEquals(30f, baselineOf(top, fittingController(top)))
        val bottom = shrinking(TextVerticalAligns.BOTTOM)
        assertEquals(80f, baselineOf(bottom, fittingController(bottom)))
    }

    @Test
    fun alignedTextWithoutAKnownHeightHasNoBaseline() {
        val bottom = aligned(TextVerticalAligns.BOTTOM)
        assertNull(baselineOf(bottom, controller(bottom).apply { textHeightMeasurer = null }))
        val top = aligned(null)
        assertEquals(40f, baselineOf(top, controller(top).apply { textHeightMeasurer = null }), "top text needs no height")
    }

    @Test
    fun rotatedTextHasNoBaseline() {
        val tilted = heading.copy(rotation = 12.0)
        assertNull(textBaselineOffsets(controller(tilted), tilted, frameRect(tilted)))
    }

    @Test
    fun textInAScaledContainerSnapsByTheBaselineTheContainerDraws() {
        val label = NodeSpec(
            id = "label",
            frame = FrameSpec(x = 100.0, y = 50.0, w = 200.0, h = 80.0),
            text = TextPayload(value = RichTextValue.Plain("Label"), size = 40.0),
        )
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(label)),
        )
        // Laid out at (300, 150), its baseline is 40 lower, at 190. The stack doubles it about 100: 280.
        val layout = Rect(300f, 150f, 500f, 230f)
        assertEquals(BaselineOffsets(280f, 280f), stageTextBaselines(controller(stack), label, layout))
        assertEquals(BaselineOffsets(190f, 190f), stageTextBaselines(controller(stack.copy(scale = null)), label, layout))
        assertNull(stageTextBaselines(controller(stack.copy(rotation = 30.0)), label, layout), "a turned container leaves no level baseline")
    }
}
