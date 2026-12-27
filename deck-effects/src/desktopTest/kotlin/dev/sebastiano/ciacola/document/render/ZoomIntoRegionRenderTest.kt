package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The recipe "zoom into a part of a slide" of the deck schema: a stack that covers the slide, with its origin
 * at the top left, and a change of its scale and offset.
 */
class ZoomIntoRegionRenderTest {

    private val stageW = 960
    private val stageH = 540

    private fun rect(id: String, frame: FrameSpec, color: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = builds.toList(),
    )

    private fun label(x: Double, y: Double, factor: Double) = NodeSpec(
        id = "label",
        frame = FrameSpec(x, y, 280 * factor, 60 * factor),
        text = TextPayload(
            value = RichTextValue.Plain("Vexing waves"),
            font = "Inter",
            size = 20 * factor,
            lineHeight = 30 * factor,
            weight = 700,
            color = "#FFFFFF",
        ),
    )

    /** The change that fills the slide with [region], with the formulas of the recipe. */
    private fun zoomTo(region: FrameSpec): Build.Change {
        val (x, y, w, h) = listOf(region.x!!, region.y!!, region.w!!, region.h!!)
        val scale = min(stageW / w, stageH / h)
        return Build.Change(
            beat = 1,
            durationMs = 400,
            curve = Curve.Linear,
            set = buildJsonObject {
                put("scale", scale)
                putJsonObject("offset") {
                    put("x", stageW / 2 - scale * (x + w / 2))
                    put("y", stageH / 2 - scale * (y + h / 2))
                }
            },
        )
    }

    private fun group(zoom: Build, vararg children: NodeSpec) = NodeSpec(
        id = "group",
        frame = FrameSpec(0.0, 0.0, stageW.toDouble(), stageH.toDouble()),
        origin = Vec2(0.0, 0.0),
        stack = ContainerPayload(children = children.toList()),
        builds = listOf(zoom),
    )

    private fun <T> stage(vararg nodes: NodeSpec, block: (DocumentStageHarness) -> T): T {
        val slide = SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val deck = DeckDocument(id = "zoom-into-region", stage = compactStage(stageW, stageH), slides = listOf(slide))
        return DocumentStageHarness(deck).use { harness ->
            harness.settle(6)
            block(harness)
        }
    }

    /** The slide during the zoom, at [fraction] of its time, or at rest after it when that is `null`. */
    private fun DocumentStageHarness.zoomed(fraction: Float?): RenderedFrame =
        if (fraction == null) jumpAndSettle(Storyboard.Index(0, 1)) else seekSegment(valueStateIndex(0, 0), fraction)

    @Test
    fun `a region with the proportions of the slide fills it to the edges`() {
        val region = FrameSpec(550.0, 250.0, 320.0, 180.0)
        val around = rect("around", FrameSpec(0.0, 0.0, 960.0, 540.0), "#00FF00")
        val frame = stage(group(zoomTo(region), around, rect("region", region, "#FF0000"))) { it.zoomed(null) }
        // Nothing around the region shows, and the region reaches each corner.
        val wrong = frame.countNonMatchingPixels(255, 0, 0)
        assertTrue(wrong == 0, "$wrong pixels do not show the region")
    }

    @Test
    fun `a region with other proportions is whole and in the center`() {
        // At scale 3 it is 960 by 240, so there are 150 pixels above it and below it.
        val region = FrameSpec(550.0, 250.0, 320.0, 80.0)
        val around = rect("around", FrameSpec(0.0, 0.0, 960.0, 540.0), "#00FF00")
        val frame = stage(group(zoomTo(region), around, rect("region", region, "#FF0000"))) { it.zoomed(null) }
        for (x in listOf(1, 958)) {
            for (y in listOf(152, 387)) assertColorNear(frame.pixelColor(x, y), 255, 0, 0, label = "the region at ($x, $y)")
            for (y in listOf(147, 392)) assertColorNear(frame.pixelColor(x, y), 0, 255, 0, label = "around it at ($x, $y)")
        }
    }

    @Test
    fun `an element outside the group stays in place during the zoom`() {
        val fixed = rect("fixed", FrameSpec(20.0, 20.0, 100.0, 40.0), "#0000FF")
        val content = rect("content", FrameSpec(0.0, 0.0, 960.0, 540.0), "#FF0000")
        val zoom = group(zoomTo(FrameSpec(550.0, 250.0, 320.0, 180.0)), content)
        for (fraction in listOf(0.25f, 0.5f, null)) {
            val frame = stage(zoom, fixed) { it.zoomed(fraction) }
            for ((x, y) in listOf(22 to 22, 117 to 57)) assertColorNear(frame.pixelColor(x, y), 0, 0, 255, label = "at $fraction ($x, $y)")
            for ((x, y) in listOf(17 to 17, 123 to 63)) assertColorNear(frame.pixelColor(x, y), 255, 0, 0, label = "at $fraction ($x, $y)")
        }
    }

