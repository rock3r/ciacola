package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * An anchored text mark: a highlighter band, an underline, a strike-through or a box drawn over a
 * character range of another `text` node on the same slide. The mark is its own element, so it has
 * its own builds: it can draw in (`draw`), hold, and draw out (`erase`, `dissolve`) on beats that
 * have nothing to do with the text's own builds.
 *
 * The mark takes its geometry from the anchored text's laid-out glyphs, so it follows the text when
 * the text moves, wraps or is magic-moved. Paint order is the slide's node order: a highlighter
 * listed before its text draws under the glyphs, a mark listed after it draws over them.
 *
 * Lengths ([padding], [extent], [thickness], [offset]) are fractions of the height of the line the
 * mark is on, so one mark reads the same on a title and on body text.
 */
@Immutable
@Serializable
data class MarkPayload(
    /** Id of the `text` node on the same slide that the mark is anchored to. */
    val anchor: String,
    /** First marked character: a UTF-16 index into the anchored text's plain text. */
    val start: Int = 0,
    /** End of the range (exclusive); `null` marks up to the end of the text. */
    val end: Int? = null,
    /** `highlighter` (default), `underline`, `strike` or `box`; see [MarkStyles]. */
    val style: String? = null,
    /** Colour (theme token or hex). Defaults per style: see [MarkStyles.defaultColor]. */
    val color: String? = null,
    /** Opacity of the mark's ink, 0..1. Defaults to 0.4 for a highlighter and 1 for the others. */
    val opacity: Double? = null,
    /** Highlighter only: `marker` (default, an uneven felt-tip band) or `rect` (a plain rectangle). */
    val shape: String? = null,
    /** Highlighter only: the band's height as a fraction of the line height (default 0.78). */
    val extent: Double? = null,
    /** Extra width on each side of the range, as a fraction of the line height (default 0.08). */
    val padding: Double? = null,
    /** Underline, strike and box: stroke width as a fraction of the line height (default 0.07). */
    val thickness: Double? = null,
    /** Underline only: distance of the line below the baseline, as a fraction of the line height (default 0.1). */
    val offset: Double? = null,
    /** Seed of the marker band's unevenness; the same seed always draws the same band (default 1). */
    val seed: Int? = null,
)

/** The values of [MarkPayload.style] and [MarkPayload.shape], with their defaults. */
object MarkStyles {
    const val HIGHLIGHTER: String = "highlighter"
    const val UNDERLINE: String = "underline"
    const val STRIKE: String = "strike"
    const val BOX: String = "box"

    const val SHAPE_MARKER: String = "marker"
    const val SHAPE_RECT: String = "rect"

    val ALL: List<String> = listOf(HIGHLIGHTER, UNDERLINE, STRIKE, BOX)
    val SHAPES: List<String> = listOf(SHAPE_MARKER, SHAPE_RECT)

    const val DEFAULT_HIGHLIGHTER_COLOR: String = "#FFD43B"
    const val DEFAULT_HIGHLIGHTER_OPACITY: Double = 0.4
    const val DEFAULT_EXTENT: Double = 0.78
    const val DEFAULT_PADDING: Double = 0.08
    const val DEFAULT_THICKNESS: Double = 0.07
    const val DEFAULT_OFFSET: Double = 0.1

    /** [MarkPayload.style] as one of [ALL], or `null` when it names no known style. */
    fun styleOf(payload: MarkPayload): String? = (payload.style ?: HIGHLIGHTER).takeIf { it in ALL }

    /** [MarkPayload.shape] as one of [SHAPES], or `null` when it names no known shape. */
    fun shapeOf(payload: MarkPayload): String? = (payload.shape ?: SHAPE_MARKER).takeIf { it in SHAPES }

    /** The colour a mark of [style] draws in when it sets none. */
    fun defaultColor(style: String): String = when (style) {
        HIGHLIGHTER -> DEFAULT_HIGHLIGHTER_COLOR
        STRIKE -> "foreground"
        else -> "accent"
    }

    /** The colour [payload] draws in: its own, or the default of its style. */
    fun drawnColor(payload: MarkPayload): String = payload.color ?: defaultColor(styleOf(payload) ?: HIGHLIGHTER)

    fun opacityOf(payload: MarkPayload, style: String): Double =
        (payload.opacity ?: if (style == HIGHLIGHTER) DEFAULT_HIGHLIGHTER_OPACITY else 1.0).coerceIn(0.0, 1.0)

    /** The effects that only a mark plays: it draws in and erases along the reading direction. */
    const val DRAW_EFFECT: String = "draw"
    const val ERASE_EFFECT: String = "erase"

    /** `forward` runs along the reading direction; `backward` against it. */
    const val FORWARD: String = "forward"
    const val BACKWARD: String = "backward"
    val DIRECTIONS: Set<String> = setOf(FORWARD, BACKWARD)
}

/**
 * The marked range of [payload] clamped to a text of [textLength] characters, or `null` when nothing
 * is left to mark (an empty or inverted range, or a start past the end of the text).
 */
fun MarkPayload.clampedRange(textLength: Int): IntRange? {
    val s = start.coerceAtLeast(0)
    val e = (end ?: textLength).coerceAtMost(textLength)
    return if (s < e) s until e else null
}
