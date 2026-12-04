package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------
// s36 · smooth.meltingFace
// ---------------------------------------------------------------------------------------------

const val SMOOTH_MELTING_FACE_REF: String = "smooth.meltingFace"

/*
 * A line-art 🙂 that melts into the monochrome Noto Emoji 🫠 (`melt` 0..1).
 *
 * Everything is in Noto Emoji font units (2048 per em, y up, glyph centred on x = 1300). The rig
 * reuses the glyphs' own outlines: the smile's eyes and mouth contours tween control point by
 * control point into the melted face's, and the face ring (a stroked centre line) tweens from a
 * circle into the centre line of the melted outline, whose drips grow out of the bottom arc. The
 * last stretch cross-fades into the real glyph laid out exactly
 * like the deck's `text` node, so `melt = 1` is that node pixel for pixel.
 */

/** The node frame the specimen replaces, in stage units: a 220 × 220 box. */
private const val MELT_BOX = 220f
private const val MELT_FONT_SIZE = 160f
private const val MELT_LINE_HEIGHT = 190f
private const val UNITS_PER_EM = 2048f
private const val GLYPH_CENTER_X = 1300f

/** Ring stroke width (font units) of the regular-weight glyphs. */
private const val RING_STROKE = 80f
private const val DRIP_STROKE = 76f

/** The smiley starts a little smaller and higher, its ring sized to the melted face's head. */
private const val START_SCALE = 0.844f
private const val START_CENTER_Y = 1080f
private const val SMILE_CENTER_Y = 700f
private const val HEAD_CENTER_Y = 861f
private const val START_RADIUS = 1000f * START_SCALE

/** Outline points below this height (on the melted face) belong to the drips. */
private const val DRIP_LEVEL = 560f
private const val DEPTH_BLUR = 16

/** Where the rig hands over to the real glyph. */
private const val RIG_END = 0.86f

private const val MELT_TEXT = "\uD83E\uDEE0"
private const val PI_F = PI.toFloat()

/** Precomputed start and end geometry; immutable and shared. */
private object MeltRig {
    val n: Int = MELT_OUTLINE.size / 2
    val endX = FloatArray(n) { MELT_OUTLINE[2 * it] }
    val endY = FloatArray(n) { MELT_OUTLINE[2 * it + 1] }
    val startX = FloatArray(n)
    val startY = FloatArray(n)

    /** 0 on the head, up to 1 at the deepest drip tip. */
    val depth = FloatArray(n)

    /** [depth] blurred along the outline: how long a point waits before it runs. */
    val lag = FloatArray(n)

    /** 0 high on the face, 1 on its lower half (where the wax bulges as it sags). */
    val low = FloatArray(n)

    val smileMouth = toStart(SMILE_MOUTH)
    val smileLeftEye = toStart(SMILE_LEFT_EYE)
    val smileRightEye = toStart(SMILE_RIGHT_EYE)
    val startLeftEyeCy = eyeCenterY(smileLeftEye)
    val startRightEyeCy = eyeCenterY(smileRightEye)
    val endLeftEyeCy = eyeCenterY(MELT_LEFT_EYE)
    val endRightEyeCy = eyeCenterY(MELT_RIGHT_EYE)

    init {
        // The outline starts at the top and runs counter-clockwise: down the left wall, along the
        // drips, up the right wall. The drip run maps onto the circle's bottom arc by index, the
        // rest by angle around the head, so the head stays round while the arc unfurls into drips.
        val first = (0 until n).first { endY[it] < DRIP_LEVEL }
        val last = (0 until n).last { endY[it] < DRIP_LEVEL }
        val a0 = angleOf(first)
        val a1 = angleOf(last).let { if (it < a0) it + 2f * PI_F else it }
        var deepest = 1f
        for (i in 0 until n) deepest = maxOf(deepest, DRIP_LEVEL - endY[i])
        for (i in 0 until n) {
            val a = if (i in first..last) a0 + (a1 - a0) * (i - first) / (last - first).toFloat() else angleOf(i)
            startX[i] = GLYPH_CENTER_X + START_RADIUS * cos(a)
            startY[i] = START_CENTER_Y + START_RADIUS * sin(a)
            depth[i] = if (i in first..last) ((DRIP_LEVEL - endY[i]) / deepest).coerceIn(0f, 1f) else 0f
            low[i] = smoothstep(START_CENTER_Y, START_CENTER_Y - START_RADIUS, startY[i])
        }
        // A blurred depth drives the timing, so neighbours move together and the bottom edge
        // stays smooth while the drips run, instead of crinkling point by point.
        for (i in 0 until n) {
            var acc = 0f
            var wsum = 0f
            for (k in -DEPTH_BLUR..DEPTH_BLUR) {
                val w = 1f - abs(k) / (DEPTH_BLUR + 1f)
                acc += w * depth[(i + k + n) % n]
                wsum += w
            }
            lag[i] = acc / wsum
        }
    }

