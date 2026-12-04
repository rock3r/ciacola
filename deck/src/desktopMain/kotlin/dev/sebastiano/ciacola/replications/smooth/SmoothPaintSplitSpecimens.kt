package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

const val SMOOTH_PAINT_SPLIT_HOVER_BENCH_REF: String = "smooth.paintSplitHoverBench"

// ---------------------------------------------------------------------------------------------
// s69–s70 · smooth.paintSplitHoverBench
// ---------------------------------------------------------------------------------------------

/** Paragraph copy for `s69`–`s70`: plain runs and link runs, in order. */
internal val PAINT_SPLIT_SEGMENTS: List<Pair<String, Boolean>> = listOf(
    // Single-word links, so none wraps across lines and every hover is one clean enter and leave.
    "Start with the " to false,
    "docs" to true,
    ", skim " to false,
    "AnnotatedString" to true,
    ", compare " to false,
    "SpanStyle" to true,
    ", read the " to false,
    "source" to true,
    ", file an " to false,
    "issue" to true,
    ", attach a " to false,
    "repro" to true,
    ", wait for the " to false,
    "fix" to true,
    ", then ship the " to false,
    "release" to true,
    "." to false,
)

internal val PAINT_SPLIT_TEXT: String = PAINT_SPLIT_SEGMENTS.joinToString("") { it.first }

/** `[start, end)` ranges of the link runs in [PAINT_SPLIT_TEXT]. */
internal val PAINT_SPLIT_LINK_RANGES: List<IntRange> = buildList {
    var cursor = 0
    for ((segment, isLink) in PAINT_SPLIT_SEGMENTS) {
        if (isLink) add(cursor until cursor + segment.length)
        cursor += segment.length
    }
}

// Specimen sp are half a slide unit: 36 sp renders at 72 units on the 1920-unit stage.
internal const val PAINT_SPLIT_FONT_SP: Float = 36f
internal const val PAINT_SPLIT_LINE_HEIGHT_SP: Float = 54f

/** GitHub's light-theme link colours: a citation from outside the deck palette, on purpose. */
private val LinkBlue: Color = Color(0xFF0969DA)
private val LinkBlueHover: Color = Color(0xFF0550AE)

internal fun paintSplitStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.bodyStyle(PAINT_SPLIT_FONT_SP, FontWeight.Medium, color = color, lineHeightSp = PAINT_SPLIT_LINE_HEIGHT_SP)

/**
 * The paragraph exactly as a link-aware text component would build it: link runs carry their
 * colour, and the hovered link also gets an underline and a darker colour.
 */
internal fun paintSplitAnnotated(hovered: Int?): AnnotatedString = buildAnnotatedString {
    var linkIndex = 0
    for ((segment, isLink) in PAINT_SPLIT_SEGMENTS) {
        if (!isLink) {
            append(segment)
            continue
        }
        val style = if (linkIndex == hovered) {
            SpanStyle(color = LinkBlueHover, textDecoration = TextDecoration.Underline)
        } else {
            SpanStyle(color = LinkBlue)
        }
        withStyle(style) { append(segment) }
        linkIndex++
    }
}

/**
 * The part of an [AnnotatedString] that can change glyph geometry: the text plus only the span
 * attributes that affect shaping. Colour, background, decoration, shadow and brush are left out:
 * they only change pixels.
 */
internal data class GeometryTextKey(
    val text: String,
    val shapingSpans: List<AnnotatedString.Range<SpanStyle>>,
)

internal fun AnnotatedString.geometryKey(): GeometryTextKey = GeometryTextKey(
    text = text,
    shapingSpans = spanStyles.mapNotNull { range ->
        val s = range.item
        val shaping = SpanStyle(
            fontSize = s.fontSize,
            fontWeight = s.fontWeight,
            fontStyle = s.fontStyle,
            fontSynthesis = s.fontSynthesis,
            fontFamily = s.fontFamily,
            fontFeatureSettings = s.fontFeatureSettings,
            letterSpacing = s.letterSpacing,
            baselineShift = s.baselineShift,
            textGeometricTransform = s.textGeometricTransform,
            localeList = s.localeList,
        )
        if (shaping == SpanStyle()) null else AnnotatedString.Range(shaping, range.start, range.end)
    },
)

private const val HOVER_ENTER_AT: Float = 0.35f
private const val HOVER_EXIT_AT: Float = 0.85f
private const val FLASH_WINDOW: Float = 0.035f

/**
 * The pointer's waypoints are timed within the first [SWEEP_ACTIVE] of the sweep; the rest lets it
 * drift to a stop and the counter finish rolling to its final number.
 */
internal const val SWEEP_ACTIVE: Float = 0.88f

/** Paragraph width the counter view lays the text out at, to share the paragraph's hover timeline. */
internal const val PAINT_SPLIT_PARAGRAPH_WIDTH_UNITS: Float = 1180f
private const val TIMELINE_SAMPLES = 1200

private fun Float.sweepProgress(reducedMotion: Boolean): Float {
    val c = coerceIn(0f, 1f)
    return if (reducedMotion) (if (c > 0f) 1f else 0f) else c
}

/**
 * When the simulated pointer is over which link, from a real hit test of the pointer path against
 * the link glyph bounds of [layout] (in layout coordinates). Hover starts the moment the pointer
 * enters a link's bounds and ends the moment it leaves, wherever it happens to be moving.
 */
