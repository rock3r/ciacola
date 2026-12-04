package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import dev.sebastiano.ciacola.document.LoopHandle
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenScope
import java.io.File
import kotlin.math.roundToInt

/**
 * Pure 7-color Soft Olive visual system for the "Smooth Entrance" deck and its `smooth.*` specimens.
 *
 * Turquoise is reserved strictly for showcase canvases and solid fills (never text, dashed borders,
 * or thin strokes).
 */
object SmoothPalette {
    val GhostWhite: Color = Color(0xFFF2F5FF)
    val OliveInk: Color = Color(0xFF1C231C)
    val OliveSlate: Color = Color(0xFF434C44)
    val DustyOlive: Color = Color(0xFF727D71)
    val StrawberryRed: Color = Color(0xFFFB3640)
    val BananaCream: Color = Color(0xFFF5E960)
    val Turquoise: Color = Color(0xFF55D6C2)
}

/**
 * Shared bundled font resolver for all `smooth.*` specimens (`Zalando Sans SemiExpanded`,
 * `Karla`, `Newsreader`, `JetBrains Mono`, `Google Sans`, `Noto Emoji`). Arabic, Hebrew,
 * Devanagari, Thai, and arrows route through bundled non-italic `Google Sans` or
 * `JetBrains Mono`, while Tibetan in `s37` and `s38` relies on OS font fallback until a Noto Tibetan face
 * is bundled.
 */
object SmoothFonts {
    val resolver: DeckFontResolver by lazy {
        val fallbackDirs = listOf(
            File("deck/src/desktopMain/resources/fonts"),
            File("../deck/src/desktopMain/resources/fonts"),
        ).filter { it.isDirectory }
        DeckFontResolver(
            declarations = BundledFontCatalog.AllBundled,
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = fallbackDirs),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    fun displayStyle(
        sizeSp: Float,
        weight: FontWeight = FontWeight.Bold,
        color: Color = SmoothPalette.OliveInk,
        lineHeightSp: Float = sizeSp * 1.18f,
        letterSpacingSp: Float = 0f,
        textAlign: TextAlign = TextAlign.Start,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "Zalando Sans SemiExpanded",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            fontWeight = weight,
            lineHeight = lineHeightSp.sp,
            letterSpacing = letterSpacingSp.sp,
            textAlign = textAlign,
        ),
    )

    fun bodyStyle(
        sizeSp: Float,
        weight: FontWeight = FontWeight.Normal,
        italic: Boolean = false,
        color: Color = SmoothPalette.OliveInk,
        lineHeightSp: Float = sizeSp * 1.28f,
        textAlign: TextAlign = TextAlign.Start,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "Karla",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            fontWeight = weight,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            lineHeight = lineHeightSp.sp,
            textAlign = textAlign,
        ),
    )

    fun editorialStyle(
        sizeSp: Float,
        weight: FontWeight = FontWeight.Normal,
        italic: Boolean = true,
        color: Color = SmoothPalette.OliveInk,
        lineHeightSp: Float = sizeSp * 1.24f,
        textAlign: TextAlign = TextAlign.Start,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "Newsreader",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            fontWeight = weight,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            lineHeight = lineHeightSp.sp,
            textAlign = textAlign,
        ),
    )

    fun monoStyle(
        sizeSp: Float,
        weight: FontWeight = FontWeight.Normal,
        color: Color = SmoothPalette.OliveInk,
        lineHeightSp: Float = sizeSp * 1.28f,
        textAlign: TextAlign = TextAlign.Start,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "JetBrains Mono",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            fontWeight = weight,
            lineHeight = lineHeightSp.sp,
            textAlign = textAlign,
        ),
    )

    fun googleSansStyle(
        sizeSp: Float,
        weight: FontWeight = FontWeight.Normal,
        color: Color = SmoothPalette.OliveInk,
        lineHeightSp: Float = sizeSp * 1.28f,
        textAlign: TextAlign = TextAlign.Start,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "Google Sans",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            fontWeight = weight,
            lineHeight = lineHeightSp.sp,
            textAlign = textAlign,
        ),
    )

    fun emojiStyle(
        sizeSp: Float,
        color: Color = SmoothPalette.OliveInk,
    ): TextStyle = resolver.resolveTextStyle(
        familyName = "Noto Emoji",
        style = TextStyle(
            color = color,
            fontSize = sizeSp.sp,
            lineHeight = (sizeSp * 1.18f).sp,
        ),
    )
}