    private fun angleOf(i: Int): Float {
        val a = atan2(endY[i] - HEAD_CENTER_Y, endX[i] - GLYPH_CENTER_X)
        return if (a < 0f) a + 2f * PI_F else a
    }

    /** The smile's feature contour scaled into the smaller, higher starting face. */
    private fun toStart(src: FloatArray): FloatArray {
        val out = src.copyOf()
        forEachPoint(src) { xi ->
            out[xi] = GLYPH_CENTER_X + (src[xi] - GLYPH_CENTER_X) * START_SCALE
            out[xi + 1] = START_CENTER_Y + (src[xi + 1] - SMILE_CENTER_Y) * START_SCALE
        }
        return out
    }
}

/** Calls [block] with the index of every x coordinate in a flat `[op, coords…]` contour. */
private inline fun forEachPoint(c: FloatArray, block: (Int) -> Unit) {
    var i = 0
    while (i < c.size) {
        val count = when (c[i].toInt()) {
            2 -> 2
            else -> 1
        }
        for (p in 0 until count) block(i + 1 + 2 * p)
        i += 1 + 2 * count
    }
}

/** Font units → canvas pixels for one frame. */
private class GlyphSpace(val originX: Float, val baselineY: Float, val scale: Float) {
    fun x(u: Float): Float = originX + (u - GLYPH_CENTER_X) * scale
    fun y(u: Float): Float = baselineY - u * scale
}

/** The real glyph laid out like the deck's `text` node, re-measured only when the box resizes. */
private class MeltGlyphCache {
    private var key: Long = Long.MIN_VALUE
    private var layout: TextLayoutResult? = null

    fun layout(scope: DrawScope, measurer: TextMeasurer, boxPx: Float, ink: Color): TextLayoutResult {
        val widthPx = boxPx.roundToInt().coerceAtLeast(1)
        val k = (widthPx.toLong() shl 32) or (ink.value.toLong() and 0xFFFFFFFFL)
        layout?.let { if (k == key) return it }
        val unitPx = boxPx / MELT_BOX
        val toSp = 1f / (scope.density * scope.fontScale)
        val style = SmoothFonts.emojiStyle(MELT_FONT_SIZE * unitPx * toSp, color = ink).copy(
            lineHeight = (MELT_LINE_HEIGHT * unitPx * toSp).sp,
            textAlign = TextAlign.Center,
        )
        val result = measurer.measure(MELT_TEXT, style, constraints = Constraints.fixedWidth(widthPx))
        key = k
        layout = result
        return result
    }
}

/** Per-frame mutable paths, reused so a frame allocates nothing. */
private class MeltPaths {
    val ring = Path()
    val features = Path()
    val ringX = FloatArray(MeltRig.n)
    val ringY = FloatArray(MeltRig.n)
}

private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

/**
 * The ring centre line at rig progress [r] (0 = round smiley, 1 = melted outline). Two overlapping
 * moves: first the wax slumps (the whole ring sinks, its lower half sagging and bulging into a
 * pear), then the slumped bottom runs into the drips, the deepest tips last.
 */