internal class PaintSplitHoverTimeline(layout: TextLayoutResult, pointerScale: Float) {
    private val boxes: List<List<Rect>> = PAINT_SPLIT_LINK_RANGES.map { linkLineBoxes(layout, it) }
    private val path = PointerPath(layout, boxes, pointerScale)

    /** Sweep progress values where the hovered link changes, with the link hovered after each. */
    val edges: List<Pair<Float, Int?>>

    init {
        val out = ArrayList<Pair<Float, Int?>>()
        var previous: Int? = null
        for (i in 0..TIMELINE_SAMPLES) {
            val p = i / TIMELINE_SAMPLES.toFloat()
            val hit = hitTest(pointer(p))
            if (hit != previous) {
                out += p to hit
                previous = hit
            }
        }
        edges = out
    }

    fun pointer(p: Float): Offset = path.at(p)

    fun hovered(p: Float): Int? = edges.lastOrNull { it.first <= p }?.second

    private fun hitTest(tip: Offset): Int? {
        for ((index, rects) in boxes.withIndex()) if (rects.any { it.contains(tip) }) return index
        return null
    }

    /**
     * Text relayouts caused by the hover changes up to [p]. Stock text keys its layout on the
     * whole [AnnotatedString], so every hover change is a new layout; paint-split text keys it on
     * [geometryKey] only, so hover never touches layout.
     */
    fun relayouts(p: Float, paintSplit: Boolean): Int {
        var count = 0
        var previous: Int? = null
        for ((edge, next) in edges) {
            if (edge > p) break
            val before = variantFor(previous)
            val after = variantFor(next)
            val changed = if (paintSplit) before.geometryKey() != after.geometryKey() else before != after
            if (changed) count++
            previous = next
        }
        return count
    }

    /** Progress of the most recent hover change at or before [p], or `null`. */
    fun lastEdge(p: Float): Float? = edges.lastOrNull { it.first <= p }?.first

    /** `1` right after a hover change, easing to `0` over a short window. */
    fun flash(p: Float): Float {
        val last = lastEdge(p) ?: return 0f
        return 1f - smoothstep(0f, FLASH_WINDOW, p - last)
    }
}

private val hoverVariants: List<AnnotatedString> by lazy {
    listOf(paintSplitAnnotated(null)) + PAINT_SPLIT_LINK_RANGES.indices.map { paintSplitAnnotated(it) }
}

private fun variantFor(hovered: Int?): AnnotatedString = hoverVariants[(hovered ?: -1) + 1]

/**
 * A paragraph with eight links and a simulated pointer that hovers each in turn (`view:
 * paragraph`), or the matching relayout counter (`view: counter`). Both views lay the paragraph out
 * at the same width and derive the hover timeline from the same pointer path and hit test, so two
 * instances on one slide stay in step.
 *
 * Stock mode re-measures the real hovered [AnnotatedString] on every change and flashes the
 * paragraph's layout bounds; paint-split mode lays the paragraph out once and paints the hover
 * (colour and underline) over the cached glyphs, flashing only the link it repaints.
 */
internal fun SpecimenBuilder.registerPaintSplitHoverBenchSpecimen() {
    val sweep = track(name = "sweep", beat = 1, durationMs = 4_800, curve = Curve.Preset("linear"))
    val sweepDone = float(name = "sweepDone", default = 0f, range = 0f..1f, step = 1f, label = "Sweep Complete")
    val paintSplit = float(name = "paintSplit", default = 0f, range = 0f..1f, step = 1f, label = "Paint Split")
    val view = choice(name = "view", default = "paragraph", choices = listOf("paragraph", "counter"), label = "View")
    val counterSize = float(name = "counterSizeSp", default = 110f, range = 20f..200f, step = 1f, label = "Counter Size")
    val counterAlign = choice(name = "counterAlign", default = "start", choices = listOf("start", "center", "end"), label = "Counter Align")

    content {
        val tokens = canvasTokens()
        val p = max(sweep().sweepProgress(reducedMotion), sweepDone().coerceIn(0f, 1f))
        val split = paintSplit() >= 0.5f
        val measurer = rememberTextMeasurer(cacheSize = 12)
        val style = remember(tokens.ink) { paintSplitStyle(tokens.ink) }
        val density = androidx.compose.ui.platform.LocalDensity.current
        // One slide unit in px (specimen dp are two slide units).
        val unitPx = with(density) { 0.5.dp.toPx() }
        val widthPx = (PAINT_SPLIT_PARAGRAPH_WIDTH_UNITS * unitPx).roundToInt()
        val plainLayout = remember(style, widthPx) {
            measurer.measure(variantFor(null), style, constraints = Constraints(maxWidth = widthPx))
        }
        val timeline = remember(plainLayout, unitPx) { PaintSplitHoverTimeline(plainLayout, pointerScale = unitPx * 2f) }

        if (view() == "counter") {
            val count = timeline.relayouts(p, split)
            val lastEdge = timeline.lastEdge(p)
            val rollP = if (lastEdge == null) 1f else smoothstep(0f, FLASH_WINDOW, p - lastEdge)
            val color = if (!split && count > 0) SmoothPalette.StrawberryRed else tokens.ink
            val counterStyle = remember(color, counterSize()) {
                SmoothFonts.displayStyle(counterSize(), FontWeight.ExtraBold, color = color, lineHeightSp = counterSize() * 1.1f)
            }
            val alignment = when (counterAlign()) {
                "center" -> Alignment.Center
                "end" -> Alignment.CenterEnd
                else -> Alignment.CenterStart
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = alignment) {
                RollingMetricCounter(
                    text = count.toString(),
                    fromText = (count - 1).coerceAtLeast(0).toString(),
                    progress = if (count == 0) 1f else rollP,
                    style = counterStyle,
                    reducedMotion = reducedMotion,
                )
            }
            return@content
        }

        val hovered = timeline.hovered(p)
        val flash = timeline.flash(p)
        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val constraints = Constraints(maxWidth = widthPx)
                // The plain layout is the one paint-split keeps; stock replaces it on every hover.
                val layout = if (split) plainLayout else measurer.measure(variantFor(hovered), style, constraints = constraints)
                val origin = Offset(0f, (size.height - layout.size.height) / 2f)

                if (split) {
                    drawText(plainLayout, topLeft = origin)
                    if (hovered != null) drawPaintOnlyHover(plainLayout, PAINT_SPLIT_LINK_RANGES[hovered], origin)
                } else {
                    if (flash > 0.001f) {
                        val pad = 9.dp.toPx()
                        val bounds = Rect(origin.x - pad, origin.y - pad, origin.x + layout.size.width + pad, origin.y + layout.size.height + pad)
                        drawRoundRect(SmoothPalette.StrawberryRed.copy(alpha = 0.07f * flash), bounds.topLeft, bounds.size, CornerRadius(7.dp.toPx()))
                        drawRoundRect(
                            SmoothPalette.StrawberryRed.copy(alpha = flash),
                            bounds.topLeft,
                            bounds.size,
                            CornerRadius(7.dp.toPx()),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                    drawText(layout, topLeft = origin)
                }

                drawSmoothPointer(tip = timeline.pointer(p) + origin, unit = 0.7.dp.toPx(), appear = pointerAppearance(p))
            }
        }
    }
}

