package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

const val SMOOTH_BIDI_DRAG_SELECT_REF: String = "smooth.bidiDragSelect"
const val SMOOTH_BIDI_MEMORY_VS_SCREEN_REF: String = "smooth.bidiMemoryVsScreen"
const val SMOOTH_SPLIT_CARET_REF: String = "smooth.splitCaret"
const val SMOOTH_PREFIX_TELEPORT_REF: String = "smooth.prefixTeleport"
const val SMOOTH_GHOST_COPY_SELECTION_REF: String = "smooth.ghostCopySelection"
const val SMOOTH_LINK_HOVER_WIPE_REF: String = "smooth.linkHoverWipe"

// ---------------------------------------------------------------------------------------------
// Shared samples and measurements (also asserted by tests against the deck copy)
// ---------------------------------------------------------------------------------------------

internal const val ASCII_SELECTION_SAMPLE: String = "Streaming words settle cleanly."

/** Mixed-direction sample shared by `s55`–`s57`, laid out in an LTR paragraph. */
internal const val BIDI_SELECTION_SAMPLE: String = "שלום 123 (abc)"
internal const val BIDI_SELECTION_FONT_SP: Float = 44f

/** Logical selection range `[start, end)` shown on `s57`. */
internal const val BIDI_RANGE_START: Int = 2
internal const val BIDI_RANGE_END: Int = 10

/** `s58`–`s59`: offset 4 sits exactly between the RTL run `[0, 4)` and the LTR run `[4, 8)`. */
internal const val SPLIT_CARET_SAMPLE: String = "שלום abc"
internal const val SPLIT_CARET_OFFSET: Int = 4
internal const val SPLIT_CARET_FONT_SP: Float = 48f

/** `s60`: streamed Hebrew followed by digits; the digits reorder already-visible glyphs. */
internal const val PREFIX_TELEPORT_SAMPLE: String = "שלום 2024"
internal const val PREFIX_TELEPORT_FONT_SP: Float = 56f

/** Number of characters revealed in the still / reduced-motion frame of `s60` (before any digit). */
internal const val PREFIX_TELEPORT_STILL_REVEALED: Int = 5

internal const val GHOST_COPY_TEXT: String =
    "Tides pull the boats toward the harbor wall\nwhile the evening lamps come on one by one."
internal const val GHOST_COPY_VISIBLE_WORDS: Int = 4
internal const val GHOST_COPY_FONT_SP: Float = 30f

internal const val LINK_HOVER_TEXT: String = "Merge the release branch\nonce all checks pass."
internal const val LINK_HOVER_LINK_WORD: String = "branch"
internal const val LINK_HOVER_FONT_SP: Float = 28f

internal val SelectionFill: Color = SmoothPalette.Turquoise.copy(alpha = 0.45f)
private val SelectionStrokeLight: Color = Color(0xFF1A9A87)

internal fun bidiSelectionStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.googleSansStyle(BIDI_SELECTION_FONT_SP, FontWeight.Medium, color = color)

internal fun splitCaretStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.googleSansStyle(SPLIT_CARET_FONT_SP, FontWeight.Medium, color = color)

internal fun prefixTeleportStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.googleSansStyle(PREFIX_TELEPORT_FONT_SP, FontWeight.Medium, color = color)

internal fun ghostCopyStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.bodyStyle(GHOST_COPY_FONT_SP, FontWeight.Medium, color = color, lineHeightSp = 44f)

internal fun linkHoverStyle(color: Color = SmoothPalette.OliveInk): TextStyle =
    SmoothFonts.bodyStyle(LINK_HOVER_FONT_SP, FontWeight.Medium, color = color, lineHeightSp = 42f)

/** Logical indices of [layout]'s characters, sorted by their real on-screen left edge. */
internal fun computeVisualOrder(layout: TextLayoutResult): IntArray {
    val n = layout.layoutInput.text.length
    return (0 until n).sortedBy { layout.getBoundingBox(it).left }.toIntArray()
}

/** Number of contiguous on-screen islands lit by the logical range `[start, end)`. */
internal fun countVisualIslands(visualOrder: IntArray, start: Int, end: Int): Int {
    var islands = 0
    var inIsland = false
    for (logical in visualOrder) {
        val selected = logical in start until end
        if (selected && !inIsland) islands++
        inIsland = selected
    }
    return islands
}

/**
 * Caret geometry at a bidi boundary.
 *
 * [expectedPrimaryX] and [expectedSecondaryX] are derived from the real glyph boxes, following
 * Android's `Layout.getPrimaryHorizontal()` / `getSecondaryHorizontal()` rule (the primary caret
 * attaches to the run at the higher embedding level). [desktopPrimaryX] and [desktopSecondaryX] are
 * the live values returned by the desktop `TextLayoutResult.getHorizontalPosition()`.
 */
internal data class SplitCaretGeometry(
    val rtlTrailingX: Float,
    val ltrLeadingX: Float,
    val expectedPrimaryX: Float,
    val expectedSecondaryX: Float,
    val desktopPrimaryX: Float,
    val desktopSecondaryX: Float,
) {
    /** How far the desktop `usePrimaryDirection = false` answer lands from the expected edge. */
    val secondaryDeltaPx: Float get() = abs(desktopSecondaryX - expectedSecondaryX)
}

