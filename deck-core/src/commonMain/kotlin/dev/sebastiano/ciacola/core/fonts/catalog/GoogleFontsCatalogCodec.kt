package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Reads and writes the plain-text catalog format.
 *
 * The format is UTF-8 text with one family per line and tab-separated columns:
 *
 * ```
 * # comment
 * @format    1
 * @source    https://github.com/google/fonts    <commit>
 * @popularity    https://fonts.google.com/metadata/fonts    2026-12-15
 * @columns   family  dir  license  category  ...
 * Bitter     ofl/bitter  OFL-1.1  serif  ...
 * ```
 *
 * The `@columns` line names the columns, so a reader can find each value by name. A `-` marks a
 * missing value. Lists use commas. Axes use `tag:min:default:max`, separated by commas. The writer
 * sorts the families and formats numbers the same way on every platform, so the same input always
 * gives the same text.
 *
 * The reader never throws. It skips lines that it cannot read and reports them in
 * [DecodeResult.problems].
 */
object GoogleFontsCatalogCodec {
    const val FORMAT_VERSION: Int = 1

    private const val MISSING = "-"
    private const val RATIO_DECIMALS = 3
    private const val AXIS_DECIMALS = 3

    /** The columns, in the order the writer uses. */
    val COLUMNS: List<String> = listOf(
        "family", "dir", "license", "category", "style", "rank", "weights", "faces", "axes",
        "xh", "cw", "ct", "sf", "mono", "latin", "subsets",
    )

    /** The result of [decode]. */
    data class DecodeResult(
        val source: GoogleFontsCatalogSource?,
        val families: List<GoogleFontFamily>,
        val problems: List<String>,
    )

    /** The order of families in the file: by lowercase name, then by exact name, then by folder. */
    val FAMILY_ORDER: Comparator<GoogleFontFamily> =
        compareBy<GoogleFontFamily> { it.key }.thenBy { it.family }.thenBy { it.repoDir }

    /** Writes the catalog text. [header] lines are written as comments at the top. */
    fun encode(
        source: GoogleFontsCatalogSource,
        families: Collection<GoogleFontFamily>,
        header: List<String> = emptyList(),
    ): String = buildString {
        for (line in header) append("# ").append(line).append('\n')
        append("@format\t").append(FORMAT_VERSION).append('\n')
        append("@source\t").append(clean(source.repository)).append('\t').append(clean(source.revision)).append('\n')
        if (source.popularitySource != null) {
            append("@popularity\t").append(clean(source.popularitySource))
                .append('\t').append(clean(source.popularityDate ?: MISSING)).append('\n')
        }
        append("@columns\t").append(COLUMNS.joinToString("\t")).append('\n')
        for (family in families.sortedWith(FAMILY_ORDER)) {
            append(encodeFamily(family).joinToString("\t")).append('\n')
        }
    }

    private fun encodeFamily(f: GoogleFontFamily): List<String> = listOf(
        clean(f.family),
        clean(f.repoDir),
        f.license.code,
        f.categories.joinToString(",") { it.code }.ifEmpty { MISSING },
        f.subStyle?.name ?: MISSING,
        f.popularityRank?.toString() ?: MISSING,
        f.weights.distinct().sorted().joinToString(",").ifEmpty { MISSING },
        buildString {
            if (f.hasUpright) append('n')
            if (f.hasItalicStyle) append('i')
        }.ifEmpty { MISSING },
        f.axes.joinToString(",") { axis ->
            "${clean(axis.tag)}:${decimal(axis.minValue, AXIS_DECIMALS)}:" +
                "${decimal(axis.defaultValue, AXIS_DECIMALS)}:${decimal(axis.maxValue, AXIS_DECIMALS)}"
        }.ifEmpty { MISSING },
        f.xHeightRatio.ratio(),
        f.capWidthRatio.ratio(),
        f.contrastRatio.ratio(),
        f.serifScore.ratio(),
        f.isMono.flag(),
        f.hasLatinCoverage.flag(),
        f.subsets.distinct().sorted().joinToString(",") { clean(it) }.ifEmpty { MISSING },
    )

