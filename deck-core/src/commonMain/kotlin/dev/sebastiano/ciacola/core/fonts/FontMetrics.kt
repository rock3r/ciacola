package dev.sebastiano.ciacola.core.fonts

/** Broad typographic style of a face, as the pairing engine sees it. */
enum class FontSubStyle {
    Sans,
    Serif,

    /** Serifs with low stroke contrast (square or slab serifs). */
    Slab,
    Mono,
    Script,
    Decorative,

    /** Emoji, icon, and pictorial faces. */
    Symbol,
}

/**
 * Geometric metrics of one font face.
 *
 * Every ratio is independent of the units-per-em of the font, so faces from different foundries
 * compare directly. A `null` value means the font did not contain enough data to compute it; the
 * reasons are in [problems].
 *
 * @property familyName The typographic family name (`name` ID 16), or the legacy family name (ID 1).
 * @property subfamilyName The typographic subfamily name (ID 17), or the legacy subfamily name (ID 2).
 * @property xHeightRatio The x-height divided by the cap height. Values near 0.7 are typical; higher
 *   values mean a more open lowercase that reads better at a distance.
 * @property capWidthRatio The mean advance width of `A` to `Z` divided by the cap height. Higher
 *   values mean wider capitals.
 * @property contrastRatio The stroke contrast of `o`, from 0 (monoline: all strokes equally thick)
 *   to 1 (extreme contrast). Computed as `1 - thinStroke / thickStroke`.
 * @property serifScore How strongly the stems of `H` and `n` widen at the baseline, from 0 (no
 *   serifs) to 1 (strong serifs).
 * @property isMono `true` when every printable ASCII glyph has the same advance width, or when the
 *   `post` table declares a fixed pitch.
 * @property subStyle The broad style, derived from the values above, PANOSE data, and the name.
 * @property hasLatinCoverage `true` when the `cmap` maps the basic Latin letters, digits, and common
 *   punctuation.
 * @property measuredFromOutlines The names of the values that came from glyph outlines instead of
 *   table fields (for example `xHeight` when the `OS/2` table is older than version 2).
 * @property problems Human-readable notes about missing, truncated, or malformed data.
 */
data class FontMetrics(
    val familyName: String? = null,
    val subfamilyName: String? = null,
    val unitsPerEm: Int? = null,
    val weightClass: Int? = null,
    val isItalic: Boolean? = null,
    val xHeightRatio: Float? = null,
    val capWidthRatio: Float? = null,
    val contrastRatio: Float? = null,
    val serifScore: Float? = null,
    val isMono: Boolean? = null,
    val subStyle: FontSubStyle? = null,
    val variationAxes: List<VariationAxisRange> = emptyList(),
    val hasLatinCoverage: Boolean? = null,
    val measuredFromOutlines: Set<String> = emptySet(),
    val problems: List<String> = emptyList(),
) {
    /** `true` when the face has at least one variation axis. */
    val isVariable: Boolean
        get() = variationAxes.isNotEmpty()

    /** The `wght` axis, when the face has one. */
    val weightAxis: VariationAxisRange?
        get() = variationAxes.firstOrNull { it.tag == "wght" }

    /** `true` when the face can render italics through an `ital` or `slnt` axis. */
    val hasItalicAxis: Boolean
        get() = variationAxes.any { (it.tag == "ital" && it.maxValue > 0f) || (it.tag == "slnt" && it.minValue < 0f) }
}