private fun TextLayoutResult.lineHeightPx(): Float = if (lineCount == 0) 0f else getLineBottom(0) - getLineTop(0)

/** One box per line of a link: the union of its glyph boxes on that line, i.e. its real bounds. */
private fun linkLineBoxes(layout: TextLayoutResult, range: IntRange): List<Rect> {
    val byLine = LinkedHashMap<Int, Rect>()
    for (i in range) {
        val line = layout.getLineForOffset(i)
        val box = layout.getBoundingBox(i)
        byLine[line] = byLine[line]?.let { Rect(min(it.left, box.left), min(it.top, box.top), max(it.right, box.right), max(it.bottom, box.bottom)) } ?: box
    }
    return byLine.values.toList()
}

/**
 * A hand-driven pointer path through the eight links, in layout coordinates. Each move from one
 * link to the next is a gentle curve (a quadratic Bezier bent off the straight line by a little
 * under half a line height, so it never wanders onto another line's links), eased in and out, and
 * lands slightly past its target before settling back, without leaving the link. Targets are off
 * centre, and the pointer drifts a little while it rests on a link. Everything is seeded per link,
 * so the path, and with it the hover timeline, is the same on every frame and in every view.
 */
private class PointerPath(layout: TextLayoutResult, private val boxes: List<List<Rect>>, pointerScale: Float) {
    private val n = boxes.size
    private val lineHeight = layout.lineHeightPx()
    private val moves = ArrayList<Move>()

    init {
        val arrive = ArrayList<Offset>(n)
        val leave = ArrayList<Offset>(n)
        for ((k, rects) in boxes.withIndex()) {
            val r = rects.first()
            arrive += Offset(r.left + r.width * (0.2f + 0.18f * jitter(k, 1)), r.top + r.height * (0.42f + 0.2f * jitter(k, 2)))
            leave += Offset(r.left + r.width * (0.58f + 0.22f * jitter(k, 3)), r.top + r.height * (0.4f + 0.22f * jitter(k, 4)))
        }
        fun enterAt(k: Int) = (k + HOVER_ENTER_AT) / n * SWEEP_ACTIVE
        fun exitAt(k: Int) = (k + HOVER_EXIT_AT) / n * SWEEP_ACTIVE

        // Pick each link-to-link move from a few natural-looking candidates (arc either way, a
        // flatter arc, near-side targets): the first one that really leaves one link, crosses only
        // plain text and lands in the next, hit-tested on the same bounds as the hover itself.
        val travels = ArrayList<Move>(n - 1)
        for (k in 0 until n - 1) {
            val chosen = travelCandidates(k, leave[k], arrive[k + 1]).firstOrNull { (m, _, _) -> isCleanHop(m, k) }
                ?: travelCandidates(k, leave[k], arrive[k + 1]).first()
            travels += chosen.first.retimed(exitAt(k), enterAt(k + 1))
            leave[k] = chosen.second
            arrive[k + 1] = chosen.third
        }

        val start = Offset(-30f * pointerScale, arrive.first().y - lineHeight * 0.7f)
        val end = leave.last() + Offset(lineHeight * 1.4f, lineHeight * 0.9f)
        moves += travel(start, arrive[0], boxes[0].first(), seed = 0, styleIndex = 0).retimed(0f, enterAt(0))
        for (k in 0 until n) {
            moves += Move(enterAt(k), exitAt(k), arrive[k], leave[k], control = (arrive[k] + leave[k]) / 2f, overshoot = Offset.Zero, drift = true)
            if (k + 1 < n) moves += travels[k]
        }
        val settle = 1f - POINTER_APPEAR_SHARE
        moves += Move(exitAt(n - 1), settle, leave.last(), end, control = (leave.last() + end) / 2f + Offset(0f, -lineHeight * 0.2f), overshoot = Offset.Zero, drift = false)
        moves += Move(settle, 1f, end, end, control = end, overshoot = Offset.Zero, drift = true)
    }

