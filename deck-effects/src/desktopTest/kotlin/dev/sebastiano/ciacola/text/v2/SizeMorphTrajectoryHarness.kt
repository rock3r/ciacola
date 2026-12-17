package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.ExperimentalSkikoApi
import org.jetbrains.skiko.graphicapi.MetalOffscreenContext

/**
 * Measures how far the ink edges of a 22 sp to 56 sp size-change move stray from a straight line
 * over 60 samples (#56). The fixtures match the size-morph trajectory tests: one line of
 * "Typography", and a wrapped, mixed-style paragraph whose lines are tracked one by one.
 */
internal object SizeMorphTrajectoryHarness {
    enum class Layout { SingleLine, Wrapped }

    /** The worst deviation from a straight-line edge path, in px, with where it happened. */
    class Result(val maxDevPx: Double, val detail: String)

    /** A drawing target: CPU raster, or a GPU surface on [context] when it is not null. */
    class Target(val label: String, val context: DirectContext?) {
        fun surface(w: Int, h: Int): Surface = if (context != null) {
            Surface.makeRenderTarget(context, budgeted = false, imageInfo = ImageInfo.makeN32Premul(w, h))
                ?: error("Failed to create a $label render target")
        } else {
            Surface.makeRasterN32Premul(w, h)
        }
    }

    /**
     * Runs [block] with a Metal target on macOS. Elsewhere it tries Metal and falls back to CPU
     * raster, as the existing Metal wrapped trajectory test does.
     */
    @OptIn(ExperimentalSkikoApi::class)
    fun <T> withMetalOrRaster(block: (Target) -> T): T {
        val isMacOs = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
        val ctx = if (isMacOs) {
            MetalOffscreenContext()
        } else {
            try {
                MetalOffscreenContext()
            } catch (_: Throwable) {
                null
            }
        }
        return try {
            block(Target(if (ctx != null) "Metal GPU" else "CPU Raster", ctx?.directContext))
        } finally {
            ctx?.close()
        }
    }

    fun measure(target: Target, family: String, layout: Layout): Result {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val density = Density(2f)
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val config = MagicTextV2Config(fontResolver = resolver)
        val renderer = MagicTextV2Renderer()

        val text: AnnotatedString
        val small: TextStyle
        val large: TextStyle
        val fromWidth: Int
        val toWidth: Int
        val durationMs: Int
        val w: Int
        val h: Int
        when (layout) {
            Layout.SingleLine -> {
                text = AnnotatedString("Typography")
                small = TextStyle(color = Color.White, fontSize = 22.sp, lineHeight = 30.sp)
                large = TextStyle(color = Color.White, fontSize = 56.sp, lineHeight = 68.sp)
                fromWidth = 1200
                toWidth = 1200
                durationMs = 1000
                w = 840
                h = 260
            }
            Layout.Wrapped -> {
                text = buildAnnotatedString {
                    append("Design ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("crisp ") }
                    append("wrapped ")
                    // Inter ships no italic face, so its fixture uses a second weight instead.
                    if (family == "Inter") {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("strong ") }
                    } else {
                        withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append("italic ") }
                    }
                    append("typography across lines cleanly")
                }
                small = TextStyle(color = Color.White, fontSize = 22.sp, lineHeight = 38.sp)
                large = TextStyle(color = Color.White, fontSize = 56.sp, lineHeight = 96.sp)
                fromWidth = 420
                toWidth = 1070
                durationMs = 800
                w = 1160
                h = 900
            }
        }
        val from = StyledTextV2(text, resolver.resolveTextStyle(family, small), maxWidthPx = fromWidth)
        val to = StyledTextV2(text, resolver.resolveTextStyle(family, large), maxWidthPx = toWidth)
        val schedule = PieceScheduleV2(totalDurationMs = durationMs, slots = emptyMap())
        val morph = TextContentV2.Morph(from, to, MagicMorphBy.Word, schedule = schedule, elapsedMs = 0f, moveCurve = CurveV2.Linear)
        val plan = renderer.planMorph(morph, measurer, density, config = config)
        assertTrue(
            plan.groups.all { it.sizeChanged && it.sizeMorphAsset?.fromVectorRuns?.isNotEmpty() == true },
            "$family $layout must draw every move as vector outlines",
        )

        val pad = 24f
        val fromWL = plan.fromPartition.wholeLayout
        val toWL = plan.toPartition.wholeLayout
        val lines = if (layout == Layout.SingleLine) 1 else fromWL.lineCount
        if (layout == Layout.Wrapped) {
            assertTrue(lines >= 3 && lines == toWL.lineCount, "$family wrapped fixture must keep >= 3 lines")
        }

        val samples = Array(lines) { ArrayList<MagicTextV2TestSupport.SubpixelInkEdges>(SAMPLES) }
        val surface = target.surface(w, h)
        val bmp = Bitmap()
        val info = ImageInfo(w, h, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        bmp.allocPixels(info)
        fun render(block: DrawScope.() -> Unit): ByteArray {
            surface.canvas.clear(0)
            CanvasDrawScope().draw(density, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), androidx.compose.ui.geometry.Size(w.toFloat(), h.toFloat())) {
                drawContext.transform.translate(pad, pad)
                block()
            }
            target.context?.flushAndSubmit(surface, syncCpu = true)
            assertTrue(surface.readPixels(bmp, 0, 0))
            return assertNotNull(bmp.readPixels(info, w * 4, 0, 0))
        }
        try {
            for (k in 0 until SAMPLES) {
                val p = k / (SAMPLES - 1f)
                val rgba = render { drawMorphFrame(plan, morph.copy(elapsedMs = p * durationMs), config) }
                for (line in 0 until lines) {
                    val (yTop, yBot) = if (layout == Layout.SingleLine) {
                        0 to h
                    } else {
                        val top = fromWL.getLineTop(line) + (toWL.getLineTop(line) - fromWL.getLineTop(line)) * p
                        val bot = fromWL.getLineBottom(line) + (toWL.getLineBottom(line) - fromWL.getLineBottom(line)) * p
                        val t = (pad + top).toInt().coerceIn(0, h - 1)
                        t to (pad + bot).toInt().coerceIn(t + 1, h)
                    }
                    samples[line] += assertNotNull(
                        MagicTextV2TestSupport.measureSubpixelEdges(rgba, w, h, yTop, yBot),
                        "${target.label} $family $layout line=$line sample=$k has no ink",
                    )
                }
            }
        } finally {
            bmp.close()
            surface.close()
        }

        var worst = 0.0
        var detail = ""
        for (line in 0 until lines) {
            val ls = samples[line]
            val first = ls.first()
            val last = ls.last()
            for (k in ls.indices) {
                val p = k / (SAMPLES - 1.0)
                val cur = ls[k]
                val dev = maxOf(
                    abs(cur.left - (first.left + (last.left - first.left) * p)),
                    abs(cur.right - (first.right + (last.right - first.right) * p)),
                    abs(cur.top - (first.top + (last.top - first.top) * p)),
                    abs(cur.bottom - (first.bottom + (last.bottom - first.bottom) * p)),
                )
                if (dev > worst) {
                    worst = dev
                    detail = "line=$line k=$k cur=$cur first=$first last=$last"
                }
            }
        }
        return Result(worst, detail)
    }

    const val SAMPLES = 60
}