private fun ringPose(r: Float, outX: FloatArray, outY: FloatArray) {
    val rig = MeltRig
    val slump = smoothstep(0f, 0.6f, r)
    val run = smoothstep(0.22f, 1f, r)
    for (i in 0 until rig.n) {
        val low = rig.low[i]
        val side = sign(rig.startX[i] - GLYPH_CENTER_X)
        val sx = rig.startX[i] + side * SLUMP_BULGE * low * (1f - low * 0.5f) * slump
        val sy = rig.startY[i] - (SLUMP_SINK + SLUMP_SAG * low) * slump
        val e = run.pow(1f + 1.2f * rig.lag[i])
        outX[i] = lerp(sx, rig.endX[i], e)
        outY[i] = lerp(sy, rig.endY[i], e)
    }
}

private const val SLUMP_SINK = 50f
private const val SLUMP_SAG = 170f
private const val SLUMP_BULGE = 90f

/** Appends a closed, smoothed path through the ring points (quadratics through midpoints). */
private fun Path.addRing(xs: FloatArray, ys: FloatArray, g: GlyphSpace) {
    val n = xs.size
    moveTo(g.x((xs[n - 1] + xs[0]) / 2f), g.y((ys[n - 1] + ys[0]) / 2f))
    for (i in 0 until n) {
        val j = (i + 1) % n
        quadraticTo(g.x(xs[i]), g.y(ys[i]), g.x((xs[i] + xs[j]) / 2f), g.y((ys[i] + ys[j]) / 2f))
    }
    close()
}

/**
 * Appends a feature contour tweened from [from] to [to]. [progress] maps a control point (its start
 * x, y) to its own 0..1 progress, and [warp] adds a transient offset that must vanish at 0 and 1.
 */
private inline fun Path.addFeature(
    from: FloatArray,
    to: FloatArray,
    g: GlyphSpace,
    progress: (x: Float, y: Float) -> Float,
    warp: (x: Float, y: Float, t: Float, out: FloatArray) -> Unit,
    scratch: FloatArray,
) {
    var i = 0
    while (i < from.size) {
        val op = from[i].toInt()
        val count = if (op == 2) 2 else 1
        for (p in 0 until count) {
            val xi = i + 1 + 2 * p
            val t = progress(from[xi], from[xi + 1])
            scratch[0] = lerp(from[xi], to[xi], t)
            scratch[1] = lerp(from[xi + 1], to[xi + 1], t)
            warp(from[xi], from[xi + 1], t, scratch)
            scratch[2 + 2 * p] = g.x(scratch[0])
            scratch[3 + 2 * p] = g.y(scratch[1])
        }
        when (op) {
            0 -> moveTo(scratch[2], scratch[3])
            1 -> lineTo(scratch[2], scratch[3])
            else -> quadraticTo(scratch[2], scratch[3], scratch[4], scratch[5])
        }
        i += 1 + 2 * count
    }
    close()
}

/** Eye centre (font units) of a flat contour, for the squash-and-stretch warp. */
private fun eyeCenterY(c: FloatArray): Float {
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    forEachPoint(c) { lo = min(lo, c[it + 1]); hi = maxOf(hi, c[it + 1]) }
    return (lo + hi) / 2f
}

private const val MOUTH_LEFT = 846f * START_SCALE + GLYPH_CENTER_X * (1f - START_SCALE)
private const val MOUTH_RIGHT = 1754f * START_SCALE + GLYPH_CENTER_X * (1f - START_SCALE)