    /** Candidate hops from link [k] to the next: (move, leave point, arrive point). */
    private fun travelCandidates(k: Int, leave: Offset, arrive: Offset): List<Triple<Move, Offset, Offset>> {
        val cur = boxes[k].first()
        val next = boxes[k + 1].first()
        // Near-side variants: leave from the end of this link closest to the next one, and land on
        // the side of the next link the pointer comes from.
        val leaveNear = Offset(if (next.center.x >= cur.center.x) cur.right - cur.width * 0.12f else cur.left + cur.width * 0.12f, leave.y)
        val arriveNear = Offset(if (cur.center.x >= next.center.x) next.right - next.width * (0.18f + 0.1f * jitter(k, 10)) else next.left + next.width * (0.18f + 0.1f * jitter(k, 10)), arrive.y)
        val out = ArrayList<Triple<Move, Offset, Offset>>()
        for ((from, to) in listOf(leave to arrive, leaveNear to arrive, leave to arriveNear, leaveNear to arriveNear)) {
            for (style in 0 until TRAVEL_STYLES) out += Triple(travel(from, to, next, seed = k + 1, styleIndex = style), from, to)
        }
        return out
    }

    /** True when [m] leaves link [k], crosses only plain text, and enters link `k + 1` for good. */
    private fun isCleanHop(m: Move, k: Int): Boolean {
        val seen = ArrayList<Int?>()
        for (i in 0..HOP_SAMPLES) {
            val hit = hitTest(m.at(i / HOP_SAMPLES.toFloat()))
            if (seen.lastOrNull() != hit || seen.isEmpty()) seen += hit
        }
        return seen == listOf(k, null, k + 1)
    }

    private fun hitTest(tip: Offset): Int? {
        for ((index, rects) in boxes.withIndex()) if (rects.any { it.contains(tip) }) return index
        return null
    }

    private fun travel(from: Offset, to: Offset, target: Rect, seed: Int, styleIndex: Int): Move {
        val d = to - from
        val dist = d.getDistance().coerceAtLeast(1f)
        val perp = Offset(-d.y / dist, d.x / dist)
        val baseSide = if (jitter(seed, 5) < 0.5f) -1f else 1f
        // Style 0 and 1: a gentle arc one way, then the other. Style 2: a flatter arc.
        val side = if (styleIndex == 1) -baseSide else baseSide
        val strength = if (styleIndex == 2) 0.35f else 1f
        val bend = side * strength * min(dist * (0.1f + 0.08f * jitter(seed, 6)), lineHeight * 0.38f)
        val control = (from + to) / 2f + perp * bend
        // Overshoot along the direction the curve arrives in, a few percent of the move, but only
        // as far as keeps the pointer inside the link it lands on.
        val arriveDir = (to - control).let { it / it.getDistance().coerceAtLeast(1f) }
        var amount = min(dist * (0.04f + 0.03f * jitter(seed, 7)), lineHeight * 0.5f)
        val inner = Rect(target.left + 2f, target.top + target.height * 0.15f, target.right - 2f, target.bottom - target.height * 0.15f)
        repeat(6) { if (!inner.contains(to + arriveDir * amount)) amount *= 0.5f }
        if (!inner.contains(to + arriveDir * amount)) amount = 0f
        return Move(0f, 1f, from, to, control, overshoot = arriveDir * amount, drift = false)
    }

    fun at(p: Float): Offset {
        val t = p.coerceIn(0f, 1f)
        val m = moves.firstOrNull { t <= it.t1 } ?: moves.last()
        return m.at(((t - m.t0) / (m.t1 - m.t0).coerceAtLeast(1e-6f)).coerceIn(0f, 1f))
    }

    private class Move(val t0: Float, val t1: Float, val from: Offset, val to: Offset, val control: Offset, val overshoot: Offset, val drift: Boolean) {
        fun retimed(start: Float, end: Float) = Move(start, end, from, to, control, overshoot, drift)

        /** Position at [tau] (0..1) through this move. */
        fun at(tau: Float): Offset {
            if (drift) return from + (to - from) * easeInOutCubic(tau)
            val u = smootherstep(tau)
            val inv = 1f - u
            val onCurve = from * (inv * inv) + control * (2f * inv * u) + to * (u * u)
            // Past the target late in the move, then settle back onto it by the end.
            val bump = if (tau <= 0.62f) 0f else sin(PI_F * (tau - 0.62f) / 0.38f)
            return onCurve + overshoot * bump
        }
    }
}

private const val TRAVEL_STYLES = 3
private const val HOP_SAMPLES = 240

/** A fixed pseudo-random value in [0, 1) for link [k] and a [salt], so the path is stable. */
private fun jitter(k: Int, salt: Int): Float {
    val x = sin((k * 12.9898f + salt * 78.233f)) * 43758.5453f
    return x - kotlin.math.floor(x)
}

private fun smootherstep(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * c * (c * (c * 6f - 15f) + 10f)
}