internal fun SpecimenScope.effectiveLoopMillis(loop: LoopHandle, stillSnapshotMs: Long): Long =
    if (reducedMotion || purpose == RenderPurpose.Still) stillSnapshotMs else loop.declaredLoopMillis()

internal fun SpecimenScope.stageInteractiveModifier(): Modifier =
    if (purpose == RenderPurpose.Present) Modifier.stageHitRegion() else Modifier

internal data class SmoothCanvasTokens(
    val background: Color,
    val ink: Color,
    val muted: Color,
    val hairline: Color,
    val isDark: Boolean,
)

internal fun SpecimenScope.canvasTokens(fixedBackground: Color? = null): SmoothCanvasTokens {
    val resolvedFixed = fixedBackground ?: effectiveBackground?.takeIf {
        it == SmoothPalette.Turquoise || it == SmoothPalette.OliveInk || it == SmoothPalette.OliveSlate
    }
    if (resolvedFixed != null) {
        val darkBg = resolvedFixed == SmoothPalette.OliveInk || resolvedFixed == SmoothPalette.OliveSlate
        return SmoothCanvasTokens(
            background = resolvedFixed,
            ink = if (darkBg) SmoothPalette.GhostWhite else SmoothPalette.OliveInk,
            muted = if (darkBg) SmoothPalette.GhostWhite.copy(alpha = 0.78f) else SmoothPalette.OliveSlate,
            hairline = if (darkBg) SmoothPalette.DustyOlive.copy(alpha = 0.55f) else SmoothPalette.OliveSlate.copy(alpha = 0.30f),
            isDark = darkBg,
        )
    }
    val dark = theme.name == "dark"
    return SmoothCanvasTokens(
        background = theme.colors.background,
        ink = theme.colors.foreground,
        muted = theme.colors.muted,
        hairline = SmoothPalette.DustyOlive.copy(alpha = if (dark) 0.55f else 0.38f),
        isDark = dark,
    )
}

internal fun easeOutCubic(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    val inv = 1f - c
    return 1f - inv * inv * inv
}

internal fun easeInOutCubic(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return if (c < 0.5f) 4f * c * c * c else 1f - ((-2f * c + 2f).let { it * it * it } / 2f)
}

internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Computes the vertical digit-strip offset (in digit heights) for a single place-value digit
 * rolling from [fromDigit] to [toDigit] at [progress] (`0f..1f`).
 */
internal fun computeRollingDigitStripOffset(
    fromDigit: Int,
    toDigit: Int,
    progress: Float,
): Float {
    val eased = easeOutCubic(progress)
    val start = fromDigit.coerceIn(0, 9)
    val end = toDigit.coerceIn(0, 9)
    val cycles = if (end < start) 1 else 0
    val targetTravel = (end - start) + cycles * 10
    return start.toFloat() + targetTravel * eased
}

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

private fun Char.asciiDigitValue(): Int = this - '0'

/**
 * Self-contained deterministic vertical place-value rolling digit counter driven purely by
 * [progress] (`0f..1f`), without external dependencies.
 */
