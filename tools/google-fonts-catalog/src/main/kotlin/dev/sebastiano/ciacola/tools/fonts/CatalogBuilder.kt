package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogCodec
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * One family as the generator collected it.
 *
 * @property metrics The metrics of the representative face, or `null` when the generator could not
 *   read the face.
 */
data class FamilyInput(
    val metadata: FamilyMetadata,
    val metrics: FontMetrics?,
)

/** Turns collected families into catalog entries and catalog text. It does no I/O. */
object CatalogBuilder {
    val HEADER: List<String> = listOf(
        "Offline Google Fonts catalog for Ciacola. Generated file: do not edit it by hand.",
        "Regenerate it with ./gradlew :tools:google-fonts-catalog:generateGoogleFontsCatalog (see its build file).",
        "Metrics and axes come from one upright face per family, read with FontMetricsExtractor.",
    )

    /** Builds the catalog entry of [input]. [ranks] maps lowercase family names to popularity ranks. */
    fun family(input: FamilyInput, ranks: Map<String, Int>): GoogleFontFamily {
        val meta = input.metadata
        val metrics = input.metrics
        return GoogleFontFamily(
            family = meta.name,
            repoDir = meta.repoDir,
            license = meta.license,
            categories = meta.categories,
            subStyle = metrics?.subStyle,
            popularityRank = ranks[meta.name.lowercase()],
            weights = meta.fonts.map { it.weight }.distinct().sorted(),
            hasUpright = meta.fonts.any { !it.isItalic },
            hasItalicStyle = meta.fonts.any { it.isItalic },
            axes = axes(meta, metrics),
            xHeightRatio = metrics?.xHeightRatio,
            capWidthRatio = metrics?.capWidthRatio,
            contrastRatio = metrics?.contrastRatio,
            serifScore = metrics?.serifScore,
            isMono = metrics?.isMono,
            hasLatinCoverage = metrics?.hasLatinCoverage,
            subsets = meta.subsets.distinct().sorted(),
        )
    }

    /**
     * The `fvar` axes of the representative face. When the face could not be read, the generator
     * falls back to the ranges in `METADATA.pb`, which have no default: it uses 400 for `wght`
     * (clamped to the range) and the minimum for the other axes.
     */
    private fun axes(meta: FamilyMetadata, metrics: FontMetrics?): List<VariationAxisRange> {
        val fromFont = metrics?.variationAxes.orEmpty()
        if (fromFont.isNotEmpty()) return fromFont.map { VariationAxisRange(it.tag, it.minValue, it.defaultValue, it.maxValue) }
        return meta.axes.map { (tag, min, max) ->
            val default = if (tag == "wght") 400f.coerceIn(min, max) else min
            VariationAxisRange(tag, min, default, max)
        }
    }

    /** Builds the whole catalog text. The output does not depend on the order of [inputs]. */
    fun build(source: GoogleFontsCatalogSource, inputs: Collection<FamilyInput>, ranks: Map<String, Int>): String =
        GoogleFontsCatalogCodec.encode(source, inputs.map { family(it, ranks) }, HEADER)

    /**
     * Reads the popularity ranks from the JSON of `https://fonts.google.com/metadata/fonts`. The
     * endpoint prefixes its JSON with a guard line, which this skips. Returns lowercase family name
     * to rank.
     */
    fun parsePopularity(text: String): Map<String, Int> {
        val start = text.indexOf('{')
        require(start >= 0) { "The popularity data is not JSON." }
        val root = Json.parseToJsonElement(text.substring(start)) as? JsonObject
            ?: throw IllegalArgumentException("The popularity data is not a JSON object.")
        val list = root["familyMetadataList"] as? JsonArray
            ?: throw IllegalArgumentException("The popularity data has no familyMetadataList.")
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj["family"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val rank = obj["popularity"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            name.lowercase() to rank
        }.toMap()
    }

    /** Reads the popularity ranks of an existing catalog, to rebuild it without fetching new ones. */
    fun ranksFromCatalog(text: String): Map<String, Int> =
        GoogleFontsCatalogCodec.decode(text).families
            .mapNotNull { family -> family.popularityRank?.let { family.key to it } }
            .toMap()
}