/** Paints the hover look (colour and underline) over the cached glyphs, without a new layout. */
private fun DrawScope.drawPaintOnlyHover(layout: TextLayoutResult, range: IntRange, origin: Offset) {
    val path = layout.getPathForRange(range.first, range.last + 1)
    path.translate(origin)
    clipPath(path) { drawText(layout, color = LinkBlueHover, topLeft = origin) }
    // Underline each line's slice of the link at the line's baseline.
    var lineStart = range.first
    while (lineStart <= range.last) {
        val line = layout.getLineForOffset(lineStart)
        var lineEnd = lineStart
        while (lineEnd + 1 <= range.last && layout.getLineForOffset(lineEnd + 1) == line) lineEnd++
        val left = layout.getBoundingBox(lineStart).left
        val right = layout.getBoundingBox(lineEnd).right
        val y = origin.y + layout.getLineBaseline(line) + 3.5.dp.toPx()
        drawLine(LinkBlueHover, Offset(origin.x + left, y), Offset(origin.x + right, y), strokeWidth = 2.dp.toPx())
        lineStart = lineEnd + 1
    }
}

// ---------------------------------------------------------------------------------------------
// s68 · smooth.mitosisSplit
// ---------------------------------------------------------------------------------------------

const val SMOOTH_MITOSIS_SPLIT_REF: String = "smooth.mitosisSplit"

/**
 * Draws the dividing body as a silhouette: a half-height profile along x, mirrored around the centre
 * line. The profile is the union of the two daughters (rounded pills) and a smooth bridge between
 * their inner ends, whose middle sinks as the furrow deepens and the neck thins. After the snap the
 * bridge splits into two remnants that each daughter reels back in. Working on a 1D profile keeps
 * the outline free of the bumps that blending 2D distance fields leaves where shapes overlap.
 */
private const val MITOSIS_SKSL: String = """
uniform float uCenterY;
uniform float uMid;
uniform float uRadius;
uniform float4 uLeft;   // outer edge, inner edge, half height, unused
uniform float4 uRight;  // inner edge, outer edge, half height, unused
uniform float4 uBridge; // half span, middle height, left remnant length, right remnant length
uniform float uSnapped;
uniform float uRound;
uniform half4 uColor;

float pill(float x, float a, float b, float h, float r) {
    if (x < a || x > b) return -1.0;
    float rr = min(r, min(h, (b - a) * 0.5));
    float dx = 0.0;
    if (x < a + rr) dx = a + rr - x;
    else if (x > b - rr) dx = x - (b - rr);
    return h - rr + sqrt(max(rr * rr - dx * dx, 0.0));
}

float ease(float u) {
    float c = clamp(u, 0.0, 1.0);
    return c * c * (3.0 - 2.0 * c);
}

// The torn neck starts as the tapered end of the bridge and rounds off into a blob as it is reeled in.
float remnant(float u) {
    float c = clamp(u, 0.0, 1.0);
    return mix(1.0 - ease(c), sqrt(max(1.0 - c * c, 0.0)), uRound);
}

float profile(float x) {
    float h = max(pill(x, uLeft.x, uLeft.y, uLeft.z, uRadius), pill(x, uRight.x, uRight.y, uRight.z, uRadius));
    float halfSpan = uBridge.x;
    if (halfSpan <= 0.5) return h;
    float start = uMid - halfSpan;
    float end = uMid + halfSpan;
    if (x < start || x > end) return h;
    if (uSnapped < 0.5) {
        float sideH = mix(uLeft.z, uRight.z, (x - start) / (end - start));
        float b = uBridge.y + (sideH - uBridge.y) * ease(abs(x - uMid) / halfSpan);
        return max(h, b);
    }
    // Torn neck: each remnant falls from the daughter's height to nothing over its length.
    if (x < uMid && uBridge.z > 0.5) {
        float u = (x - start) / uBridge.z;
        if (u < 1.0) h = max(h, uLeft.z * remnant(u));
    } else if (x >= uMid && uBridge.w > 0.5) {
        float u = (end - x) / uBridge.w;
        if (u < 1.0) h = max(h, uRight.z * remnant(u));
    }
    return h;
}

half4 main(float2 p) {
    // 4x4 supersampling: the profile is cheap, and unlike a slope-based distance it stays clean
    // where the outline is vertical or the profile jumps (the very ends of a pill).
    float coverage = 0.0;
    for (int i = 0; i < 4; i++) {
        float h = profile(p.x - 0.375 + 0.25 * float(i));
        if (h <= 0.0) continue;
        for (int j = 0; j < 4; j++) {
            float dy = abs(p.y - 0.375 + 0.25 * float(j) - uCenterY);
            coverage += dy < h ? 0.0625 : 0.0;
        }
    }
    return uColor * half(coverage);
}
"""

/** One daughter: centre and half size. */
internal data class MitosisCell(
    val x: Float,
    val halfWidth: Float,
    val halfHeight: Float,
    /** Jelly deformation: positive is taller and narrower. */
    val jelly: Float,
)

/** Mitosis geometry at split progress [s], in slide units relative to the specimen frame. */
internal data class MitosisShape(
    val left: MitosisCell,
    val right: MitosisCell,
    /** Inner edges, clamped so the daughters never overlap the bridge. */
    val leftInner: Float,
    val rightInner: Float,
    val bridgeHalfSpan: Float,
    val bridgeMiddle: Float,
    val snapped: Boolean,
    val leftRemnant: Float,
    val rightRemnant: Float,
    val radius: Float,
    val remnantRound: Float,
)

