package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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

private val SelectionFill: Color = SmoothPalette.Turquoise.copy(alpha = 0.45f)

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
internal fun buildLinkHoverAnnotated(ink: Color, hovered: Boolean): AnnotatedString {
    val range = linkHoverRange()
    return buildAnnotatedString {
        append(LINK_HOVER_TEXT.substring(0, range.first))
        val linkStyle = if (hovered) {
            SpanStyle(
                color = SmoothPalette.OliveInk,
                background = SmoothPalette.BananaCream,
                textDecoration = TextDecoration.Underline,
            )
        } else {
            SpanStyle(color = ink, textDecoration = TextDecoration.Underline)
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

private fun DrawScope.drawSelectionPointer(tip: Offset, scale: Float = 1f) {
    val s = scale
    val pointer = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(tip.x, tip.y + 46f * s)
        lineTo(tip.x + 11f * s, tip.y + 35f * s)
        lineTo(tip.x + 22f * s, tip.y + 53f * s)
        lineTo(tip.x + 29f * s, tip.y + 49f * s)
        lineTo(tip.x + 19f * s, tip.y + 31f * s)
        lineTo(tip.x + 35f * s, tip.y + 31f * s)
        close()
    }
    drawPath(path = pointer, color = SmoothPalette.OliveInk)
    drawPath(path = pointer, color = SmoothPalette.GhostWhite, style = Stroke(width = 2.4f * s))
}

private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun lerpOffset(a: Offset, b: Offset, t: Float): Offset = Offset(lerpFloat(a.x, b.x, t), lerpFloat(a.y, b.y, t))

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

private fun Float.dragProgress(reducedMotion: Boolean): Float {
    val p = coerceIn(0f, 1f)
    return if (reducedMotion) (if (p > 0f) 1f else 0f) else p
}

// ---------------------------------------------------------------------------------------------
// s55 · smooth.bidiDragSelect
// ---------------------------------------------------------------------------------------------

/**
 * One line of real text with a simulated mouse drag from its left edge to its right edge. The
 * selection end comes from the real `getOffsetForPosition()` hit test and is painted with the real
 * `getPathForRange()` geometry, so the mixed-direction sample splits into islands on its own.
 */
internal fun SpecimenBuilder.registerBidiDragSelectSpecimen() {
    val sample = choice(name = "sample", default = "ascii", choices = listOf("ascii", "bidi"), label = "Sample")
    val drag = track(name = "drag", beat = 0, durationMs = 1_800)

    content {
        val tokens = canvasTokens()
        val text = if (sample() == "bidi") BIDI_SELECTION_SAMPLE else ASCII_SELECTION_SAMPLE
        val dragP = easeInOutCubic(drag().dragProgress(reducedMotion))
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { bidiSelectionStyle(tokens.ink) }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(AnnotatedString(text), style)
                val origin = Offset(28.dp.toPx(), ((size.height - layout.size.height) / 2f) - 6.dp.toPx())
                val w = layout.size.width.toFloat()
                val midY = layout.size.height * 0.55f
                val startX = -10.dp.toPx()
                val endX = w + 14.dp.toPx()
                val pointerX = lerpFloat(startX, endX, dragP)

                if (dragP > 0f) {
                    val anchor = layout.getOffsetForPosition(Offset(0.5f, midY))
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
                drawSelectionPointer(
                    tip = Offset(origin.x + pointerX, origin.y + layout.size.height * 0.62f),
                    scale = 1.dp.toPx(),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s56–s57 · smooth.bidiMemoryVsScreen
// ---------------------------------------------------------------------------------------------

/**
 * Two cell strips for [BIDI_SELECTION_SAMPLE]: logical memory order on top, the real visual order
 * (taken from the real paragraph layout) underneath, joined by arrows. `select` sweeps a logical
 * range across memory, `islands` lights the cells it maps to on screen.
 */
internal fun SpecimenBuilder.registerBidiMemoryVsScreenSpecimen() {
    val reorder = float(name = "reorder", default = 0f, range = 0f..1f, step = 0.05f, label = "Reorder Arrows")
    val select = float(name = "select", default = 0f, range = 0f..1f, step = 0.05f, label = "Memory Selection")
    val islands = float(name = "islands", default = 0f, range = 0f..1f, step = 0.05f, label = "Screen Islands")

    content {
        val tokens = canvasTokens()
        val reorderP = reorder().coerceIn(0f, 1f)
        val selectP = select().coerceIn(0f, 1f)
        val islandsP = islands().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 32)
        val glyphStyle = remember(tokens.ink) { SmoothFonts.googleSansStyle(26f, FontWeight.Medium, color = tokens.ink) }
        val indexStyle = remember(tokens.muted) { SmoothFonts.monoStyle(15f, FontWeight.Bold, color = tokens.muted) }
        val sample = BIDI_SELECTION_SAMPLE
        val n = sample.length

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val full = measurer.measure(AnnotatedString(sample), bidiSelectionStyle())
                val visual = computeVisualOrder(full)
                val screenPos = IntArray(n).also { arr -> visual.forEachIndexed { pos, logical -> arr[logical] = pos } }

                val gap = 4.dp.toPx()
                val cellW = ((size.width - gap * (n - 1)) / n).coerceAtMost(64.dp.toPx())
                val rowW = cellW * n + gap * (n - 1)
                val left0 = (size.width - rowW) / 2f
                val cellH = 52.dp.toPx()
                val memTop = 14.dp.toPx()
                val screenTop = size.height - cellH
                val corner = CornerRadius(8.dp.toPx())
                fun cellLeft(i: Int) = left0 + i * (cellW + gap)

                fun drawGlyph(ch: Char, cellX: Float, cellY: Float, alpha: Float) {
                    val shown = if (ch == ' ') "·" else ch.toString()
                    val glyph = measurer.measure(AnnotatedString(shown), glyphStyle)
                    drawText(
                        glyph,
                        topLeft = Offset(cellX + (cellW - glyph.size.width) / 2f, cellY + (cellH - glyph.size.height) / 2f),
                        alpha = alpha,
                        color = if (ch == ' ') tokens.muted else Color.Unspecified,
                    )
                }

                // Memory selection sweep across [start, end).
                val selCount = (BIDI_RANGE_END - BIDI_RANGE_START) * selectP
                for (i in 0 until n) {
                    val x = cellLeft(i)
                    val fill = when {
                        i < BIDI_RANGE_START || i >= BIDI_RANGE_END -> 0f
                        else -> (selCount - (i - BIDI_RANGE_START)).coerceIn(0f, 1f)
                    }
                    if (fill > 0f) {
                        drawRoundRect(SelectionFill, Offset(x, memTop), Size(cellW * fill, cellH), corner)
                    }
                    drawRoundRect(tokens.hairline, Offset(x, memTop), Size(cellW, cellH), corner, style = Stroke(1.5.dp.toPx()))
                    drawGlyph(sample[i], x, memTop, 1f)
                    val idx = measurer.measure(AnnotatedString(i.toString()), indexStyle)
                    drawText(idx, topLeft = Offset(x + (cellW - idx.size.width) / 2f, memTop + cellH + 4.dp.toPx()))
                }
                if (selectP > 0f) {
                    val bx0 = cellLeft(BIDI_RANGE_START)
                    val bx1 = bx0 + (cellLeft(BIDI_RANGE_END - 1) + cellW - bx0) * selectP
                    val by = memTop - 8.dp.toPx()
                    drawLine(tokens.ink, Offset(bx0, by), Offset(bx1, by), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                }

                // Arrows from logical cells down to their real on-screen slots.
                val arrowTop = memTop + cellH + 28.dp.toPx()
                val arrowBottom = screenTop - 8.dp.toPx()
                val stagger = 0.045f
                val span = 1f + stagger * (n - 1)
                for (i in 0 until n) {
                    val local = ((reorderP * span) - i * stagger).coerceIn(0f, 1f)
                    val eased = easeInOutCubic(local)
                    val fromX = cellLeft(i) + cellW / 2f
                    val toX = cellLeft(screenPos[i]) + cellW / 2f
                    val crossing = screenPos[i] != i
                    val inRange = i in BIDI_RANGE_START until BIDI_RANGE_END
                    val path = Path().apply {
                        moveTo(fromX, arrowTop)
                        val midY = (arrowTop + arrowBottom) / 2f
                        cubicTo(fromX, midY, toX, midY, toX, arrowBottom)
                    }
                    val baseColor = if (crossing) tokens.ink.copy(alpha = 0.72f) else tokens.hairline
                    val color = if (inRange && islandsP > 0f) {
                        androidx.compose.ui.graphics.lerp(baseColor, tokens.ink, islandsP)
                    } else {
                        baseColor
                    }
                    val width = (if (inRange) 2.5f + 1.5f * islandsP else 2.5f).dp.toPx()
                    drawPartialPath(path, eased, color, Stroke(width = width, cap = StrokeCap.Round))
                    if (eased >= 0.98f) {
                        val head = 7.dp.toPx()
                        drawLine(color, Offset(toX, arrowBottom), Offset(toX - head * 0.7f, arrowBottom - head), strokeWidth = width, cap = StrokeCap.Round)
                        drawLine(color, Offset(toX, arrowBottom), Offset(toX + head * 0.7f, arrowBottom - head), strokeWidth = width, cap = StrokeCap.Round)
                    }
                }

                // Screen strip: the real visual order.
                for (pos in 0 until n) {
                    val logical = visual[pos]
                    val local = ((reorderP * span) - logical * stagger).coerceIn(0f, 1f)
                    val cellAlpha = smoothstep(0.55f, 1f, local)
                    val x = cellLeft(pos)
                    val inRange = logical in BIDI_RANGE_START until BIDI_RANGE_END
                    if (inRange && islandsP > 0f) {
                        drawRoundRect(SelectionFill.copy(alpha = SelectionFill.alpha * islandsP), Offset(x, screenTop), Size(cellW, cellH), corner)
                    }
                    drawRoundRect(
                        tokens.hairline.copy(alpha = tokens.hairline.alpha * (0.35f + 0.65f * cellAlpha)),
                        Offset(x, screenTop),
                        Size(cellW, cellH),
                        corner,
                        style = Stroke(1.5.dp.toPx()),
                    )
                    if (cellAlpha > 0.001f) drawGlyph(sample[logical], x, screenTop, cellAlpha)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s58–s59 · smooth.splitCaret
// ---------------------------------------------------------------------------------------------

/**
 * [SPLIT_CARET_SAMPLE] laid out for real, with the two caret positions of offset 4 measured from
 * its glyph boxes. `query` shows the answer to `getHorizontalPosition(4, usePrimaryDirection =
 * false)`: on `desktop` it is the live desktop return value; on `reference` it is the
 * Android-equivalent secondary edge derived from the same glyph boxes.
 */
internal fun SpecimenBuilder.registerSplitCaretSpecimen() {
    val platform = choice(name = "platform", default = "reference", choices = listOf("reference", "desktop"), label = "Platform")
    val reveal = float(name = "reveal", default = 0f, range = 0f..1f, step = 0.05f, label = "Both Carets")
    val query = float(name = "query", default = 0f, range = 0f..1f, step = 0.05f, label = "Secondary Answer")

    content {
        val tokens = canvasTokens()
        val revealP = reveal().coerceIn(0f, 1f)
        val queryP = query().coerceIn(0f, 1f)
        val isDesktop = platform() == "desktop"
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { splitCaretStyle(tokens.ink) }
        val indexStyle = remember(tokens.muted) { SmoothFonts.monoStyle(16f, FontWeight.Bold, color = tokens.muted) }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(AnnotatedString(SPLIT_CARET_SAMPLE), style)
                val geo = computeSplitCaretGeometry(layout, SPLIT_CARET_OFFSET)
                val origin = Offset((size.width - layout.size.width) / 2f, (size.height - layout.size.height) / 2f - 8.dp.toPx())
                drawText(layout, topLeft = origin)

                val caretTop = origin.y - 6.dp.toPx()
                val caretBottom = origin.y + layout.size.height + 6.dp.toPx()
                val caretW = 4.dp.toPx()
                val answerX = if (isDesktop) geo.desktopSecondaryX else geo.expectedSecondaryX
                val answerColor = if (isDesktop) SmoothPalette.StrawberryRed else tokens.ink

                for (x in listOf(geo.expectedPrimaryX, geo.expectedSecondaryX)) {
                    val isAnswer = abs(x - answerX) < 0.5f
                    val dim = if (isAnswer) 1f else 1f - 0.7f * queryP
                    val alpha = revealP * dim
                    if (alpha <= 0.001f) continue
                    val cx = origin.x + x
                    drawLine(tokens.ink.copy(alpha = alpha), Offset(cx, caretTop), Offset(cx, caretBottom), strokeWidth = caretW, cap = StrokeCap.Round)
                    val idx = measurer.measure(AnnotatedString(SPLIT_CARET_OFFSET.toString()), indexStyle)
                    drawText(idx, topLeft = Offset(cx - idx.size.width / 2f, caretBottom + 4.dp.toPx()), alpha = alpha)
                }

                if (queryP > 0.001f) {
                    val ax = origin.x + answerX
                    if (isDesktop) {
                        val ex = origin.x + geo.expectedSecondaryX
                        drawLine(
                            tokens.ink.copy(alpha = 0.55f * queryP),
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
                        strokeWidth = 6.dp.toPx(),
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

// ---------------------------------------------------------------------------------------------
// s61–s62 · smooth.ghostCopySelection
// ---------------------------------------------------------------------------------------------

/**
 * A mid-fade paragraph: four words visible, the rest fully laid out at 0% alpha. A simulated drag
 * runs from the first word to past the end of the last line; the real hit test selects every
 * invisible character. `clamp` fades the selection back to `[0, revealedBoundary)`.
 */
internal fun SpecimenBuilder.registerGhostCopySelectionSpecimen() {
    val drag = track(name = "drag", beat = 0, durationMs = 1_800)
    val dragDone = float(name = "dragDone", default = 0f, range = 0f..1f, step = 1f, label = "Drag Complete")
    val clamp = float(name = "clamp", default = 0f, range = 0f..1f, step = 0.05f, label = "Clamp Selection")

    content {
        val tokens = canvasTokens()
        val dragP = easeInOutCubic(max(drag().dragProgress(reducedMotion), dragDone().coerceIn(0f, 1f)))
        val clampP = clamp().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { ghostCopyStyle(tokens.ink) }
        val boundary = remember { ghostCopyRevealedBoundary() }
        val annotated = remember(tokens.ink) {
            buildAnnotatedString {
                append(GHOST_COPY_TEXT.substring(0, boundary))
                withStyle(SpanStyle(color = tokens.ink.copy(alpha = 0f))) { append(GHOST_COPY_TEXT.substring(boundary)) }
            }
        }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(annotated, style)
                val origin = Offset(28.dp.toPx(), (size.height - layout.size.height) / 2f)
                val startLocal = Offset(-8.dp.toPx(), (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f)
                val lastLine = layout.lineCount - 1
                val endLocal = Offset(
                    layout.getLineRight(lastLine) + 40.dp.toPx(),
                    (layout.getLineTop(lastLine) + layout.getLineBottom(lastLine)) / 2f,
                )
                val pointer = lerpOffset(startLocal, endLocal, dragP)
                if (dragP > 0f) {
                    val hit = Offset(pointer.x.coerceAtLeast(0.5f), pointer.y)
                    val selEnd = layout.getOffsetForPosition(hit)
                    val head = min(selEnd, boundary)
                    if (head > 0) {
                        val p = layout.getPathForRange(0, head)
                        p.translate(origin)
                        drawPath(p, SelectionFill)
                    }
                    if (selEnd > boundary && clampP < 0.999f) {
                        val p = layout.getPathForRange(boundary, selEnd)
                        p.translate(origin)
                        drawPath(p, SelectionFill.copy(alpha = SelectionFill.alpha * (1f - clampP)))
                    }
                }
                drawText(layout, topLeft = origin)
                drawSelectionPointer(tip = origin + pointer, scale = 1.dp.toPx())
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// s63–s64 · smooth.linkHoverWipe
// ---------------------------------------------------------------------------------------------

/**
 * Two lines with an inline link. A simulated drag selects both lines, then the pointer glides onto
 * the link. Hovering swaps the link's span style exactly as `TextLinkScope` does; whether that wipes
 * the selection is decided by [linkHoverWipesSelection] on the real before/after
 * [AnnotatedString]s. `registrarFix` crossfades to the style-stable comparison.
 */
internal fun SpecimenBuilder.registerLinkHoverWipeSpecimen() {
    val drag = track(name = "drag", beat = 0, durationMs = 1_600)
    val dragDone = float(name = "dragDone", default = 0f, range = 0f..1f, step = 1f, label = "Drag Complete")
    val hover = float(name = "hover", default = 0f, range = 0f..1f, step = 0.05f, label = "Pointer To Link")
    val registrarFix = float(name = "registrarFix", default = 0f, range = 0f..1f, step = 0.05f, label = "Style-Stable Registrar")

    content {
        val tokens = canvasTokens()
        val dragP = easeInOutCubic(max(drag().dragProgress(reducedMotion), dragDone().coerceIn(0f, 1f)))
        val hoverP = hover().coerceIn(0f, 1f)
        val fixP = registrarFix().coerceIn(0f, 1f)
        val measurer = rememberTextMeasurer(cacheSize = 4)
        val style = remember(tokens.ink) { linkHoverStyle(tokens.ink) }
        val plain = remember(tokens.ink) { buildLinkHoverAnnotated(tokens.ink, hovered = false) }
        val hoveredText = remember(tokens.ink) { buildLinkHoverAnnotated(tokens.ink, hovered = true) }
        val range = remember { linkHoverRange() }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                val layout = measurer.measure(plain, style)
                val origin = Offset(28.dp.toPx(), (size.height - layout.size.height) / 2f)
                val lastLine = layout.lineCount - 1
                val dragStart = Offset(-8.dp.toPx(), (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f)
                val dragEnd = Offset(
                    layout.getLineRight(lastLine) + 36.dp.toPx(),
                    (layout.getLineTop(lastLine) + layout.getLineBottom(lastLine)) / 2f,
                )
                var linkRect = layout.getBoundingBox(range.first)
                for (i in range) linkRect = linkRect.union(layout.getBoundingBox(i))
                val linkTarget = Offset(linkRect.left + linkRect.width * 0.72f, linkRect.top + linkRect.height * 0.8f)

                val pointer = if (hoverP > 0f) {
                    lerpOffset(dragEnd, linkTarget, easeInOutCubic(hoverP))
                } else {
                    lerpOffset(dragStart, dragEnd, dragP)
                }
                // Hover begins once the pointer actually reaches the link's real glyph boxes.
                val enterP = run {
                    var lo = 0f
                    var hi = 1f
                    repeat(18) {
                        val mid = (lo + hi) / 2f
                        if (linkRect.contains(lerpOffset(dragEnd, linkTarget, easeInOutCubic(mid)))) hi = mid else lo = mid
                    }
                    hi
                }
                val hoverAmount = if (hoverP <= 0f) 0f else smoothstep(enterP, (enterP + 0.06f).coerceAtMost(1f), hoverP)
                val hovered = hoverAmount > 0f
                val wipes = hovered && linkHoverWipesSelection(plain, hoveredText, styleStable = false)
                val stableWipes = hovered && linkHoverWipesSelection(plain, hoveredText, styleStable = true)
                val wipeAmount = if (wipes) hoverAmount else 0f
                val stableWipeAmount = if (stableWipes) hoverAmount else 0f
                val fullSelAlpha = lerpFloat(1f - wipeAmount, 1f - stableWipeAmount, fixP)
                val wordSelAlpha = lerpFloat(wipeAmount, stableWipeAmount, fixP)

                if (dragP > 0f) {
                    val hit = Offset(pointer.x.coerceAtLeast(0.5f), pointer.y)
                    val selEnd = if (hoverP > 0f) layout.layoutInput.text.length else layout.getOffsetForPosition(hit)
                    if (selEnd > 0 && fullSelAlpha > 0.001f) {
                        val p = layout.getPathForRange(0, selEnd)
                        p.translate(origin)
                        drawPath(p, SelectionFill.copy(alpha = SelectionFill.alpha * fullSelAlpha))
                    }
                }
                if (wordSelAlpha > 0.001f) {
                    val p = layout.getPathForRange(range.first, range.last + 1)
                    p.translate(origin)
                    drawPath(p, SelectionFill.copy(alpha = SelectionFill.alpha * wordSelAlpha))
                }
                if (hovered) {
                    val hoveredLayout = measurer.measure(hoveredText, style)
                    drawText(layout, topLeft = origin, alpha = 1f - hoverAmount)
                    drawText(hoveredLayout, topLeft = origin, alpha = hoverAmount)
                } else {
                    drawText(layout, topLeft = origin)
                }
                drawSelectionPointer(tip = origin + pointer, scale = 1.dp.toPx())
            }
        }
    }
}

private fun Rect.union(other: Rect): Rect = Rect(
    left = min(left, other.left),
    top = min(top, other.top),
    right = max(right, other.right),
    bottom = max(bottom, other.bottom),
)