    /** Reads catalog [text]. */
    fun decode(text: String): DecodeResult {
        val problems = ArrayList<String>()
        val families = ArrayList<GoogleFontFamily>()
        var source: GoogleFontsCatalogSource? = null
        var popularity: Pair<String, String?>? = null
        var columns: Map<String, Int>? = null

        text.lineSequence().forEachIndexed { index, rawLine ->
            val lineNumber = index + 1
            val line = rawLine.trimEnd('\r')
            if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
            val cells = line.split('\t')
            when (cells[0]) {
                "@format" -> if (cells.getOrNull(1)?.toIntOrNull() != FORMAT_VERSION) {
                    problems += "Line $lineNumber: unsupported format '${cells.getOrNull(1)}'; reading it as version $FORMAT_VERSION."
                }
                "@source" -> source = GoogleFontsCatalogSource(cells.getOrElse(1) { "" }, cells.getOrElse(2) { "" })
                "@popularity" -> popularity = cells.getOrElse(1) { "" } to cells.getOrNull(2)?.takeIf { it != MISSING }
                "@columns" -> columns = cells.drop(1).withIndex().associate { (i, name) -> name to i }
                else -> {
                    val columnIndex = columns
                    if (columnIndex == null) {
                        problems += "Line $lineNumber: a family comes before the @columns line."
                        return@forEachIndexed
                    }
                    runCatching { decodeFamily(cells, columnIndex).getOrThrow() }.fold(
                        onSuccess = { families += it },
                        onFailure = { problems += "Line $lineNumber: ${it.message}" },
                    )
                }
            }
        }
        val pop = popularity
        val finalSource = source?.let {
            if (pop == null) it else it.copy(popularitySource = pop.first, popularityDate = pop.second)
        }
        if (finalSource == null) problems += "The catalog has no @source line."
        return DecodeResult(finalSource, families, problems)
    }

    private fun decodeFamily(cells: List<String>, columns: Map<String, Int>): Result<GoogleFontFamily> {
        fun cell(name: String): String? = columns[name]?.let { cells.getOrNull(it) }?.takeIf { it.isNotEmpty() && it != MISSING }

        val family = cell("family") ?: return Result.failure(IllegalArgumentException("missing family name"))
        val dir = cell("dir") ?: return Result.failure(IllegalArgumentException("$family has no dir"))
        val license = cell("license")?.let(GoogleFontLicense::fromCode)
            ?: return Result.failure(IllegalArgumentException("$family has an unknown license '${cell("license")}'"))
        val faces = cell("faces").orEmpty()
        return Result.success(
            GoogleFontFamily(
                family = family,
                repoDir = dir,
                license = license,
                categories = cell("category").list().mapNotNull(GoogleFontCategory::fromCode),
                subStyle = cell("style")?.let { name -> FontSubStyle.entries.firstOrNull { it.name == name } },
                popularityRank = cell("rank")?.toIntOrNull()?.takeIf { it > 0 },
                weights = cell("weights").list().mapNotNull { it.toIntOrNull() }.filter { it in 1..1000 },
                hasUpright = 'n' in faces,
                hasItalicStyle = 'i' in faces,
                axes = cell("axes").list().mapNotNull(::decodeAxis),
                xHeightRatio = cell("xh").ratioValue(),
                capWidthRatio = cell("cw").ratioValue(),
                contrastRatio = cell("ct").ratioValue(),
                serifScore = cell("sf").ratioValue(),
                isMono = cell("mono").flagValue(),
                hasLatinCoverage = cell("latin").flagValue(),
                subsets = cell("subsets").list(),
            ),
        )
    }

    private fun decodeAxis(text: String): VariationAxisRange? {
        val parts = text.split(':')
        if (parts.size != 4 || parts[0].isEmpty()) return null
        val min = parts[1].toFloatOrNull() ?: return null
        val default = parts[2].toFloatOrNull() ?: return null
        val max = parts[3].toFloatOrNull() ?: return null
        if (!min.isFinite() || !default.isFinite() || !max.isFinite() || min > max) return null
        return VariationAxisRange(parts[0], min, default.coerceIn(min, max), max)
    }

    private fun String?.list(): List<String> = this?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun String?.ratioValue(): Float? = this?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }

    private fun String?.flagValue(): Boolean? = when (this) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun Float?.ratio(): String = this?.takeIf { it.isFinite() }?.let { decimal(it, RATIO_DECIMALS) } ?: MISSING

    private fun Boolean?.flag(): String = when (this) {
        true -> "1"
        false -> "0"
        null -> MISSING
    }

    private fun clean(value: String): String {
        require('\t' !in value && '\n' !in value && '\r' !in value) { "Value contains a tab or line break: '$value'" }
        return value
    }

    /**
     * Formats [value] with at most [decimals] decimals and no trailing zeros, the same way on every
     * platform: `100.0` gives `100`, `0.71249` gives `0.712`, and `-12.5` gives `-12.5`.
     */
    fun decimal(value: Float, decimals: Int): String {
        val factor = 10.0.pow(decimals)
        val scaled = (value.toDouble() * factor).roundToLong()
        val negative = scaled < 0
        val magnitude = abs(scaled)
        val whole = magnitude / factor.toLong()
        val fraction = (magnitude % factor.toLong()).toString().padStart(decimals, '0').trimEnd('0')
        val sign = if (negative && magnitude != 0L) "-" else ""
        return if (fraction.isEmpty()) "$sign$whole" else "$sign$whole.$fraction"
    }
}