internal fun computeSplitCaretGeometry(layout: TextLayoutResult, offset: Int): SplitCaretGeometry {
    val text = layout.layoutInput.text.text
    require(offset in 1 until text.length) { "Offset $offset must sit strictly inside the text." }
    val prevDir = layout.getBidiRunDirection(offset - 1)
    val nextDir = layout.getBidiRunDirection(offset)
    // Previous run: walk back while the direction holds.
    var prevStart = offset - 1
    while (prevStart > 0 && layout.getBidiRunDirection(prevStart - 1) == prevDir) prevStart--
    var nextEnd = offset + 1
    while (nextEnd < text.length && layout.getBidiRunDirection(nextEnd) == nextDir) nextEnd++
    val prevBoxes = (prevStart until offset).map { layout.getBoundingBox(it) }
    val nextBoxes = (offset until nextEnd).map { layout.getBoundingBox(it) }
    val prevTrailing = if (prevDir == ResolvedTextDirection.Rtl) prevBoxes.minOf { it.left } else prevBoxes.maxOf { it.right }
    val nextLeading = if (nextDir == ResolvedTextDirection.Rtl) nextBoxes.maxOf { it.right } else nextBoxes.minOf { it.left }
    val paragraphDir = layout.getParagraphDirection(offset)
    // Embedding levels: runs matching the paragraph direction sit one level lower.
    val prevLevel = if (prevDir == paragraphDir) 0 else 1
    val nextLevel = if (nextDir == paragraphDir) 0 else 1
    val primaryTrailsPrevious = prevLevel < nextLevel
    val expectedPrimary = if (primaryTrailsPrevious) prevTrailing else nextLeading
    val expectedSecondary = if (primaryTrailsPrevious) nextLeading else prevTrailing
    return SplitCaretGeometry(
        rtlTrailingX = if (prevDir == ResolvedTextDirection.Rtl) prevTrailing else nextLeading,
        ltrLeadingX = if (prevDir == ResolvedTextDirection.Rtl) nextLeading else prevTrailing,
        expectedPrimaryX = expectedPrimary,
        expectedSecondaryX = expectedSecondary,
        desktopPrimaryX = layout.getHorizontalPosition(offset, usePrimaryDirection = true),
        desktopSecondaryX = layout.getHorizontalPosition(offset, usePrimaryDirection = false),
    )
}

/**
 * How far the first streamed glyph sits from its final position when only the first [revealed]
 * characters of [PREFIX_TELEPORT_SAMPLE] are laid out (prefix layout vs. full-paragraph layout).
 */
internal fun computePrefixTeleportShiftPx(measurer: TextMeasurer, style: TextStyle, revealed: Int): Float {
    val full = measurer.measure(AnnotatedString(PREFIX_TELEPORT_SAMPLE), style)
    val prefix = measurer.measure(AnnotatedString(PREFIX_TELEPORT_SAMPLE.take(revealed.coerceIn(1, PREFIX_TELEPORT_SAMPLE.length))), style)
    return full.getBoundingBox(0).left - prefix.getBoundingBox(0).left
}

/** Index right after the last fully revealed word of [GHOST_COPY_TEXT]. */
internal fun ghostCopyRevealedBoundary(): Int {
    val words = findWordRanges(GHOST_COPY_TEXT)
    return words[GHOST_COPY_VISIBLE_WORDS - 1].first.last + 1
}

/** Characters a drag across the whole paragraph copies that are still at 0% alpha. */
internal fun ghostCopyInvisibleCharCount(selectionEnd: Int = GHOST_COPY_TEXT.length): Int =
    (selectionEnd - ghostCopyRevealedBoundary()).coerceAtLeast(0)

internal fun linkHoverRange(): IntRange {
    val start = LINK_HOVER_TEXT.indexOf(LINK_HOVER_LINK_WORD)
    return start until (start + LINK_HOVER_LINK_WORD.length)
}

/** The link paragraph as `TextLinkScope` would build it, with or without the hover style applied. */
internal fun buildLinkHoverAnnotated(
    ink: Color,
    hovered: Boolean,
    highlightBackground: Boolean = true,
): AnnotatedString {
    val range = linkHoverRange()
    return buildAnnotatedString {
        append(LINK_HOVER_TEXT.substring(0, range.first))
        val linkStyle = when {
            hovered && highlightBackground -> SpanStyle(
                color = SmoothPalette.OliveInk,
                background = SmoothPalette.BananaCream.copy(alpha = 0.55f),
                textDecoration = TextDecoration.Underline,
            )
            hovered -> SpanStyle(
                color = SmoothPalette.OliveSlate,
                textDecoration = TextDecoration.Underline,
            )
            else -> SpanStyle(color = ink, textDecoration = TextDecoration.Underline)
        }
        withStyle(linkStyle) { append(LINK_HOVER_TEXT.substring(range.first, range.last + 1)) }
        append(LINK_HOVER_TEXT.substring(range.last + 1))
    }
}

/**
 * Mirrors `SelectionController.updateTextLayout`: the selection is dropped when the previous and
 * next layout inputs differ. Upstream compares the full [AnnotatedString] (spans included); a
 * style-stable registrar compares only the characters.
 */
internal fun linkHoverWipesSelection(previous: AnnotatedString, next: AnnotatedString, styleStable: Boolean): Boolean =
    if (styleStable) previous.text != next.text else previous != next

// ---------------------------------------------------------------------------------------------
// Drawing helpers
// ---------------------------------------------------------------------------------------------

internal fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

internal fun lerpOffset(a: Offset, b: Offset, t: Float): Offset = Offset(lerpFloat(a.x, b.x, t), lerpFloat(a.y, b.y, t))

private fun DrawScope.drawPartialPath(path: Path, fraction: Float, color: Color, stroke: Stroke) {
    if (fraction <= 0.001f) return
    if (fraction >= 0.999f) {
        drawPath(path, color, style = stroke)
        return
    }
    val measure = PathMeasure()
    measure.setPath(path, false)
    val dst = Path()
    measure.getSegment(0f, measure.length * fraction, dst, true)
    drawPath(dst, color, style = stroke)
}