/** Builds the eyes and mouth at rig progress [r] into [path]. */
private fun featuresPose(r: Float, path: Path, g: GlyphSpace, scratch: FloatArray) {
    val rig = MeltRig
    // The right eye goes first and further; the left one lags, so the gaze slides out of true.
    val tr = smoothstep(0.04f, 0.86f, r)
    val tl = smoothstep(0.2f, 1f, r)
    fun eyeWarp(t: Float, startCy: Float, endCy: Float, out: FloatArray) {
        // Squash and stretch: the eye drips longer while it slides, then firms up again.
        val stretch = 0.16f * sin(PI_F * t)
        val cy = lerp(startCy, endCy, t)
        out[1] = cy + (out[1] - cy) * (1f + stretch) - 40f * stretch
    }
    path.addFeature(
        rig.smileRightEye, MELT_RIGHT_EYE, g,
        progress = { _, _ -> tr },
        warp = { _, _, t, out -> eyeWarp(t, rig.startRightEyeCy, rig.endRightEyeCy, out) },
        scratch = scratch,
    )
    path.addFeature(
        rig.smileLeftEye, MELT_LEFT_EYE, g,
        progress = { _, _ -> tl },
        warp = { _, _, t, out -> eyeWarp(t, rig.startLeftEyeCy, rig.endLeftEyeCy, out) },
        scratch = scratch,
    )
    // The smile droops from its right corner first, sagging in the middle as it skews.
    path.addFeature(
        rig.smileMouth, MELT_MOUTH, g,
        progress = { x, _ ->
            val xn = ((x - MOUTH_LEFT) / (MOUTH_RIGHT - MOUTH_LEFT)).coerceIn(0f, 1f)
            smoothstep(0.02f + 0.18f * (1f - xn), 0.82f + 0.18f * (1f - xn), r)
        },
        warp = { x, _, t, out ->
            val xn = ((x - MOUTH_LEFT) / (MOUTH_RIGHT - MOUTH_LEFT)).coerceIn(0f, 1f)
            val belly = sin(PI_F * xn)
            out[1] -= sin(PI_F * t) * (90f * xn * xn + 50f * belly)
        },
        scratch = scratch,
    )
}

/**
 * `🙂` melting into the monochrome Noto Emoji `🫠` for `s36` (`melt` 0..1, driven by a `change`
 * build). It draws in the node's 220-unit square, centred, so at `melt = 1` it is exactly the
 * `text` node it replaced.
 */
internal fun SpecimenBuilder.registerMeltingFaceSpecimen() {
    val melt = float(name = "melt", default = 0f, range = 0f..1f, step = 0.01f, label = "Melt")
    // Fraction of the node the face fills; the margin leaves room for the ring's stroke and the enter overshoot.
    val fill = float(name = "fill", default = 1f, range = 0.5f..1f, step = 0.01f, label = "Fill")
    content {
        val tokens = canvasTokens()
        val measurer = rememberTextMeasurer(cacheSize = 2)
        val glyphCache = remember { MeltGlyphCache() }
        val paths = remember { MeltPaths() }
        val scratch = remember { FloatArray(6) }
        val raw = melt().coerceIn(0f, 1f)
        val m = if (reducedMotion) (if (raw >= 0.5f) 1f else 0f) else raw
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val boxPx = min(size.width, size.height) * fill()
            val left = (size.width - boxPx) / 2f
            val top = (size.height - boxPx) / 2f
            val ink = tokens.ink
            val layout = glyphCache.layout(this, measurer, boxPx, ink)
            val glyphAlpha = smoothstep(RIG_END, 1f, m)
            if (glyphAlpha >= 1f) {
                drawText(layout, topLeft = Offset(left, top))
                return@Canvas
            }
            val unitPx = boxPx / MELT_BOX
            val g = GlyphSpace(
                originX = left + boxPx / 2f,
                baselineY = top + layout.firstBaseline,
                scale = MELT_FONT_SIZE * unitPx / UNITS_PER_EM,
            )
            val r = (m / RIG_END).coerceIn(0f, 1f)
            ringPose(r, paths.ringX, paths.ringY)
            paths.ring.rewind()
            paths.ring.addRing(paths.ringX, paths.ringY, g)
            paths.features.rewind()
            featuresPose(r, paths.features, g, scratch)
            val strokeWidth = lerp(RING_STROKE, DRIP_STROKE, r) * g.scale
            val ringStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
            // The rig already matches the glyph: the glyph fades in over the solid rig, and only
            // then does the rig fade out under the solid glyph, so the ink never thins.
            val rigAlpha = 1f - smoothstep(0.45f, 1f, glyphAlpha)
            drawPath(paths.ring, ink, alpha = rigAlpha, style = ringStroke)
            drawPath(paths.features, ink, alpha = rigAlpha)
            if (glyphAlpha > 0f) {
                drawText(layout, topLeft = Offset(left, top), alpha = smoothstep(0f, 0.55f, glyphAlpha))
            }
        }
    }
}

