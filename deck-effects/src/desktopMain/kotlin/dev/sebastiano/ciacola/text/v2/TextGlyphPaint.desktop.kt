package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import dev.sebastiano.ciacola.effects.v2.GlyphPaint
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Shader

/**
 * Paints a text piece with its [GlyphPaint] (`outlineDraw`, `auroraFill`) in place of its normal
 * paint, in the piece's own coordinates. `null` paints the piece normally.
 */
internal object TextGlyphPainter {

    /** Dash gap long enough that no glyph contour reaches a second dash. */
    private const val DASH_GAP_PX: Float = 1_000_000f

    private val reusablePaint = ThreadLocal.withInitial { SkiaPaint() }

    /**
     * Paints [layout] with [glyph]. [originX] and [originY] place the piece inside its text box, so
     * an aurora field runs on across pieces; [inkBounds] (piece coordinates) bounds the layers.
     */
    fun paint(
        canvas: Canvas,
        layout: TextLayoutResult,
        glyph: GlyphPaint?,
        originX: Float,
        originY: Float,
        inkBounds: SkiaRect?,
    ) {
        when (glyph) {
            null -> TextPainter.paint(canvas, layout)
            is GlyphPaint.Outline -> paintOutline(canvas, layout, glyph, inkBounds)
            is GlyphPaint.Aurora -> paintAurora(canvas, layout, glyph, originX, originY, inkBounds)
        }
    }

    private fun layerBounds(layout: TextLayoutResult, inkBounds: SkiaRect?, pad: Float): SkiaRect {
        val w = layout.size.width.toFloat()
        val h = layout.size.height.toFloat()
        // Ink can overhang the layout box (italics, accents): an unverified piece gets a line of slack.
        val ink = inkBounds ?: SkiaRect.makeLTRB(-h, -h, w + h, h * 2f)
        return SkiaRect.makeLTRB(ink.left - pad, ink.top - pad, ink.right + pad, ink.bottom + pad)
    }

    private fun paintOutline(canvas: Canvas, layout: TextLayoutResult, glyph: GlyphPaint.Outline, inkBounds: SkiaRect?) {
        val native = canvas.nativeCanvas
        val fill = glyph.fillAlpha.coerceIn(0f, 1f)
        if (fill >= 0.999f) {
            TextPainter.paint(canvas, layout)
        } else if (fill > 0.002f) {
            val paint = reusablePaint.get()
            paint.reset()
            paint.color = ((fill * 255f + 0.5f).toInt().coerceIn(0, 255)) shl 24
            native.saveLayer(layerBounds(layout, inkBounds, 0f), paint)
            try {
                TextPainter.paint(canvas, layout)
            } finally {
                native.restore()
            }
        }
        if (glyph.strokeColor.alpha <= 0.002f || !(glyph.dashPx > 0.25f)) return
        // Skia dashes each contour from its own start, so every glyph contour traces at once.
        val dash = if (glyph.dashPx.isFinite()) PathEffect.dashPathEffect(floatArrayOf(glyph.dashPx, DASH_GAP_PX), 0f) else null
        // TextPainter.paint always passes its own draw style, so the stroke does not stick to the
        // layout's next normal paint.
        layout.multiParagraph.paint(
            canvas = canvas,
            color = glyph.strokeColor,
            drawStyle = Stroke(width = glyph.strokeWidthPx, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash),
        )
    }

    private fun paintAurora(
        canvas: Canvas,
        layout: TextLayoutResult,
        glyph: GlyphPaint.Aurora,
        originX: Float,
        originY: Float,
        inkBounds: SkiaRect?,
    ) {
        val native = canvas.nativeCanvas
        val bounds = layerBounds(layout, inkBounds, 0f)
        val shader = AuroraShader.make(glyph, originX, originY)
        if (shader == null) {
            TextPainter.paint(canvas, layout)
            return
        }
        native.saveLayer(bounds, null)
        try {
            TextPainter.paint(canvas, layout)
            val paint = reusablePaint.get()
            paint.reset()
            paint.shader = shader
            // Source-atop keeps the glyph coverage and moves its colour `mix` of the way to the light.
            paint.blendMode = SkiaBlendMode.SRC_ATOP
            paint.alpha = (glyph.mix.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            native.drawRect(bounds, paint)
            paint.shader = null
        } finally {
            native.restore()
            shader.close()
        }
    }
}

/**
 * SkSL field for [GlyphPaint.Aurora]: three soft lights drifting on closed orbits across the text
 * box. Every orbit frequency is a whole number of cycles, so a whole-number `speed` loops
 * seamlessly, and the result depends only on the phase.
 */
internal object AuroraShader {
    private const val SKSL: String = """
        uniform float2 uOrigin;
        uniform float2 uBox;
        uniform float uPhase;
        uniform float uRadius;
        uniform float4 uC0;
        uniform float4 uC1;
        uniform float4 uC2;

        float weight(float2 q, float2 c, float r) {
            float2 d = (q - c) / r;
            float k = 1.0 + dot(d, d);
            return 1.0 / (k * k);
        }

        half4 main(float2 p) {
            float2 q = p + uOrigin;
            float a = uPhase * 6.2831853;
            float2 c0 = uBox * float2(0.18 + 0.16 * sin(a), 0.35 + 0.45 * cos(a));
            float2 c1 = uBox * float2(0.52 + 0.22 * sin(a + 2.1), 0.65 + 0.45 * sin(2.0 * a + 0.4));
            float2 c2 = uBox * float2(0.84 + 0.14 * cos(a + 4.2), 0.4 + 0.5 * cos(2.0 * a + 1.3));
            float w0 = weight(q, c0, uRadius);
            float w1 = weight(q, c1, uRadius);
            float w2 = weight(q, c2, uRadius);
            return half4((uC0 * w0 + uC1 * w1 + uC2 * w2) / (w0 + w1 + w2));
        }
    """

    /** The field for [glyph] seen from a piece at ([originX], [originY]), or `null` when unavailable. */
    fun make(glyph: GlyphPaint.Aurora, originX: Float, originY: Float): Shader? {
        val effect = compileOrGetSkslEffect(SKSL).getOrNull() ?: return null
        val colors = glyph.colors
        if (colors.isEmpty()) return null
        val builder = RuntimeShaderBuilder(effect)
        return try {
            builder.uniform("uOrigin", originX, originY)
            builder.uniform("uBox", glyph.boxWidth.coerceAtLeast(1f), glyph.boxHeight.coerceAtLeast(1f))
            builder.uniform("uPhase", glyph.phase)
            builder.uniform("uRadius", glyph.radiusPx.coerceAtLeast(1f))
            for (i in 0 until 3) {
                // Two colours alternate around the three lights; colours are premultiplied.
                val c = colors[if (i < colors.size) i else i % colors.size]
                builder.uniform("uC$i", c.red * c.alpha, c.green * c.alpha, c.blue * c.alpha, c.alpha)
            }
            builder.makeShader()
        } finally {
            builder.close()
        }
    }
}