private fun DrawScope.drawDimensionBracket(fromX: Float, toX: Float, y: Float, color: Color, alpha: Float) {
    if (alpha <= 0.001f || abs(toX - fromX) < 0.5f) return
    val tick = 10.dp.toPx()
    val w = 2.5.dp.toPx()
    val c = color.copy(alpha = color.alpha * alpha)
    drawLine(c, Offset(fromX, y - tick), Offset(fromX, y + tick), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(c, Offset(toX, y - tick), Offset(toX, y + tick), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(c, Offset(fromX, y), Offset(toX, y), strokeWidth = w, cap = StrokeCap.Round)
}

internal fun Float.dragProgress(reducedMotion: Boolean): Float {
    val p = coerceIn(0f, 1f)
    return if (reducedMotion) (if (p > 0f) 1f else 0f) else p
}

// ---------------------------------------------------------------------------------------------
// s55 · smooth.bidiDragSelect
// ---------------------------------------------------------------------------------------------

internal fun bidiDragEndpoints(layout: TextLayoutResult): Pair<Float, Float> {
    val midY = layout.size.height * 0.55f
    // Probe the glyph box for the first X that Skia hit-tests to the target logical offset.
    fun xForOffset(glyphIdx: Int, targetOffset: Int): Float {
        val b = layout.getBoundingBox(glyphIdx)
        for (step in 1..7) {
            val x = b.left + b.width * (step / 8f)
            if (layout.getOffsetForPosition(Offset(x, midY)) == targetOffset) return x
        }
        return (b.left + b.right) / 2f
    }
    // In RTL, logical offset `BIDI_RANGE_START` sits on the trailing (left) side of glyph `BIDI_RANGE_START - 1`
    // and leading (right) side of glyph `BIDI_RANGE_START`.
    val startBoxPrev = layout.getBoundingBox(BIDI_RANGE_START - 1)
    val startX = run {
        val fromStart = xForOffset(BIDI_RANGE_START, BIDI_RANGE_START)
        if (layout.getOffsetForPosition(Offset(fromStart, midY)) == BIDI_RANGE_START) {
            fromStart
        } else {
            xForOffset(BIDI_RANGE_START - 1, BIDI_RANGE_START).takeIf {
                layout.getOffsetForPosition(Offset(it, midY)) == BIDI_RANGE_START
            } ?: startBoxPrev.left
        }
    }
    val endX = xForOffset(BIDI_RANGE_END - 1, BIDI_RANGE_END)
    return startX to endX
}

/**
 * One line of real text with a simulated mouse drag. The selection anchor and current end come from
 * the real `getOffsetForPosition()` hit test and are painted with the real `getPathForRange()`
 * geometry, so the mixed-direction sample splits into the exact two islands shown on `s57` on its
 * own.
 */
internal fun SpecimenBuilder.registerBidiDragSelectSpecimen() {
    val sample = choice(name = "sample", default = "ascii", choices = listOf("ascii", "bidi"), label = "Sample")
    val drag = track(name = "drag", beat = 0, durationMs = 1_800)

    content {
        val tokens = canvasTokens()
        val isBidi = sample() == "bidi"
        val text = if (isBidi) BIDI_SELECTION_SAMPLE else ASCII_SELECTION_SAMPLE
        // Same pointer pose as the s30 drag demo: zoom and fade in about the tip, drag, zoom and fade out.
        val pose = dragPointerPose(drag().dragProgress(reducedMotion))
        val dragP = easeInOutCubic(pose.travel)
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { bidiSelectionStyle(tokens.ink) }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(AnnotatedString(text), style)
                val origin = Offset(28.dp.toPx(), ((size.height - layout.size.height) / 2f) - 6.dp.toPx())
                val w = layout.size.width.toFloat()
                val midY = layout.size.height * 0.55f
                val (startX, endX) = if (isBidi) {
                    bidiDragEndpoints(layout)
                } else {
                    -10.dp.toPx() to (w + 14.dp.toPx())
                }
                val pointerX = lerpFloat(startX, endX, dragP)

                if (dragP > 0f) {
                    val anchor = layout.getOffsetForPosition(Offset(startX.coerceIn(0.5f, w - 0.5f), midY))
                    val current = layout.getOffsetForPosition(Offset(pointerX.coerceIn(0.5f, w - 0.5f), midY))
                    val selStart = min(anchor, current)
                    val selEnd = max(anchor, current)
                    if (selEnd > selStart) {
                        val path = layout.getPathForRange(selStart, selEnd)
                        path.translate(origin)
                        drawPath(path, SelectionFill)
                    }
                }
                drawText(layout, topLeft = origin)
                drawSmoothPointer(
                    tip = Offset(origin.x + pointerX, origin.y + layout.size.height * 0.62f),
                    unit = 1.dp.toPx(),
                    appear = pose.alpha,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s56–s57 · smooth.bidiMemoryVsScreen
// ---------------------------------------------------------------------------------------------

/** Cell geometry is drawn at this factor so the node itself renders at scale 1. */
private const val BIDI_CELLS_SCALE: Float = 1.25f

/**
 * Two cell strips for [BIDI_SELECTION_SAMPLE]: the real visual order (from the real paragraph layout)
 * on top, the logical memory order underneath, joined by arrows that run from screen down to memory.
 *
 * - `chop` track (beat 0): clears the s55 drag selection at [sentenceX]/[sentenceY] (node-local dp;
 *   negative means "no hand-off"), glides the line to stage centre, splits the glyphs left-to-right
 *   with increasing spacing, and line-draws every on-screen box.
 * - `stack` (beat 1): lifts the on-screen cells (staggered slightly) to the top row, then slides and
 *   fades the logical memory cells up from below.
 * - `reorder` (beat 2): draws opaque connecting arrows downward with straight vertical stems into the
 *   arrowheads; `select` sweeps a logical range across memory; `islands` lights the mapped screen cells.
 */
internal fun SpecimenBuilder.registerBidiMemoryVsScreenSpecimen() {
    val reorder = float(name = "reorder", default = 0f, range = 0f..1f, step = 0.05f, label = "Reorder Arrows")
    val select = float(name = "select", default = 0f, range = 0f..1f, step = 0.05f, label = "Memory Selection")
    val islands = float(name = "islands", default = 0f, range = 0f..1f, step = 0.05f, label = "Screen Islands")
    val stack = float(name = "stack", default = 1f, range = 0f..1f, step = 0.05f, label = "Memory Row In")
    val sentenceX = float(name = "sentenceX", default = -1f, range = -1f..2000f, label = "Sentence X (dp)")
    val sentenceY = float(name = "sentenceY", default = -1f, range = -1f..2000f, label = "Sentence Center Y (dp)")
    val chop = track(name = "chop", beat = 0, durationMs = 1_900, delayMs = 0, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val snap = reducedMotion || purpose == RenderPurpose.Still
        val reorderP = reorder().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val selectP = select().coerceIn(0f, 1f)
        val islandsP = islands().coerceIn(0f, 1f)
        val stackP = stack().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val chopP = if (snap) 1f else chop().coerceIn(0f, 1f)
        val handOffX = sentenceX()
        val handOffY = sentenceY()
        val measurer = rememberTextMeasurer(cacheSize = 32)
        val glyphStyle = remember(tokens.ink) {
            SmoothFonts.googleSansStyle(26f * BIDI_CELLS_SCALE, FontWeight.Medium, color = tokens.ink)
        }
        val indexStyle = remember(tokens.muted) {
            SmoothFonts.monoStyle(15f * BIDI_CELLS_SCALE, FontWeight.Bold, color = tokens.muted)
        }
        val sentenceStyle = remember(tokens.ink) { bidiSelectionStyle(tokens.ink) }
        val sample = BIDI_SELECTION_SAMPLE
        val n = sample.length

        ProvideSurfaceBackground(surfaceBg) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val k = BIDI_CELLS_SCALE
                val full = measurer.measure(AnnotatedString(sample), sentenceStyle)
                val visual = computeVisualOrder(full)

                val gap = 4.dp.toPx() * k
                val cellW = ((size.width - gap * (n - 1)) / n).coerceAtMost(64.dp.toPx() * k)
                val rowW = cellW * n + gap * (n - 1)
                val left0 = (size.width - rowW) / 2f
                val cellH = 52.dp.toPx() * k
                val corner = CornerRadius(8.dp.toPx() * k)
                val indexGap = 4.dp.toPx() * k
                val bracketSpace = 16.dp.toPx() * k
                val screenTop = 8.dp.toPx() * k
                val indexH = measurer.measure(AnnotatedString("0"), indexStyle).size.height
                val memTop = size.height - bracketSpace - indexH - indexGap - cellH
                fun cellLeft(i: Int) = left0 + i * (cellW + gap)

                // Where the s55 line starts in this node, if the slide hands it over.
                val hasHandOff = handOffX >= 0f && handOffY >= 0f
                val sentenceOrigin = Offset(
                    handOffX.dp.toPx(),
                    handOffY.dp.toPx() - full.size.height / 2f,
                )
                val centerSentenceOrigin = Offset(
                    (size.width - full.size.width) / 2f,
                    (size.height - full.size.height) / 2f,
                )
                // Centered resting row at the end of beat 0 (`chop`), before `stack` lifts it to `screenTop`.
                val centerRowTop = (size.height - cellH) / 2f

                fun drawGlyph(ch: Char, cellX: Float, cellY: Float, alpha: Float, scale: Float = 1f) {
                    if (alpha <= 0.001f) return
                    val shown = if (ch == ' ') "·" else ch.toString()
                    val glyph = measurer.measure(AnnotatedString(shown), glyphStyle)
                    val cx = cellX + cellW / 2f
                    val cy = cellY + cellH / 2f
                    withTransformScale(scale, Offset(cx, cy)) {
                        drawText(
                            glyph,
                            topLeft = Offset(cx - glyph.size.width / 2f, cy - glyph.size.height / 2f),
                            alpha = alpha,
                        )
                    }
                }

                // 1. Hand-off (beat 0 `chop`): clear drag selection -> glide line to centre ->
                //    stagger left-to-right spacing expansion -> line-draw every box.
                val clearSel = 1f - smoothstep(0f, 0.15f, chopP)
                val moveToCenterP = easeInOutCubic(rangePhase01(chopP, 0.08f, 0.36f))
                val liveOrigin = lerpOffset(sentenceOrigin, centerSentenceOrigin, moveToCenterP)
                val splitP = rangePhase01(chopP, 0.34f, 0.78f)

                if (hasHandOff && clearSel > 0f) {
                    val midY = full.size.height * 0.55f
                    val (startX, endX) = bidiDragEndpoints(full)
                    val anchor = full.getOffsetForPosition(Offset(startX.coerceIn(0.5f, full.size.width - 0.5f), midY))
                    val current = full.getOffsetForPosition(Offset(endX.coerceIn(0.5f, full.size.width - 0.5f), midY))
                    val path = full.getPathForRange(min(anchor, current), max(anchor, current))
                    path.translate(liveOrigin)
                    drawPath(path, SelectionFill.copy(alpha = SelectionFill.alpha * clearSel))
                }

                // Cumulative left-to-right gap expansion: each adjacent gap grows monotonically from
                // its sentence kerning to (cellW + gap), so glyphs spread left-to-right with zero overlap.
                val origLineCenters = FloatArray(n) { pos -> centerSentenceOrigin.x + full.getBoundingBox(visual[pos]).center.x }
                val gapStagger = 0.042f
                val gapDur = (1f - gapStagger * (n - 2)).coerceAtLeast(0.1f)
                val gapExpand = FloatArray((n - 1).coerceAtLeast(0)) { g ->
                    easeInOutCubic(((splitP - g * gapStagger) / gapDur).coerceIn(0f, 1f))
                }
                val relX = FloatArray(n)
                for (pos in 1 until n) {
                    val origDelta = origLineCenters[pos] - origLineCenters[pos - 1]
                    relX[pos] = relX[pos - 1] + lerpFloat(origDelta, cellW + gap, gapExpand[pos - 1])
                }
                val origMid = (origLineCenters[0] + origLineCenters[n - 1]) / 2f
                val targetMid = lerpFloat(origMid, size.width / 2f, easeInOutCubic(splitP))
                val chainShift = targetMid - (relX[0] + relX[n - 1]) / 2f

                // 2. Screen cells (visual order).
                val riseDelay = 0.025f
                val riseStagger = 0.015f
                val riseDur = 0.45f
                val boxStroke = Stroke(1.5.dp.toPx() * k, cap = StrokeCap.Round, join = StrokeJoin.Round)

                for (pos in 0 until n) {
                    val logical = visual[pos]
                    val rise = easeInOutCubic(((stackP - (riseDelay + pos * riseStagger)) / riseDur).coerceIn(0f, 1f))
                    val restRowTop = if (hasHandOff) lerpFloat(centerRowTop, screenTop, rise) else screenTop

                    val glyphSplitP = when {
                        !hasHandOff -> 1f
                        n <= 1 -> splitP
                        pos == 0 -> gapExpand[0]
                        pos == n - 1 -> gapExpand[n - 2]
                        else -> (gapExpand[pos - 1] + gapExpand[pos]) / 2f
                    }
                    // Each box starts line-drawing once its local spacing has opened, so adjacent boxes never cross.
                    val boxStart = 0.48f + pos * 0.024f
                    val boxDrawP = if (hasHandOff) {
                        easeInOutCubic(rangePhase01(chopP, boxStart, boxStart + 0.21f))
                    } else {
                        1f
                    }

                    val box = full.getBoundingBox(logical)
                    val glyphCenterX = if (hasHandOff) {
                        if (splitP <= 0f) {
                            liveOrigin.x + box.center.x
                        } else {
                            // Blend smoothly from liveOrigin (finishing its glide at 0.34..0.36) into the expanding chain.
                            val glideOffset = liveOrigin.x - centerSentenceOrigin.x
                            relX[pos] + chainShift + glideOffset
                        }
                    } else {
                        cellLeft(pos) + cellW / 2f
                    }
                    val glyphCenterY = if (hasHandOff) {
                        val lineY = liveOrigin.y + box.center.y
                        lerpFloat(lineY, restRowTop + cellH / 2f, max(glyphSplitP, rise))
                    } else {
                        restRowTop + cellH / 2f
                    }
                    val boxX = glyphCenterX - cellW / 2f
                    val boxY = restRowTop

                    val inRange = logical in BIDI_RANGE_START until BIDI_RANGE_END
                    if (inRange && islandsP > 0f) {
                        drawRoundRect(SelectionFill.copy(alpha = SelectionFill.alpha * islandsP), Offset(boxX, boxY), Size(cellW, cellH), corner)
                    }
                    if (boxDrawP > 0.001f) {
                        val boxPath = Path().apply {
                            addRoundRect(RoundRect(boxX, boxY, boxX + cellW, boxY + cellH, corner))
                        }
                        drawPartialPath(boxPath, boxDrawP, tokens.hairline, boxStroke)
                    }
                    if (hasHandOff && glyphSplitP < 1f) {
                        val ch = sample[logical]
                        val glyphLayout = measurer.measure(AnnotatedString(if (ch == ' ') "·" else ch.toString()), glyphStyle)
                        val sentenceScale = full.size.height.toFloat() / glyphLayout.size.height.toFloat()
                        val scale = lerpFloat(sentenceScale, 1f, glyphSplitP)
                        val alpha = if (ch == ' ') glyphSplitP else 1f
                        drawGlyph(ch, glyphCenterX - cellW / 2f, glyphCenterY - cellH / 2f, alpha, scale)
                    } else {
                        drawGlyph(sample[logical], boxX, boxY, 1f)
                    }
                }

                // 3. Memory cells (logical order) slide and fade up from below after the screen row lifts.
                val memStart = 0.32f
                val memStagger = 0.018f
                val memDur = 0.44f
                for (i in 0 until n) {
                    val local = easeOutCubic(((stackP - memStart - i * memStagger) / memDur).coerceIn(0f, 1f))
                    if (local <= 0f) continue
                    val x = cellLeft(i)
                    val y = memTop + (1f - local) * 44.dp.toPx() * k
                    val fill = when {
                        i < BIDI_RANGE_START || i >= BIDI_RANGE_END -> 0f
                        else -> ((selectP * (BIDI_RANGE_END - BIDI_RANGE_START)) - (i - BIDI_RANGE_START)).coerceIn(0f, 1f)
                    }
                    if (fill > 0f) {
                        drawRoundRect(SelectionFill, Offset(x, y), Size(cellW * fill, cellH), corner)
                    }
                    drawRoundRect(
                        tokens.hairline.copy(alpha = tokens.hairline.alpha * local),
                        Offset(x, y),
                        Size(cellW, cellH),
                        corner,
                        style = Stroke(1.5.dp.toPx() * k),
                    )
                    drawGlyph(sample[i], x, y, local)
                    val idx = measurer.measure(AnnotatedString(i.toString()), indexStyle)
                    drawText(idx, topLeft = Offset(x + (cellW - idx.size.width) / 2f, y + cellH + indexGap), alpha = local)
                }
                if (selectP > 0f) {
                    val bx0 = cellLeft(BIDI_RANGE_START)
                    val bx1 = bx0 + (cellLeft(BIDI_RANGE_END - 1) + cellW - bx0) * selectP
                    val by = memTop + cellH + indexGap + indexH + 10.dp.toPx() * k
                    drawLine(tokens.ink, Offset(bx0, by), Offset(bx1, by), strokeWidth = 4.dp.toPx() * k, cap = StrokeCap.Round)
                }

                // 4. Arrows from each on-screen cell down to its logical memory slot.
                //    Opaque blended colors eliminate alpha-compounding blobs at tips & crossings;
                //    straight vertical stems give every arrowhead a clean plumb approach angle.
                val arrowTop = screenTop + cellH + 10.dp.toPx() * k
                val arrowBottom = memTop - 10.dp.toPx() * k
                val arrowSpanY = (arrowBottom - arrowTop).coerceAtLeast(1f)
                val stemTop = (arrowSpanY * 0.08f).coerceAtLeast(10.dp.toPx() * k)
                val stemBottom = (arrowSpanY * 0.13f).coerceAtLeast(15.dp.toPx() * k)
                val curveStartY = arrowTop + stemTop
                val curveEndY = arrowBottom - stemBottom
                val curveSpanY = (curveEndY - curveStartY).coerceAtLeast(1f)

                val crossingBaseColor = lerp(surfaceBg, tokens.ink, 0.72f)
                val straightBaseColor = lerp(surfaceBg, tokens.hairline.copy(alpha = 1f), tokens.hairline.alpha.coerceAtLeast(0.32f))
                val selectionArrowColor = if (tokens.isDark) SmoothPalette.Turquoise else SelectionStrokeLight
                val arrowStagger = 0.042f
                val arrowSpan = 1f + arrowStagger * (n - 1)

                // Draw non-highlighted arrows first so s57's selected-range arrows sit crisply on top.
                val drawOrder = (0 until n).sortedBy { pos ->
                    val logical = visual[pos]
                    if (islandsP > 0f && logical in BIDI_RANGE_START until BIDI_RANGE_END) 1 else 0
                }
                for (pos in drawOrder) {
                    val logical = visual[pos]
                    val local = ((reorderP * arrowSpan) - pos * arrowStagger).coerceIn(0f, 1f)
                    val eased = easeInOutCubic(local)
                    if (eased <= 0.001f) continue
                    val fromX = cellLeft(pos) + cellW / 2f
                    val toX = cellLeft(logical) + cellW / 2f
                    val crossing = logical != pos
                    val inRange = logical in BIDI_RANGE_START until BIDI_RANGE_END
                    val baseColor = if (crossing) crossingBaseColor else straightBaseColor
                    val color = if (inRange && islandsP > 0f) lerp(baseColor, selectionArrowColor, islandsP) else baseColor
                    val width = (if (inRange) 2.5f + 1.5f * islandsP else 2.5f).dp.toPx() * k
                    val shaftTipY = arrowBottom - width * 0.45f
                    val path = Path().apply {
                        moveTo(fromX, arrowTop)
                        if (crossing) {
                            lineTo(fromX, curveStartY)
                            cubicTo(
                                fromX,
                                curveStartY + curveSpanY * 0.68f,
                                toX,
                                curveEndY - curveSpanY * 0.68f,
                                toX,
                                curveEndY,
                            )
                            lineTo(toX, shaftTipY)
                        } else {
                            lineTo(toX, shaftTipY)
                        }
                    }
                    drawPartialPath(path, eased, color, Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    val headAlpha = smoothstep(0.86f, 1f, eased)
                    if (headAlpha > 0.001f) {
                        val headColor = lerp(surfaceBg, color, headAlpha)
                        val head = 7.5.dp.toPx() * k
                        val chevron = Path().apply {
                            moveTo(toX - head * 0.70f, arrowBottom - head)
                            lineTo(toX, arrowBottom)
                            lineTo(toX + head * 0.70f, arrowBottom - head)
                        }
                        drawPath(
                            chevron,
                            headColor,
                            style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                }
            }
        }
    }
}

private fun rangePhase01(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

private inline fun DrawScope.withTransformScale(scale: Float, pivot: Offset, crossinline block: DrawScope.() -> Unit) {
    if (scale == 1f) {
        block()
    } else {
        withTransform({ scale(scale, scale, pivot) }) { block() }
    }
}

// ---------------------------------------------------------------------------------------------
// s58–s59 · smooth.splitCaret
// ---------------------------------------------------------------------------------------------

/**
 * [SPLIT_CARET_SAMPLE] laid out for real, with the counting spots `1, 2, 3` inside the RTL word
 * and the two caret positions of offset 4 measured from its glyph boxes. `query` shows the answer
 * to `getHorizontalPosition(4, usePrimaryDirection = primary)`: on `desktop` it is the live
 * desktop return value; on `reference` it is the Android-equivalent edge derived from the same
 * glyph boxes (`primary = 1` for `true`, `primary = 0` for `false`).
 */
internal fun SpecimenBuilder.registerSplitCaretSpecimen() {
    val platform = choice(name = "platform", default = "reference", choices = listOf("reference", "desktop"), label = "Platform")
    val reveal = float(name = "reveal", default = 0f, range = 0f..1f, step = 0.05f, label = "Both Carets")
    val query = float(name = "query", default = 0f, range = 0f..1f, step = 0.05f, label = "Query Answer")
    val primary = float(name = "primary", default = 0f, range = 0f..1f, step = 0.05f, label = "Primary Direction")
    val count = float(name = "count", default = 0f, range = 0f..1f, step = 0.05f, label = "Count 1-3")
    val countFade = float(name = "countFade", default = 0f, range = 0f..1f, step = 0.05f, label = "Fade Count 1-3")
    val firstFour = float(name = "firstFour", default = 0f, range = 0f..1f, step = 0.05f, label = "First 4 Caret")
    val secondFour = float(name = "secondFour", default = 0f, range = 0f..1f, step = 0.05f, label = "Second 4 Caret")
    val question = float(name = "question", default = 0f, range = 0f..1f, step = 0.05f, label = "Question Marks")

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val snap = reducedMotion || purpose == RenderPurpose.Still
        val revealP = reveal().coerceIn(0f, 1f)
        val queryP = query().coerceIn(0f, 1f)
        val primaryP = primary().coerceIn(0f, 1f)
        val countP = count().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val countFadeP = countFade().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val firstFourP = firstFour().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val secondFourP = secondFour().coerceIn(0f, 1f).let { if (snap && it > 0f) 1f else it }
        val questionP = question().coerceIn(0f, 1f)
        val isDesktop = platform() == "desktop"
        val measurer = rememberTextMeasurer(cacheSize = 12)
        val style = remember(tokens.ink) { splitCaretStyle(tokens.ink) }
        // Lighter slate for vertical guide lines & indices so they stay clearly distinct from main text ink.
        val caretColor = lerp(surfaceBg, tokens.muted, 0.72f)
        val countCaretColor = lerp(surfaceBg, tokens.muted, 0.62f)
        val indexColor = lerp(surfaceBg, tokens.muted, 0.80f)
        val indexStyle = remember(indexColor) { SmoothFonts.monoStyle(18f, FontWeight.Bold, color = indexColor) }
        val countIndexStyle = remember(indexColor) { SmoothFonts.monoStyle(16f, FontWeight.Bold, color = indexColor) }

        ProvideSurfaceBackground(surfaceBg) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(AnnotatedString(SPLIT_CARET_SAMPLE), style)
                val geo = computeSplitCaretGeometry(layout, SPLIT_CARET_OFFSET)
                val origin = Offset((size.width - layout.size.width) / 2f, (size.height - layout.size.height) / 2f - 8.dp.toPx())

                val caretTop = origin.y - 6.dp.toPx()
                val caretBottom = origin.y + layout.size.height + 6.dp.toPx()
                val caretW = 3.5.dp.toPx()
                val countCaretW = 2.5.dp.toPx()
                val expectedTargetX = lerpFloat(geo.expectedSecondaryX, geo.expectedPrimaryX, primaryP)
                val desktopTargetX = lerpFloat(geo.desktopSecondaryX, geo.desktopPrimaryX, primaryP)
                val answerX = if (isDesktop) desktopTargetX else expectedTargetX
                val answerColor = if (isDesktop) SmoothPalette.StrawberryRed else lerp(surfaceBg, tokens.muted, 0.94f)
                val edgeSpan = abs(geo.expectedPrimaryX - geo.expectedSecondaryX).coerceAtLeast(1f)

                // 1. Counting spots 1, 2, 3 walking right-to-left across "שלום" (drawn behind text so glyphs stay crisp).
                //    Gated by both countFade and reveal so they never ghost back during s58 -> s59 Magic Move.
                val countOut = if (revealP > 0f) 1f else easeInOutCubic(rangePhase01(countFadeP, 0f, 0.45f))
                val countVisibility = 1f - countOut
                if (countP > 0.001f && countVisibility > 0.001f) {
                    val windows = arrayOf(0.00f to 0.36f, 0.30f to 0.66f, 0.60f to 0.96f)
                    val xs = FloatArray(3) { idx ->
                        val k = idx + 1
                        origin.x + (layout.getBoundingBox(k - 1).left + layout.getBoundingBox(k).right) / 2f
                    }
                    // Keep narrow adjacent labels (around Hebrew vav) cleanly separated without moving the lines.
                    val labelXs = xs.copyOf()
                    val minLabelGap = 17.dp.toPx()
                    if (labelXs[1] - labelXs[2] < minLabelGap) {
                        val push = (minLabelGap - (labelXs[1] - labelXs[2])) / 2f
                        labelXs[1] += push
                        labelXs[2] -= push
                    }
                    for (idx in 0 until 3) {
                        val stepAlpha = easeOutCubic(rangePhase01(countP, windows[idx].first, windows[idx].second)) * countVisibility
                        if (stepAlpha <= 0.001f) continue
                        val cx = xs[idx]
                        drawLine(
                            countCaretColor.copy(alpha = stepAlpha),
                            Offset(cx, caretTop + 3.dp.toPx()),
                            Offset(cx, caretBottom - 2.dp.toPx()),
                            strokeWidth = countCaretW,
                            cap = StrokeCap.Round,
                        )
                        val lbl = measurer.measure(AnnotatedString((idx + 1).toString()), countIndexStyle)
                        drawText(lbl, topLeft = Offset(labelXs[idx] - lbl.size.width / 2f, caretBottom + 5.dp.toPx()), alpha = stepAlpha)
                    }
                }

                // 2. Both offset-4 candidate carets (far-left RTL trailing edge first, then middle LTR leading edge).
                val firstAlpha = if (countFadeP > 0f && firstFourP < 1f) {
                    easeInOutCubic(rangePhase01(firstFourP, 0.38f, 1f))
                } else {
                    firstFourP
                }
                val carets = listOf(
                    geo.expectedSecondaryX to max(revealP, firstAlpha),
                    geo.expectedPrimaryX to max(revealP, secondFourP),
                )
                val fourLayout = measurer.measure(AnnotatedString(SPLIT_CARET_OFFSET.toString()), indexStyle)
                val qLayout = if (questionP > 0.001f) measurer.measure(AnnotatedString("?"), indexStyle) else null

                for ((x, baseAlpha) in carets) {
                    val proximity = (1f - abs(x - answerX) / edgeSpan).coerceIn(0f, 1f)
                    val dim = 1f - 0.65f * queryP * (1f - proximity)
                    val alpha = baseAlpha * dim
                    if (alpha <= 0.001f) continue
                    val cx = origin.x + x
                    // Keep candidate bars faint behind the sliding query bar once query=1 so animation stays smooth.
                    val guideAlpha = if (queryP > 0f) alpha * (1f - 0.65f * queryP * proximity) else alpha
                    if (guideAlpha > 0.001f) {
                        drawLine(
                            caretColor.copy(alpha = guideAlpha),
                            Offset(cx, caretTop),
                            Offset(cx, caretBottom),
                            strokeWidth = caretW,
                            cap = StrokeCap.Round,
                        )
                    }
                    val fourX = cx - fourLayout.size.width / 2f
                    val labelY = caretBottom + 5.dp.toPx()
                    drawText(fourLayout, topLeft = Offset(fourX, labelY), alpha = alpha)
                    if (qLayout != null && questionP > 0.001f) {
                        drawText(
                            qLayout,
                            topLeft = Offset(fourX + fourLayout.size.width + 1.dp.toPx(), labelY),
                            alpha = alpha * questionP,
                        )
                    }
                }

                // 3. Main text in crisp foreground ink on top of the lighter guide bars.
                drawText(layout, topLeft = origin)

                // 4. Platform query answer overlay (s59 / s73).
                if (queryP > 0.001f) {
                    val ax = origin.x + answerX
                    if (isDesktop) {
                        val ex = origin.x + expectedTargetX
                        drawLine(
                            caretColor.copy(alpha = 0.70f * queryP),
                            Offset(ex, caretTop),
                            Offset(ex, caretBottom),
                            strokeWidth = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())),
                        )
                        drawDimensionBracket(ex, ax, caretTop - 14.dp.toPx(), SmoothPalette.StrawberryRed, queryP)
                    }
                    drawLine(
                        answerColor.copy(alpha = queryP),
                        Offset(ax, caretTop),
                        Offset(ax, caretBottom),
                        strokeWidth = 5.5.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s60 · smooth.prefixTeleport
// ---------------------------------------------------------------------------------------------

private const val PREFIX_LOOP_MS = 5_200L
private const val PREFIX_FIRST_CHAR_MS = 500L
private const val PREFIX_CHAR_STEP_MS = 420L
private const val PREFIX_FADE_START_MS = 4_700L

internal fun computePrefixRevealed(elapsedMs: Long): Int {
    val t = elapsedMs.mod(PREFIX_LOOP_MS)
    if (t < PREFIX_FIRST_CHAR_MS) return 0
    return (((t - PREFIX_FIRST_CHAR_MS) / PREFIX_CHAR_STEP_MS) + 1).toInt().coerceAtMost(PREFIX_TELEPORT_SAMPLE.length)
}

internal fun computePrefixLoopAlpha(elapsedMs: Long): Float {
    val t = elapsedMs.mod(PREFIX_LOOP_MS)
    return if (t < PREFIX_FADE_START_MS) 1f else 1f - ((t - PREFIX_FADE_START_MS).toFloat() / (PREFIX_LOOP_MS - PREFIX_FADE_START_MS))
}

internal fun prefixTeleportLabelOrigin(
    liveX: Float,
    ghostX: Float,
    bracketY: Float,
    labelWidth: Float,
    labelHeight: Float,
    clearancePx: Float,
    aboveGapPx: Float,
    canvasWidth: Float,
): Offset {
    val leftGuide = min(liveX, ghostX)
    val rightGuide = max(liveX, ghostX)
    val span = rightGuide - leftGuide
    return if (span >= labelWidth + clearancePx * 2f) {
        Offset((leftGuide + rightGuide) / 2f - labelWidth / 2f, bracketY - labelHeight - aboveGapPx)
    } else {
        // Bracket is narrower than the label: sit outside the outer guide, centred on the bar,
        // so neither vertical dashed guide slices through the digits.
        val rightX = rightGuide + clearancePx
        val x = if (rightX + labelWidth <= canvasWidth) rightX else (leftGuide - clearancePx - labelWidth).coerceAtLeast(0f)
        Offset(x, bracketY - labelHeight / 2f)
    }
}

/**
 * A streamed paragraph laid out prefix-only (`text.take(revealed)`) above the full paragraph
 * layout. A red bracket measures how far the first glyph currently sits from its final position,
 * using the real layouts on both rows.
 */
internal fun SpecimenBuilder.registerPrefixTeleportSpecimen() {
    val time = loop(name = "time", label = "Streaming Prefix", periodMs = PREFIX_LOOP_MS)

    content {
        val tokens = canvasTokens()
        val stillFrame = reducedMotion || purpose == RenderPurpose.Still
        val elapsed = if (stillFrame) 0L else time.declaredLoopMillis()
        val revealed = if (stillFrame) PREFIX_TELEPORT_STILL_REVEALED else computePrefixRevealed(elapsed)
        val liveAlpha = if (stillFrame) 1f else computePrefixLoopAlpha(elapsed)
        val measurer = rememberTextMeasurer(cacheSize = 12)
        val style = remember(tokens.ink) { prefixTeleportStyle(tokens.ink) }
        val labelStyle = remember { SmoothFonts.monoStyle(16f, FontWeight.Bold, color = SmoothPalette.StrawberryRed) }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val full = measurer.measure(AnnotatedString(PREFIX_TELEPORT_SAMPLE), style)
                val rowGap = 70.dp.toPx()
                val rowH = full.size.height.toFloat()
                val top = (size.height - (rowH * 2f + rowGap)) / 2f
                val x0 = (size.width - full.size.width) / 2f
                val liveOrigin = Offset(x0, top)
                val ghostOrigin = Offset(x0, top + rowH + rowGap)
                drawText(full, color = tokens.ink.copy(alpha = 0.28f), topLeft = ghostOrigin)

                if (revealed > 0) {
                    val prefix = measurer.measure(AnnotatedString(PREFIX_TELEPORT_SAMPLE.take(revealed)), style)
                    drawText(prefix, topLeft = liveOrigin, alpha = liveAlpha)

                    // Anchor on the trailing (right) edge of the first logical glyph so the guides frame the
                    // word's visible edge in both rows instead of slicing through the glyph.
                    val liveX = x0 + prefix.getBoundingBox(0).right
                    val ghostX = x0 + full.getBoundingBox(0).right
                    val delta = ghostX - liveX
                    if (abs(delta) >= 0.5f) {
                        val guide = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                        val red = SmoothPalette.StrawberryRed
                        drawLine(
                            red.copy(alpha = 0.7f * liveAlpha),
                            Offset(liveX, liveOrigin.y + rowH * 0.2f),
                            Offset(liveX, ghostOrigin.y + rowH * 0.2f),
                            strokeWidth = 2.dp.toPx(),
                            pathEffect = guide,
                        )
                        drawLine(
                            red.copy(alpha = 0.7f * liveAlpha),
                            Offset(ghostX, liveOrigin.y + rowH * 0.2f),
                            Offset(ghostX, ghostOrigin.y + rowH * 0.2f),
                            strokeWidth = 2.dp.toPx(),
                            pathEffect = guide,
                        )
                        val bracketY = liveOrigin.y + rowH + rowGap * 0.62f
                        drawDimensionBracket(liveX, ghostX, bracketY, red, liveAlpha)
                        val pxAtOneX = abs(delta) / density
                        val label = measurer.measure(AnnotatedString(String.format(Locale.US, "%.1f px", pxAtOneX)), labelStyle)
                        val labelOrigin = prefixTeleportLabelOrigin(
                            liveX = liveX,
                            ghostX = ghostX,
                            bracketY = bracketY,
                            labelWidth = label.size.width.toFloat(),
                            labelHeight = label.size.height.toFloat(),
                            clearancePx = 8.dp.toPx(),
                            aboveGapPx = 8.dp.toPx(),
                            canvasWidth = size.width,
                        )
                        drawText(label, topLeft = labelOrigin, alpha = liveAlpha)
                    }
                }
            }
        }
    }
}