// Glyph data, extracted from the bundled NotoEmoji-VariableFont_wght.ttf at wght 400. Contours are
// flat `[op, coords…]` arrays (0 = moveTo x y, 1 = lineTo x y, 2 = quadTo cx cy x y) in font units;
// each smile contour has the same op sequence as its melted counterpart, so they tween point by
// point. MELT_OUTLINE is the centre line of the melted ring, 200 points from the top, counter-clockwise.

private val SMILE_MOUTH: FloatArray = floatArrayOf(
    0f, 1300f, 182f, 2f, 1063f, 182f, 846f, 328f, 1f, 890f, 395f, 2f,
    1089f, 262f, 1300f, 262f, 2f, 1511f, 262f, 1710f, 395f, 1f, 1754f, 328f,
    2f, 1537f, 182f, 1300f, 182f,
)
private val SMILE_LEFT_EYE: FloatArray = floatArrayOf(
    0f, 938f, 780f, 2f, 886f, 780f, 849.5f, 821f, 2f, 813f, 862f, 813f,
    930f, 2f, 813f, 998f, 849.5f, 1039f, 2f, 886f, 1080f, 938f, 1080f, 2f,
    990f, 1080f, 1026.5f, 1039f, 2f, 1063f, 998f, 1063f, 930f, 2f, 1063f, 862f,
    1026.5f, 821f, 2f, 990f, 780f, 938f, 780f,
)
private val SMILE_RIGHT_EYE: FloatArray = floatArrayOf(
    0f, 1662f, 780f, 2f, 1610f, 780f, 1573.5f, 821f, 2f, 1537f, 862f, 1537f,
    930f, 2f, 1537f, 998f, 1573.5f, 1039f, 2f, 1610f, 1080f, 1662f, 1080f, 2f,
    1714f, 1080f, 1750.5f, 1039f, 2f, 1787f, 998f, 1787f, 930f, 2f, 1787f, 862f,
    1750.5f, 821f, 2f, 1714f, 780f, 1662f, 780f,
)
private val MELT_MOUTH: FloatArray = floatArrayOf(
    0f, 1359f, 570f, 2f, 1135f, 570f, 928f, 774f, 1f, 981f, 833f, 2f,
    1169f, 650f, 1360f, 650f, 2f, 1492f, 650f, 1631f, 734f, 1f, 1670f, 666f,
    2f, 1513f, 570f, 1359f, 570f,
)
private val MELT_LEFT_EYE: FloatArray = floatArrayOf(
    0f, 1015f, 1087f, 2f, 969f, 1087f, 937.5f, 1124.5f, 2f, 906f, 1162f, 906f,
    1217f, 2f, 906f, 1272f, 937.5f, 1309.5f, 2f, 969f, 1347f, 1015f, 1347f, 2f,
    1061f, 1347f, 1092.5f, 1309.5f, 2f, 1124f, 1272f, 1124f, 1217f, 2f, 1124f, 1162f,
    1092.5f, 1124.5f, 2f, 1061f, 1087f, 1015f, 1087f,
)
private val MELT_RIGHT_EYE: FloatArray = floatArrayOf(
    0f, 1525f, 931f, 2f, 1479f, 931f, 1447.5f, 968.5f, 2f, 1416f, 1006f, 1416f,
    1061f, 2f, 1416f, 1116f, 1447.5f, 1153.5f, 2f, 1479f, 1191f, 1525f, 1191f, 2f,
    1571f, 1191f, 1602.5f, 1153.5f, 2f, 1634f, 1116f, 1634f, 1061f, 2f, 1634f, 1006f,
    1602.5f, 968.5f, 2f, 1571f, 931f, 1525f, 931f,
)
private val MELT_OUTLINE: FloatArray = floatArrayOf(
    1300f, 1700f, 1262f, 1699f, 1224f, 1697f, 1185f, 1693f, 1147f, 1687f, 1110f, 1680f,
    1072f, 1671f, 1035f, 1660f, 999f, 1647f, 963f, 1633f, 928f, 1617f, 894f, 1600f,
    861f, 1581f, 828f, 1560f, 796f, 1538f, 766f, 1515f, 737f, 1490f, 708f, 1464f,
    681f, 1436f, 656f, 1408f, 631f, 1378f, 608f, 1347f, 587f, 1315f, 567f, 1282f,
    549f, 1249f, 532f, 1214f, 516f, 1179f, 503f, 1143f, 491f, 1106f, 481f, 1069f,
    472f, 1032f, 466f, 994f, 461f, 956f, 458f, 917f, 456f, 879f, 456f, 841f,
    458f, 802f, 461f, 764f, 466f, 726f, 472f, 688f, 479f, 650f, 486f, 612f,
    493f, 574f, 498f, 536f, 501f, 498f, 502f, 459f, 502f, 421f, 500f, 382f,
    498f, 344f, 494f, 306f, 490f, 268f, 485f, 229f, 480f, 191f, 476f, 153f,
    476f, 115f, 482f, 77f, 498f, 42f, 523f, 13f, 557f, -4f, 595f, -9f,
    633f, -1f, 664f, 20f, 684f, 53f, 694f, 90f, 697f, 128f, 700f, 167f,
    713f, 203f, 739f, 230f, 776f, 241f, 813f, 232f, 840f, 206f, 853f, 170f,
    856f, 132f, 858f, 93f, 865f, 55f, 880f, 20f, 906f, -7f, 942f, -20f,
    981f, -21f, 1018f, -13f, 1053f, 2f, 1090f, -6f, 1121f, -28f, 1136f, -61f,
    1136f, -100f, 1136f, -138f, 1136f, -177f, 1138f, -215f, 1148f, -252f, 1171f, -282f,
    1205f, -299f, 1243f, -302f, 1280f, -292f, 1310f, -268f, 1327f, -234f, 1330f, -196f,
    1330f, -157f, 1327f, -119f, 1324f, -80f, 1319f, -42f, 1316f, -4f, 1315f, 35f,
    1316f, 73f, 1330f, 108f, 1358f, 135f, 1394f, 146f, 1432f, 143f, 1466f, 124f,
    1487f, 93f, 1494f, 55f, 1493f, 17f, 1491f, -21f, 1489f, -60f, 1489f, -98f,
    1498f, -135f, 1523f, -164f, 1558f, -180f, 1596f, -181f, 1632f, -170f, 1660f, -144f,
    1674f, -108f, 1675f, -70f, 1674f, -31f, 1673f, 7f, 1672f, 46f, 1672f, 84f,
    1672f, 123f, 1672f, 161f, 1675f, 199f, 1689f, 235f, 1714f, 264f, 1749f, 279f,
    1787f, 277f, 1820f, 259f, 1841f, 227f, 1850f, 190f, 1852f, 151f, 1856f, 113f,
    1865f, 76f, 1884f, 43f, 1914f, 19f, 1951f, 9f, 1989f, 9f, 2026f, 20f,
    2056f, 43f, 2075f, 77f, 2084f, 114f, 2086f, 152f, 2084f, 191f, 2081f, 229f,
    2079f, 268f, 2079f, 306f, 2080f, 344f, 2082f, 383f, 2085f, 421f, 2089f, 459f,
    2095f, 497f, 2101f, 535f, 2108f, 573f, 2115f, 611f, 2122f, 649f, 2129f, 687f,
    2135f, 725f, 2139f, 763f, 2142f, 801f, 2144f, 840f, 2144f, 878f, 2142f, 917f,
    2139f, 955f, 2134f, 993f, 2128f, 1031f, 2120f, 1068f, 2109f, 1106f, 2098f, 1142f,
    2084f, 1178f, 2069f, 1213f, 2052f, 1248f, 2033f, 1282f, 2014f, 1315f, 1992f, 1347f,
    1969f, 1377f, 1945f, 1407f, 1919f, 1436f, 1892f, 1463f, 1864f, 1489f, 1835f, 1514f,
    1804f, 1538f, 1773f, 1560f, 1740f, 1580f, 1707f, 1599f, 1672f, 1617f, 1637f, 1633f,
    1602f, 1647f, 1565f, 1660f, 1529f, 1671f, 1491f, 1680f, 1454f, 1687f, 1415f, 1693f,
    1377f, 1697f, 1339f, 1699f,
)