internal const val MITOSIS_FRAME_W: Float = 1600f
internal const val MITOSIS_FRAME_H: Float = 160f
internal const val MITOSIS_DURATION_MS: Int = 2_600
private const val MITOSIS_WHOLE_HALF_W = 460f
private const val MITOSIS_PART_HALF_W = 360f
private const val MITOSIS_HALF_H = 80f
private const val MITOSIS_FINAL_HALF_DISTANCE = 420f
private const val MITOSIS_SNAP = 0.5f
private const val PI_F = 3.1415927f

/** A damped oscillation that starts at 0 and dies out: `amplitude · e^(−decay·t) · sin(2π·hz·t)`. */
private fun damped(t: Float, amplitude: Float, decay: Float, hz: Float): Float =
    if (t <= 0f) 0f else amplitude * exp(-decay * t) * sin(2f * PI_F * hz * t)

internal fun mitosisShape(s: Float): MitosisShape {
    val p = s.coerceIn(0f, 1f)
    val mid = MITOSIS_FRAME_W / 2f
    val snapped = p >= MITOSIS_SNAP
    // Before the snap: a small breath in, then the daughters pull apart while a furrow sinks into
    // the middle and stretches into a neck that thins to nothing.
    val breath = if (p < 0.1f) sin(PI_F * p / 0.1f) else 0f
    val pull = easeInOutCubic(smoothstep(0.05f, MITOSIS_SNAP, p))
    val shrink = smoothstep(0.05f, 0.32f, p)
    val thin = 1f - 0.1f * sin(PI_F * pull)

    // After the snap, in seconds: the released tension flings each daughter a little past its
    // resting place and back, each wobbles like jelly at its own rhythm, and the torn neck is
    // reeled back in. Everything eases to exactly zero by the end so the last frame is the pill.
    val tau = ((p - MITOSIS_SNAP) * MITOSIS_DURATION_MS / 1000f).coerceAtLeast(0f)
    val rest = 1f - smoothstep(0.88f, 1f, p)
    val settle = if (snapped) 1f - exp(-5f * tau) else 0f

    fun cell(side: Float, hz: Float, delay: Float): MitosisCell {
        val fling = damped(tau, 40f, 3.0f, 1.4f) * rest
        val distance = MITOSIS_FINAL_HALF_DISTANCE * (0.93f * pull + 0.07f * settle) + fling
        val jelly = damped(tau - delay, 0.28f, 2.3f, hz) * rest
        val baseHalfW = (MITOSIS_WHOLE_HALF_W + (MITOSIS_PART_HALF_W - MITOSIS_WHOLE_HALF_W) * shrink) * (1f - 0.03f * breath)
        return MitosisCell(
            x = mid + side * distance,
            halfWidth = baseHalfW * (1f - 0.6f * jelly),
            halfHeight = MITOSIS_HALF_H * thin * (1f + 0.06f * breath) * (1f + jelly),
            jelly = jelly,
        )
    }
    val left = cell(side = -1f, hz = 2.0f, delay = 0f)
    val right = cell(side = 1f, hz = 1.75f, delay = 0.05f)
    val radius = 30f + 40f * shrink * (if (snapped) exp(-2.5f * tau) * rest else 1f)

    // The furrow is at least this wide; once the daughters part, their inner edges set the span.
    // It relaxes again after the snap, so each daughter grows back to its full pill length.
    val furrowHalf = 30f + 150f * smoothstep(0.06f, 0.28f, p) * (1f - smoothstep(0.55f, 0.8f, p))
    val leftInner = min(left.x + left.halfWidth, mid - furrowHalf + radius)
    val rightInner = max(right.x - right.halfWidth, mid + furrowHalf - radius)
    val halfSpan = (rightInner - leftInner) / 2f + radius
    val furrowDepth = 0.5f * smoothstep(0.06f, 0.28f, p)
    val bridgeMiddle = MITOSIS_HALF_H * thin * (1f - furrowDepth) * (1f - smoothstep(0.3f, MITOSIS_SNAP, p))
    val reel = if (snapped) exp(-12f * tau) else 1f
    return MitosisShape(
        left = left,
        right = right,
        leftInner = leftInner,
        rightInner = rightInner,
        bridgeHalfSpan = halfSpan,
        bridgeMiddle = bridgeMiddle,
        snapped = snapped,
        leftRemnant = halfSpan * reel,
        rightRemnant = halfSpan * reel,
        radius = radius,
        remnantRound = if (snapped) smoothstep(0f, 0.06f, tau) else 0f,
    )
}

internal const val MITOSIS_REST_EPSILON: Float = 0.001f

private class LazyMitosisShaderHolder {
    private var builder: RuntimeShaderBuilder? = null

    fun getOrCreate(): RuntimeShaderBuilder =
        builder ?: RuntimeShaderBuilder(compileOrGetSkslEffect(MITOSIS_SKSL).getOrThrow()).also { builder = it }

    fun close() {
        builder?.close()
        builder = null
    }
}

/**
 * The container of `AnnotatedString` dividing into the containers of `ShapingKey` and `PaintSpan`
 * (`split` `0..1`). It draws no text: the labels are separate deck text nodes, so they never deform.
 * At rest (0 and 1) it draws native rounded rects matching `mitosisShape(0/1)` without running SkSL.
 */