@Composable
fun RollingMetricCounter(
    text: String,
    progress: Float,
    style: TextStyle,
    modifier: Modifier = Modifier,
    fromText: String? = null,
    reducedMotion: Boolean = false,
    countUp: Boolean = false,
) {
    val effectiveProgress = if (reducedMotion) 1f else progress.coerceIn(0f, 1f)
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val density = LocalDensity.current
    val digitLayouts = remember(style) {
        (0..9).map { measurer.measure(AnnotatedString(it.toString()), style = style) }
    }
    val cellWidthPx = remember(digitLayouts) {
        digitLayouts.maxOf { it.size.width }.toFloat().coerceAtLeast(1f) + 1f
    }
    val cellHeightPx = remember(digitLayouts) {
        digitLayouts.maxOf { it.size.height }.toFloat().coerceAtLeast(1f)
    }

    val paddedFrom = remember(text, fromText) {
        val src = fromText ?: text.map { if (it.isAsciiDigit()) '0' else it }.joinToString("")
        if (src.length >= text.length) src.takeLast(text.length) else src.padStart(text.length, ' ')
    }
    val charLayouts = remember(text, style) {
        text.map { ch ->
            if (ch.isAsciiDigit()) null else measurer.measure(AnnotatedString(ch.toString()), style = style)
        }
    }
    val totalWidthPx = remember(text, charLayouts, cellWidthPx) {
        var w = 0f
        for (i in text.indices) {
            w += charLayouts[i]?.size?.width?.toFloat() ?: cellWidthPx
        }
        w.coerceAtLeast(1f)
    }

    val totalWidthDp = with(density) { totalWidthPx.toDp() }
    val cellHeightDp = with(density) { cellHeightPx.toDp() }

    Canvas(
        modifier = modifier
            .width(totalWidthDp)
            .height(cellHeightDp)
            .clipToBounds(),
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        var cursorX = 0f
        for (i in text.indices) {
            val ch = text[i]
            val nonDigitLayout = charLayouts[i]
            if (ch.isAsciiDigit() || nonDigitLayout == null) {
                val targetDigit = ch.asciiDigitValue()
                val fromCh = paddedFrom.getOrNull(i)
                val startDigit = if (fromCh != null && fromCh.isAsciiDigit()) fromCh.asciiDigitValue() else 0
                val stripPos = if (countUp) {
                    countUpStripOffset(paddedFrom, text, i, effectiveProgress)
                } else {
                    computeRollingDigitStripOffset(
                        fromDigit = startDigit,
                        toDigit = targetDigit,
                        progress = effectiveProgress,
                    )
                }
                val baseOffsetY = -(stripPos * cellHeightPx)
                val slotLeft = cursorX
                val slotRight = cursorX + cellWidthPx
                clipRect(left = slotLeft, top = 0f, right = slotRight, bottom = cellHeightPx) {
                    for (slot in 0..19) {
                        val yPx = baseOffsetY + (slot * cellHeightPx)
                        if (yPx > -cellHeightPx * 1.2f && yPx < cellHeightPx * 1.2f) {
                            val layout = digitLayouts[slot % 10]
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(slotLeft + (cellWidthPx - layout.size.width) / 2f, yPx),
                            )
                        }
                    }
                }
                cursorX += cellWidthPx
            } else {
                drawText(
                    textLayoutResult = nonDigitLayout,
                    topLeft = Offset(cursorX, (cellHeightPx - nonDigitLayout.size.height) / 2f),
                )
                cursorX += nonDigitLayout.size.width.toFloat()
            }
        }
    }
}

/**
 * Clean-room layered `MultiParagraph` draw-phase word fade-in used as the Attempt #9 sneak peek
 * on `s01` ("Smooth entrance" + "a new text rabbit hole"). Lays out the `MultiParagraph` once and
 * modulates per-word alpha strictly during Canvas draw without rebuilding `AnnotatedString`.
 */
@Composable
fun AttemptNineTitleFade(
    text: String,
    style: TextStyle,
    elapsedMs: Long,
    startDelayMs: Long,
    wordStaggerMs: Long,
    wordFadeMs: Long,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val wordRanges = remember(text) { findWordRanges(text) }
    val layerPaint = remember { Paint() }

    Box(modifier = modifier) {
        val layoutHolder = remember { arrayOfNulls<TextLayoutResult>(1) }
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            val maxW = size.width.roundToInt().coerceAtLeast(1)
            val cached = layoutHolder[0]?.takeIf {
                it.layoutInput.text.text == text &&
                    it.layoutInput.style == style &&
                    it.layoutInput.constraints.maxWidth == maxW
            }
            val layout = cached ?: measurer.measure(
                text = AnnotatedString(text),
                style = style,
                constraints = Constraints(maxWidth = maxW),
            ).also { layoutHolder[0] = it }

            val settledAll = wordRanges.all { (_, idx) ->
                val local = elapsedMs - startDelayMs - idx * wordStaggerMs
                local >= wordFadeMs
            }

            if (settledAll) {
                drawIntoCanvas { canvas ->
                    TextPainter.paint(canvas, layout)
                }
            } else {
                for ((range, wordIndex) in wordRanges) {
                    val local = (elapsedMs - startDelayMs - wordIndex * wordStaggerMs).toFloat()
                    val alpha = easeOutCubic(local / wordFadeMs.coerceAtLeast(1L).toFloat())
                    if (alpha <= 0.004f) continue

                    val wordRect = computeWordUnionRect(layout, range.first, range.last)
                    if (wordRect.isEmpty) continue

                    drawIntoCanvas { canvas ->
                        canvas.save()
                        canvas.clipRect(
                            left = wordRect.left - 8f,
                            top = wordRect.top - 6f,
                            right = wordRect.right + 14f,
                            bottom = wordRect.bottom + 6f,
                        )
                        if (alpha < 0.996f) {
                            layerPaint.alpha = alpha
                            canvas.saveLayer(
                                bounds = Rect(
                                    left = wordRect.left - 10f,
                                    top = wordRect.top - 8f,
                                    right = wordRect.right + 16f,
                                    bottom = wordRect.bottom + 8f,
                                ),
                                paint = layerPaint,
                            )
                            TextPainter.paint(canvas, layout)
                            canvas.restore()
                        } else {
                            TextPainter.paint(canvas, layout)
                        }
                        canvas.restore()
                    }
                }
            }
        }
    }
}

