package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange

/** The license of a Google Fonts family, taken from the top folder of the `google/fonts` repository. */
enum class GoogleFontLicense(val code: String, val repoFolder: String) {
    Ofl("OFL-1.1", "ofl"),
    Apache("Apache-2.0", "apache"),
    Ufl("UFL-1.0", "ufl"),
    ;

    companion object {
        fun fromCode(code: String): GoogleFontLicense? = entries.firstOrNull { it.code == code }

        /** Maps the `license` field of a `METADATA.pb` file (`OFL`, `APACHE2`, `UFL`). */
        fun fromMetadata(value: String): GoogleFontLicense? = when (value.trim().uppercase()) {
            "OFL" -> Ofl
            "APACHE2", "APACHE" -> Apache
            "UFL" -> Ufl
            else -> null
        }
    }
}

/** The category that Google Fonts gives a family. A family can have more than one. */
enum class GoogleFontCategory(val code: String, val metadataName: String) {
    SansSerif("sans", "SANS_SERIF"),
    Serif("serif", "SERIF"),
    Display("display", "DISPLAY"),
    Handwriting("handwriting", "HANDWRITING"),
    Monospace("mono", "MONOSPACE"),
    ;

    companion object {
        fun fromCode(code: String): GoogleFontCategory? = entries.firstOrNull { it.code == code }

        fun fromMetadata(value: String): GoogleFontCategory? = entries.firstOrNull { it.metadataName == value.trim() }
    }
}

/**
 * One family of the offline Google Fonts catalog.
 *
 * The geometric values come from the OpenType metrics extractor, run by the catalog generator on
 * one upright face of the family (the one closest to weight 400). For a variable font, that is the
 * default instance of the font. A `null` value means the generator could not compute it.
 *
 * @property family The family name, for example `Bitter`.
 * @property repoDir The folder of the family in the `google/fonts` repository, for example `ofl/bitter`.
 * @property categories The Google Fonts categories, primary category first.
 * @property subStyle The broad style that the metrics extractor derived from the outlines.
 * @property popularityRank The rank on fonts.google.com (1 is the most used), or `null` when the
 *   family is in the repository but not listed on the site.
 * @property weights The weights of the static faces listed in `METADATA.pb`. A variable family also
 *   lists the default weight of each variable file; its full range is in the `wght` axis.
 * @property hasUpright `true` when the family has an upright (normal) style.
 * @property hasItalicStyle `true` when the family has an italic style.
 * @property axes The `fvar` axes of the representative face, with the default value from the font.
 * @property subsets The Google Fonts subsets, without the internal `menu` subset.
 */
data class GoogleFontFamily(
    val family: String,
    val repoDir: String,
    val license: GoogleFontLicense,
    val categories: List<GoogleFontCategory>,
    val subStyle: FontSubStyle?,
    val popularityRank: Int?,
    val weights: List<Int>,
    val hasUpright: Boolean,
    val hasItalicStyle: Boolean,
    val axes: List<VariationAxisRange>,
    val xHeightRatio: Float?,
    val capWidthRatio: Float?,
    val contrastRatio: Float?,
    val serifScore: Float?,
    val isMono: Boolean?,
    val hasLatinCoverage: Boolean?,
    val subsets: List<String>,
) {
    /** The last segment of [repoDir], for example `bitter`. */
    val slug: String
        get() = repoDir.substringAfterLast('/')

    val primaryCategory: GoogleFontCategory?
        get() = categories.firstOrNull()

    val isVariable: Boolean
        get() = axes.isNotEmpty()

    /** The tags of [axes], for example `wght` and `opsz`. */
    val axisTags: List<String>
        get() = axes.map { it.tag }

    fun axis(tag: String): VariationAxisRange? = axes.firstOrNull { it.tag == tag }

    /** `true` when the family has italic faces, or an `ital` or `slnt` axis. */
    val hasItalic: Boolean
        get() = hasItalicStyle ||
            axes.any { (it.tag == "ital" && it.maxValue > 0f) || (it.tag == "slnt" && it.minValue < 0f) }

    /** A lowercase key, the same as `PairingCandidate.key`. */
    val key: String
        get() = family.trim().lowercase()
}

/**
 * Where the catalog data comes from.
 *
 * @property repository The `google/fonts` repository URL.
 * @property revision The commit of the repository that the generator read.
 * @property popularitySource Where the popularity ranks come from, or `null` when the catalog has none.
 * @property popularityDate The day the popularity ranks were fetched, as `YYYY-MM-DD`.
 */
data class GoogleFontsCatalogSource(
    val repository: String,
    val revision: String,
    val popularitySource: String? = null,
    val popularityDate: String? = null,
)