internal fun SpecimenBuilder.registerMitosisSplitSpecimen() {
    val split = float(name = "split", default = 0f, range = 0f..1f, step = 0.01f, label = "Split")
    val fill = color(name = "fill", default = Color.Unspecified, label = "Fill")
    content {
        val tokens = canvasTokens()
        val shaderHolder = remember { LazyMitosisShaderHolder() }
        val paint = remember { Paint() }
        DisposableEffect(shaderHolder) { onDispose { shaderHolder.close() } }
        val s = if (reducedMotion) (if (split() >= 0.5f) 1f else 0f) else split().coerceIn(0f, 1f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val u = size.width / MITOSIS_FRAME_W
            val cy = MITOSIS_FRAME_H / 2f * u
            val c = fill().takeIf { it != Color.Unspecified } ?: tokens.ink
            if (s <= MITOSIS_REST_EPSILON) {
                val shape = mitosisShape(0f)
                val leftEdge = (shape.left.x - shape.left.halfWidth) * u
                val rightEdge = (shape.right.x + shape.right.halfWidth) * u
                val halfH = shape.left.halfHeight * u
                val r = shape.radius * u
                drawRoundRect(
                    color = c,
                    topLeft = Offset(leftEdge, cy - halfH),
                    size = Size(rightEdge - leftEdge, halfH * 2f),
                    cornerRadius = CornerRadius(r, r),
                )
                return@Canvas
            }
            if (s >= 1f - MITOSIS_REST_EPSILON) {
                val shape = mitosisShape(1f)
                val r = shape.radius * u
                val corner = CornerRadius(r, r)
                drawRoundRect(
                    color = c,
                    topLeft = Offset((shape.left.x - shape.left.halfWidth) * u, cy - shape.left.halfHeight * u),
                    size = Size(shape.left.halfWidth * 2f * u, shape.left.halfHeight * 2f * u),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = c,
                    topLeft = Offset((shape.right.x - shape.right.halfWidth) * u, cy - shape.right.halfHeight * u),
                    size = Size(shape.right.halfWidth * 2f * u, shape.right.halfHeight * 2f * u),
                    cornerRadius = corner,
                )
                return@Canvas
            }
            val shape = mitosisShape(s)
            val builder = shaderHolder.getOrCreate()
            builder.uniform("uCenterY", cy)
            builder.uniform("uMid", MITOSIS_FRAME_W / 2f * u)
            builder.uniform("uRadius", shape.radius * u)
            builder.uniform("uLeft", (shape.left.x - shape.left.halfWidth) * u, shape.leftInner * u, shape.left.halfHeight * u, 0f)
            builder.uniform("uRight", shape.rightInner * u, (shape.right.x + shape.right.halfWidth) * u, shape.right.halfHeight * u, 0f)
            builder.uniform("uBridge", shape.bridgeHalfSpan * u, shape.bridgeMiddle * u, shape.leftRemnant * u, shape.rightRemnant * u)
            builder.uniform("uSnapped", if (shape.snapped) 1f else 0f)
            builder.uniform("uRound", shape.remnantRound)
            builder.uniform("uColor", c.red * c.alpha, c.green * c.alpha, c.blue * c.alpha, c.alpha)
            val shader = builder.makeShader()
            paint.shader = shader.asComposeShader()
            // The jelly wobble swells each daughter up to ~30% past the frame's height; paint beyond
            // the frame (the shader's own coverage keeps it exact) so the wobble is never sheared flat.
            val bleed = size.height * 0.4f
            drawIntoCanvas { it.drawRect(0f, -bleed, size.width, size.height + bleed, paint) }
            paint.shader = null
            shader.close()
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s79 · smooth.inflatingHeart
// ---------------------------------------------------------------------------------------------

const val SMOOTH_INFLATING_HEART_REF: String = "smooth.inflatingHeart"

/**
 * A heart that traces its outline (both sides at once, from the tip up to the notch), fills, then
 * inflates like a balloon: a height field over its distance field lights it from the top left,
 * with a specular glint and a soft contact shadow, while a damped spring bulges it past its size
 * and back. It ends with one lub-dub heartbeat.
 */
private const val HEART_SKSL: String = """
uniform float2 uRes;
uniform float uDraw;
uniform float uFill;
uniform float uInflate;
uniform float uScale;
uniform half3 uFillColor;
uniform half3 uShadeColor;
uniform half3 uInk;

float dot2(float2 v) { return dot(v, v); }

// Inigo Quilez's exact heart distance (tip at the origin, notch near y = 1, y up).
float sdHeart(float2 p) {
    p.x = abs(p.x);
    if (p.y + p.x > 1.0) return sqrt(dot2(p - float2(0.25, 0.75))) - sqrt(2.0) / 4.0;
    return sqrt(min(dot2(p - float2(0.0, 1.0)), dot2(p - 0.5 * max(p.x + p.y, 0.0)))) * sign(p.x - p.y);
}

// The exact distance has creases along its medial axis (a faceted gem, not a balloon), so the
// interior height uses a ring-blurred distance; the rim keeps the exact one for a clean roll-off.
float blurredDistance(float2 p) {
    // Two staggered rings (4 + 6 taps): smooth enough to hide the creases at about half the cost.
    float acc = 2.0 * sdHeart(p);
    for (int i = 0; i < 4; i++) {
        float a = float(i) * 1.5707963 + 0.785;
        acc += sdHeart(p + 0.08 * float2(cos(a), sin(a)));
    }
    for (int i = 0; i < 6; i++) {
        float a = float(i) * 1.0471976;
        acc += sdHeart(p + 0.15 * float2(cos(a), sin(a)));
    }
    return acc / 12.0;
}

float heightAt(float2 p) {
    float d = sdHeart(p);
    float db = blurredDistance(p);
    float dd = mix(d, min(db, d * 0.5), smoothstep(0.0, 0.14, -d));
    float t = clamp(-dd / 0.30, 0.0, 1.0);
    return uInflate * 0.40 * sqrt(t * (2.0 - t));
}

half4 main(float2 frag) {
    float s = min(uRes.x / 1.45, uRes.y / 1.3);
    float2 center = float2(uRes.x * 0.5, uRes.y * 0.5);
    // Heart space: centred on its middle (y = 0.5), y up, scaled by the bulge.
    float2 p = float2(frag.x - center.x, center.y - frag.y) / (s * uScale) + float2(0.0, 0.5);
    float pxUnit = 1.0 / (s * uScale);
    float d = sdHeart(p);
    half4 col = half4(0.0);

    // Contact shadow: the heart's silhouette, lower and softer, darkening the background.
    float ds = sdHeart(p + float2(0.0, 0.07 * uInflate));
    float shadow = uInflate * 0.22 * (1.0 - smoothstep(-0.05, 0.10, ds));
    col = half4(0.0, 0.0, 0.0, shadow);

    if (uFill > 0.0) {
        float cover = clamp(0.5 - d / pxUnit, 0.0, 1.0) * uFill;
        if (cover > 0.0) {
            float3 n = float3(0.0, 0.0, 1.0);
            if (uInflate > 0.0) {
                // Forward differences: three height samples instead of four.
                float e = 0.006;
                float h0 = heightAt(p);
                float hx = heightAt(p + float2(e, 0.0)) - h0;
                float hy = heightAt(p + float2(0.0, e)) - h0;
                n = normalize(float3(-hx / e, -hy / e, 1.0));
            }
            float3 l = normalize(float3(-0.45, 0.6, 0.75));
            float lit = clamp(dot(n, l) / l.z, 0.0, 1.15);
            float3 h = normalize(l + float3(0.0, 0.0, 1.0));
            float spec = pow(max(dot(n, h), 0.0), 60.0) * uInflate;
            float3 c = mix(float3(uShadeColor), float3(uFillColor), lit) + spec * 0.9;
            half4 fillCol = half4(half3(c) * half(cover), half(cover));
            col = fillCol + col * (1.0 - fillCol.a);
        }
    }

    // Outline, traced from the tip up both sides to the notch; it melts away as the heart inflates.
    float along = atan(abs(p.x), -(p.y - 0.62)) / 3.14159265;
    float w = 0.03;
    float stroke = clamp(0.5 - (abs(d) - w * 0.5) / pxUnit, 0.0, 1.0) * step(along, uDraw) * (1.0 - 0.9 * uInflate);
    half4 ink = half4(uInk * half(stroke), half(stroke));
    col = ink + col * (1.0 - ink.a);
    return col;
}
"""

private fun spring(t: Float, amplitude: Float, decay: Float, hz: Float): Float =
    if (t <= 0f) 0f else amplitude * exp(-decay * t) * sin(2f * PI_F * hz * t)

internal fun SpecimenBuilder.registerInflatingHeartSpecimen() {
    val play = track(name = "play", beat = 1, durationMs = 2_600, curve = Curve.Preset("linear"))
    val fillColor = color(name = "fill", default = SmoothPalette.GhostWhite, label = "Fill")
    val shadeColor = color(name = "shade", default = Color(0xFFF7A9B0), label = "Shade")
    val inkColor = color(name = "ink", default = SmoothPalette.OliveInk, label = "Outline")
    content {
        val effect = remember { compileOrGetSkslEffect(HEART_SKSL).getOrThrow() }
        val builder = remember(effect) { RuntimeShaderBuilder(effect) }
        val paint = remember { Paint() }
        DisposableEffect(builder) { onDispose { builder.close() } }
        val t = if (reducedMotion) (if (play() > 0f) 1f else 0f) else play().coerceIn(0f, 1f)
        val seconds = t * 2.6f
        // 0.00–0.85 s outline, then the fill lands, inflates on a spring, and one heartbeat at ~2 s.
        val draw = smoothstep(0f, 0.33f, t)
        val fill = smoothstep(0.31f, 0.35f, t)
        val inflate = smoothstep(0.34f, 0.6f, t)
        val bulge = if (seconds < 0.9f) 0f else spring(seconds - 0.9f, 0.16f, 4.2f, 2.1f)
        val beat = smoothstep(0.74f, 0.78f, t) * (1f - smoothstep(0.78f, 0.82f, t)) * 0.09f +
            smoothstep(0.82f, 0.85f, t) * (1f - smoothstep(0.85f, 0.9f, t)) * 0.06f
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            builder.uniform("uRes", size.width, size.height)
            builder.uniform("uDraw", draw)
            builder.uniform("uFill", fill)
            builder.uniform("uInflate", inflate)
            builder.uniform("uScale", (0.9f + 0.1f * inflate) * (1f + bulge + beat))
            val f = fillColor()
            val sh = shadeColor()
            val ink = inkColor()
            builder.uniform("uFillColor", f.red, f.green, f.blue)
            builder.uniform("uShadeColor", sh.red, sh.green, sh.blue)
            builder.uniform("uInk", ink.red, ink.green, ink.blue)
            val shader = builder.makeShader()
            paint.shader = shader.asComposeShader()
            drawIntoCanvas { it.drawRect(0f, 0f, size.width, size.height, paint) }
            paint.shader = null
            shader.close()
        }
    }
}