internal fun findWordRanges(text: String): List<Pair<IntRange, Int>> {
    val ranges = mutableListOf<Pair<IntRange, Int>>()
    var i = 0
    var wordIdx = 0
    while (i < text.length) {
        if (text[i].isWhitespace()) {
            i++
            continue
        }
        val start = i
        while (i < text.length && !text[i].isWhitespace()) i++
        ranges += (start until i) to wordIdx
        wordIdx++
    }
    return ranges
}

private fun computeWordUnionRect(layout: TextLayoutResult, start: Int, endInclusive: Int): Rect {
    if (start > endInclusive || start < 0 || endInclusive >= layout.layoutInput.text.length) return Rect.Zero
    var left = Float.POSITIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for (idx in start..endInclusive) {
        val box = layout.getBoundingBox(idx)
        if (box.left < left) left = box.left
        if (box.top < top) top = box.top
        if (box.right > right) right = box.right
        if (box.bottom > bottom) bottom = box.bottom
    }
    return if (left.isFinite() && right > left && bottom > top) {
        Rect(left, top, right, bottom)
    } else {
        Rect.Zero
    }
}

/**
 * Odometer strip position for the digit at [index] of [text] while the whole number counts from [fromText] to
 * [text]: every digit moves, each wheel rolling over as the one below it carries.
 */
internal fun countUpStripOffset(fromText: String, text: String, index: Int, progress: Float): Float {
    val from = fromText.filter { it.isAsciiDigit() }.toLongOrNull() ?: 0L
    val to = text.filter { it.isAsciiDigit() }.toLongOrNull() ?: 0L
    // Quadratic, like the area of the scan triangle it counts.
    val eased = progress.toDouble().let { it * it }
    val value = from + (to - from) * eased
    val placeIndex = text.substring(index + 1).count { it.isAsciiDigit() }
    var place = 1.0
    repeat(placeIndex) { place *= 10.0 }
    val turns = value / place
    // Like a mechanical odometer: each wheel holds its digit and only rolls over while the wheel below carries.
    val whole = kotlin.math.floor(turns)
    val carry = ((turns - whole - 0.8) / 0.2).coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
    return ((whole % 10.0) + carry).toFloat()
}

// ---------------------------------------------------------------------------------------------
// Simulated mouse pointer
// ---------------------------------------------------------------------------------------------

/** Share of a pointer's on-screen time spent appearing (and, mirrored, disappearing). */
internal const val POINTER_APPEAR_SHARE: Float = 0.06f

/** Scale a pointer starts appearing from (and shrinks back to as it leaves). */
internal const val POINTER_APPEAR_FROM_SCALE: Float = 0.6f

/**
 * How visible a simulated pointer is ([0..1]) at [progress] through its on-screen time: it fades
 * and grows in over the first [inShare] and shrinks and fades out, in reverse, over the last
 * [outShare]. Invisible at 0 and 1.
 */
internal fun pointerAppearance(progress: Float, inShare: Float = POINTER_APPEAR_SHARE, outShare: Float = POINTER_APPEAR_SHARE): Float {
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0f || p >= 1f) return 0f
    val appear = easeOutCubic(p / inShare)
    val leave = 1f - easeInOutCubic((p - (1f - outShare)) / outShare)
    return (appear * leave).coerceIn(0f, 1f)
}

/**
 * Draws the deck's simulated mouse pointer with its tip at [tip]. [unit] is the size of one
 * pointer unit in px; [appear] (from [pointerAppearance] or a pointer pose) fades it and scales it
 * from [POINTER_APPEAR_FROM_SCALE] to full size about the tip, never the centre, so the hotspot
 * stays put while it appears and disappears. Every simulated pointer in the deck uses this.
 */
internal fun DrawScope.drawSmoothPointer(tip: Offset, unit: Float, appear: Float = 1f) {
    val a = appear.coerceIn(0f, 1f)
    if (a <= 0.002f) return
    val s = unit * (POINTER_APPEAR_FROM_SCALE + (1f - POINTER_APPEAR_FROM_SCALE) * a)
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
    drawPath(path = pointer, color = SmoothPalette.OliveInk.copy(alpha = a))
    drawPath(path = pointer, color = SmoothPalette.GhostWhite.copy(alpha = a), style = Stroke(width = 2.4f * s))
}
