package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.theme.contrastRatio
import kotlin.math.abs
import kotlin.math.min

private const val AREA_COLUMNS = 9
private const val AREA_ROWS = 5

/** The height of a capital letter, as a part of the font size. */
private const val CAPITAL_HEIGHT = 0.7f

/** Where the letters of one line of a run are on the stage, in stage units. It can be turned. */
internal data class RunLineArea(val topLeft: Offset, val topRight: Offset, val bottomLeft: Offset) {
    val isTurned: Boolean
        get() = abs(topRight.y - topLeft.y) > 0.5f || abs(bottomLeft.x - topLeft.x) > 0.5f
}

/** The text of each run. Plain text is one run. */
internal fun RichTextValue.runTexts(): List<String> = when (this) {
    is RichTextValue.Plain -> listOf(text)
    is RichTextValue.Runs -> runs.map { it.text }
}

/**
 * The areas of the letters of each of the [runs] in this layout, one for each line. Returns null when the
 * layout holds a different text. [toStage] maps a point of the layout to the stage.
 */
internal fun TextLayoutResult.runLineAreas(runs: List<String>, toStage: (Offset) -> Offset): List<List<RunLineArea>>? {
    if (layoutInput.text.text != runs.joinToString("")) return null
    var next = 0
    return runs.map { run ->
        val start = next
        next += run.length
        (0 until lineCount).mapNotNull { line ->
            lineArea(line, maxOf(start, getLineStart(line)), minOf(next, getLineEnd(line, visibleEnd = true)), toStage)
        }
    }
}

private fun TextLayoutResult.lineArea(line: Int, start: Int, end: Int, toStage: (Offset) -> Offset): RunLineArea? {
    val text = layoutInput.text.text
    var from = start
    var to = end
    while (from < to && text[from].isWhitespace()) from++
    while (from < to && text[to - 1].isWhitespace()) to--
    if (from >= to) return null
    val box = getPathForRange(from, to).getBounds()
    if (box.width <= 0f) return null

    // A line can be much taller than its letters, and a highlight does not always fill it.
    var top = getLineTop(line)
    var bottom = getLineBottom(line)
    val spans = layoutInput.text.spanStyles.filter { it.start <= from && it.end > from }.map { it.item }
    val fontSize = spans.lastOrNull { it.fontSize.isSp }?.fontSize ?: layoutInput.style.fontSize
    if (fontSize.isSp && spans.none { it.baselineShift != null }) {
        val baseline = getLineBaseline(line).coerceIn(top, bottom)
        val letters = with(layoutInput.density) { fontSize.toPx() } * CAPITAL_HEIGHT
        if (baseline - top > 0f && letters > 0f) {
            top = maxOf(top, baseline - letters)
            bottom = baseline
        }
    }
    return RunLineArea(
        topLeft = toStage(Offset(box.left, top)),
        topRight = toStage(Offset(box.right, top)),
        bottomLeft = toStage(Offset(box.left, bottom)),
    )
}

/**
 * How well the letters in [colors] can be read. [foregroundHelps] is true when they are too hard to read, and
 * the theme's foreground color solves that.
 */
internal data class TextColorContrast(val colors: DrawnTextColor, val ratio: Float, val foregroundHelps: Boolean = false) {
    val isUnreadable: Boolean get() = ratio < colors.requiredRatio
}

/**
 * The contrast of these letters, as [ratioOf] measures it, or null when it cannot. Letters that are too hard
 * to read are measured in [themeForeground] too.
 */
internal fun DrawnTextColor.measured(themeForeground: () -> Color, ratioOf: (DrawnTextColor) -> Float?): TextColorContrast? {
    val contrast = TextColorContrast(this, ratioOf(this) ?: return null)
    if (!contrast.isUnreadable) return contrast
    val inForeground = ratioOf(copy(foreground = themeForeground())) ?: return contrast
    return contrast.copy(foregroundHelps = inForeground >= requiredRatio)
}

/** The indices of the runs that are too hard to read. */
internal fun List<TextColorContrast>.unreadableRuns(): Set<Int> = filter { it.isUnreadable }.flatMapTo(HashSet()) { it.colors.runs }

/** The indices of the runs that are too hard to read, and that the theme's foreground color makes readable. */
internal fun List<TextColorContrast>.runsFixedByForeground(): Set<Int> = filter { it.foregroundHelps }.flatMapTo(HashSet()) { it.colors.runs }

/** The lowest contrast that is not enough, or the lowest one when all are. */
internal fun List<TextColorContrast>.worst(): TextColorContrast = filter { it.isUnreadable }.ifEmpty { this }.minBy { it.ratio }

/**
 * The contrast of each color in a text. Each color is compared with the pixels of [buffer]
 * under its own letters.
 *
 * [runAreas] holds the areas of each run. When the area of a color is not known, the color is compared with
 * the whole [textRect]: this can report text that is readable, but it does not hide text that is not.
 * A color with no letter inside [buffer] is left out. A color that is too hard to read is measured again for
 * each of its runs, so that only the runs that are hard to read count, and each can have its own fix.
 */