    @Test
    fun `text in a zoomed group is as sharp as text of that size`() {
        // The label is at the top left of the region. Halfway, the scale is 2 and the offset is (-825, -375).
        val zoom = group(zoomTo(FrameSpec(550.0, 250.0, 320.0, 180.0)), label(570.0, 280.0, 1.0))
        val cases = listOf(
            Triple("at rest", null, label(60.0, 90.0, 3.0)),
            Triple("halfway", 0.5f, label(315.0, 185.0, 2.0)),
        )
        for ((moment, fraction, large) in cases) {
            val zoomed = edgeShare(stage(zoom) { it.zoomed(fraction) })
            val authored = edgeShare(stage(large) { it.settle(1) })
            assertTrue(zoomed <= authored * 1.15, "$moment: $zoomed of the text is soft edge, and $authored of text of that size")
        }
    }

    @Test
    fun `the sharpness measure tells enlarged pixels from text of that size`() {
        val small = edgeShare(stage(label(20.0, 30.0, 1.0)) { it.settle(1) }.enlarged(3))
        val authored = edgeShare(stage(label(60.0, 90.0, 3.0)) { it.settle(1) })
        assertTrue(small > authored * 1.5, "$small of the enlarged picture is soft edge, and $authored of text of that size")
    }

    @Test
    fun `a child enters while its group zooms`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Linear)
        val child = rect("child", FrameSpec(650.0, 300.0, 100.0, 50.0), "#FF0000", enter)
        stage(group(zoomTo(FrameSpec(550.0, 250.0, 320.0, 180.0)), child)) { harness ->
            val before = harness.renderCurrent().countNonMatchingPixels(0, 0, 0)
            assertTrue(before == 0, "the child is not there yet, but $before pixels show")

            // Halfway it is half visible, from (475, 225) to (675, 325): the place that the group gives it.
            val halfway = harness.zoomed(0.5f)
            for ((x, y) in listOf(480 to 230, 575 to 275, 670 to 320)) {
                assertColorNear(halfway.pixelColor(x, y), 128, 0, 0, tolerance = 25, label = "halfway at ($x, $y)")
            }
            for ((x, y) in listOf(470 to 275, 680 to 275, 575 to 220, 575 to 330)) {
                assertColorNear(halfway.pixelColor(x, y), 0, 0, 0, label = "halfway, beside it at ($x, $y)")
            }

            val rest = harness.zoomed(null)
            for ((x, y) in listOf(305 to 155, 595 to 295)) assertColorNear(rest.pixelColor(x, y), 255, 0, 0, label = "at rest at ($x, $y)")
        }
    }

    /** The share of the pixels with text that are between black and white: the wider the edges of the letters, the larger it is. */
    private fun edgeShare(frame: RenderedFrame): Double {
        var edge = 0
        var full = 0
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val level = frame.pixelRgba(x, y)[1]
            if (level > 230) full++ else if (level > 25) edge++
        }
        assertTrue(full > 200, "the text shows")
        return edge.toDouble() / (edge + full)
    }

    /** The top left part of this picture, enlarged [factor] times with a linear filter, as a layer that is not drawn again would be. */
    private fun RenderedFrame.enlarged(factor: Int): RenderedFrame {
        val out = ByteArray(rgba.size)
        for (y in 0 until height) for (x in 0 until width) {
            val sourceX = ((x + 0.5) / factor - 0.5).coerceAtLeast(0.0)
            val sourceY = ((y + 0.5) / factor - 0.5).coerceAtLeast(0.0)
            val left = sourceX.toInt()
            val top = sourceY.toInt()
            val a = pixelRgba(left, top)
            val b = pixelRgba(left + 1, top)
            val c = pixelRgba(left, top + 1)
            val d = pixelRgba(left + 1, top + 1)
            for (channel in 0 until 4) {
                val upper = a[channel] + (b[channel] - a[channel]) * (sourceX - left)
                val lower = c[channel] + (d[channel] - c[channel]) * (sourceX - left)
                out[(y * width + x) * 4 + channel] = (upper + (lower - upper) * (sourceY - top)).toInt().toByte()
            }
        }
        return RenderedFrame(width, height, out)
    }
}