internal fun DocumentDeckLintBackdropRenderer.textContrast(
    buffer: StagePixelBuffer,
    colors: List<DrawnTextColor>,
    themeForeground: () -> Color,
    runAreas: List<List<RunLineArea>>?,
    textRect: Rect,
    stageWidth: Float,
    stageHeight: Float,
    opacity: Float,
): List<TextColorContrast> {
    fun measure(drawn: DrawnTextColor) =
        drawn.measured(themeForeground) { contrastOf(buffer, it, runAreas, textRect, stageWidth, stageHeight, opacity) }
    return colors.flatMap { drawn ->
        val together = measure(drawn) ?: return@flatMap emptyList()
        val placed = drawn.runs.filter { !runAreas?.getOrNull(it).isNullOrEmpty() }
        if (!together.isUnreadable || placed.size < 2) return@flatMap listOf(together)
        // Runs in one color can be over different parts of a gradient or an image: each needs its own answer.
        placed.mapNotNull { measure(drawn.copy(runs = listOf(it))) }
    }
}

private fun DocumentDeckLintBackdropRenderer.contrastOf(
    buffer: StagePixelBuffer,
    drawn: DrawnTextColor,
    runAreas: List<List<RunLineArea>>?,
    textRect: Rect,
    stageWidth: Float,
    stageHeight: Float,
    opacity: Float,
): Float? {
    val highlight = drawn.highlight
    if (highlight != null && minOf(highlight.alpha, drawn.foreground.alpha, opacity) >= OPAQUE_ALPHA_EPSILON) {
        return contrastRatio(drawn.foreground, highlight)
    }
    val areas = drawn.runs.flatMap { runAreas?.getOrNull(it).orEmpty() }
    return if (areas.isNotEmpty()) {
        sampleAreas(buffer, areas, stageWidth, stageHeight) { pixel -> drawn.contrastAt(pixel, opacity, pixelHasHighlight = true) }
    } else {
        sampleWorstBackdropContrastRatio(buffer, textRect, stageWidth, stageHeight) { pixel ->
            drawn.contrastAt(pixel, opacity, pixelHasHighlight = false)
        }
    }
}

/**
 * The contrast of these letters where the render without letters has [pixel]. The text and its highlight
 * fade together, so [opacity] applies to the letters as they look on top of the highlight.
 */
internal fun DrawnTextColor.contrastAt(pixel: Color, opacity: Float, pixelHasHighlight: Boolean): Float {
    val under = highlight ?: Color.Transparent
    val cover = under.alpha * opacity

    fun backdrop(channel: (Color) -> Float): Float = when {
        !pixelHasHighlight -> channel(pixel)
        // Nothing of the backdrop shows, and the result does not depend on it.
        cover >= OPAQUE_ALPHA_EPSILON -> channel(pixel)
        else -> ((channel(pixel) - channel(under) * cover) / (1f - cover)).coerceIn(0f, 1f)
    }

    fun around(channel: (Color) -> Float): Float =
        if (pixelHasHighlight) channel(pixel) else channel(under) * cover + channel(pixel) * (1f - cover)

    fun letters(channel: (Color) -> Float): Float {
        val behindLetters = channel(under) * under.alpha + backdrop(channel) * (1f - under.alpha)
        return (around(channel) + (channel(foreground) - behindLetters) * foreground.alpha * opacity).coerceIn(0f, 1f)
    }

    return contrastRatio(
        Color(letters { it.red }, letters { it.green }, letters { it.blue }),
        Color(around { it.red }, around { it.green }, around { it.blue }),
    )
}

/** The 10th percentile of [ratioOver] in all [areas] together, or null when none is inside [buffer]. */
internal fun sampleAreas(
    buffer: StagePixelBuffer,
    areas: List<RunLineArea>,
    stageWidth: Float,
    stageHeight: Float,
    ratioOver: (Color) -> Float,
): Float? {
    val fitScale = min(buffer.width / stageWidth, buffer.height / stageHeight)
    val offsetX = (buffer.width - stageWidth * fitScale) * 0.5f
    val offsetY = (buffer.height - stageHeight * fitScale) * 0.5f
    val ratios = ArrayList<Float>(areas.size * AREA_COLUMNS * AREA_ROWS)
    for (area in areas) {
        val across = area.topRight - area.topLeft
        val down = area.bottomLeft - area.topLeft
        for (row in 0 until AREA_ROWS) {
            for (column in 0 until AREA_COLUMNS) {
                val point = area.topLeft + across * ((column + 0.5f) / AREA_COLUMNS) + down * ((row + 0.5f) / AREA_ROWS)
                val x = kotlin.math.floor(offsetX + point.x * fitScale).toInt()
                val y = kotlin.math.floor(offsetY + point.y * fitScale).toInt()
                if (x in 0 until buffer.width && y in 0 until buffer.height) ratios += ratioOver(buffer.opaqueColor(x, y))
            }
        }
    }
    if (ratios.isEmpty()) return null
    ratios.sort()
    return ratios[ratios.size / 10]
}

internal fun StagePixelBuffer.opaqueColor(x: Int, y: Int): Color {
    val argb = getArgb(x, y)
    return Color(
        red = ((argb ushr 16) and 0xFF) / 255f,
        green = ((argb ushr 8) and 0xFF) / 255f,
        blue = (argb and 0xFF) / 255f,
        alpha = 1f,
    )
}
