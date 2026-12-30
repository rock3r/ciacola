package dev.sebastiano.ciacola.core.fonts.catalog

import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.pairing.CandidateSource
import dev.sebastiano.ciacola.core.fonts.pairing.FontCategory
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairingEngine
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.OverusedFontFamilies
import dev.sebastiano.ciacola.core.fonts.pairing.PairingCandidate

/**
 * A search over the offline Google Fonts catalog. Every condition that is set must match.
 *
 * @property text Words that must all appear in the family name or the folder name, ignoring case.
 * @property categories Matches a family with at least one of these categories.
 * @property subStyles Matches a family whose measured [GoogleFontFamily.subStyle] is one of these.
 * @property role Matches a family that passes the stage legibility gates of the pairing engine for this role.
 * @property allowSpecialists Lets novelty, utility, and regional families pass the [role] gates.
 * @property variableOnly Matches only variable families.
 * @property axisTags Matches a family that has every one of these `fvar` axes.
 * @property minAxisCount Matches a family with at least this many axes.
 * @property licenses Matches a family with one of these licenses.
 * @property subset Matches a family that supports this Google Fonts subset, for example `greek`.
 * @property listedOnly Matches only families listed on fonts.google.com (with a popularity rank).
 * @property limit The maximum number of results, or `null` for all of them.
 */
data class GoogleFontsQuery(
    val text: String? = null,
    val categories: Set<GoogleFontCategory> = emptySet(),
    val subStyles: Set<FontSubStyle> = emptySet(),
    val role: FontRole? = null,
    val allowSpecialists: Boolean = false,
    val variableOnly: Boolean = false,
    val axisTags: Set<String> = emptySet(),
    val minAxisCount: Int = 0,
    val licenses: Set<GoogleFontLicense> = emptySet(),
    val subset: String? = null,
    val listedOnly: Boolean = false,
    val limit: Int? = null,
)

/**
 * The offline Google Fonts catalog: every family of the `google/fonts` repository at one commit,
 * with its metadata, `fvar` axes, and geometric metrics.
 *
 * Load the bundled copy with `GoogleFontsCatalogResource.catalog` on desktop.
 */
class GoogleFontsCatalog(
    val source: GoogleFontsCatalogSource?,
    families: List<GoogleFontFamily>,
    /** Lines of the catalog file that could not be read. Empty for a healthy catalog. */
    val problems: List<String> = emptyList(),
) {
    /** The families, sorted by name. Duplicate family names keep the first entry. */
    val families: List<GoogleFontFamily> = families.distinctBy { it.key }.sortedWith(GoogleFontsCatalogCodec.FAMILY_ORDER)

    private val byKey: Map<String, GoogleFontFamily> = this.families.associateBy { it.key }
    private val bySlug: Map<String, GoogleFontFamily> = this.families.associateBy { it.slug }
    private val gates = FontPairingEngine(emptyList())

    val size: Int
        get() = families.size

    /** Returns the family named [name], ignoring case, or `null`. */
    fun family(name: String): GoogleFontFamily? = byKey[name.trim().lowercase()]

    /**
     * The family that a deck means with [name], which can be spelled another way (`NotoSansNKo`):
     * [family], or else one that [DeckFontFamilyChoices.sameFamily] matches. Two families of the
     * catalog can match, such as `Noto Sans NKo` and the unlisted `Noto Sans N Ko`: the most popular
     * one is meant, and a family that is not on fonts.google.com comes last.
     */
    fun familyLike(name: String): GoogleFontFamily? =
        family(name) ?: families.filter { DeckFontFamilyChoices.sameFamily(it.family, name) }.minByOrNull { it.popularityRank ?: Int.MAX_VALUE }

    /** Returns the family in the repository folder named [slug] (for example `bitter`), or `null`. */
    fun familyBySlug(slug: String): GoogleFontFamily? = bySlug[slug.trim().lowercase()]

    /**
     * Returns the families that match [query].
     *
     * With [GoogleFontsQuery.text], exact name matches come first, then names that start with the
     * text, then the rest. Within each group, and without text, popular families come first
     * (families without a rank last), then the order is by name.
     */
    fun search(query: GoogleFontsQuery = GoogleFontsQuery()): List<GoogleFontFamily> {
        val words = query.text?.trim()?.lowercase()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()
        val phrase = words.joinToString(" ")
        val subset = query.subset?.trim()?.lowercase()
        val axisTags = query.axisTags.map { it.trim() }.toSet()
        val matches = families.asSequence()
            .filter { f -> words.all { word -> word in f.key || word in f.slug } }
            .filter { f -> query.categories.isEmpty() || f.categories.any { it in query.categories } }
            .filter { f -> query.subStyles.isEmpty() || f.subStyle in query.subStyles }
            .filter { f -> !query.variableOnly || f.isVariable }
            .filter { f -> f.axes.size >= query.minAxisCount && axisTags.all { tag -> f.axis(tag) != null } }
            .filter { f -> query.licenses.isEmpty() || f.license in query.licenses }
            .filter { f -> subset == null || subset in f.subsets }
            .filter { f -> !query.listedOnly || f.popularityRank != null }
            .filter { f ->
                val role = query.role ?: return@filter true
                gates.legibilityFailures(role, f.toPairingCandidate(), query.allowSpecialists).isEmpty()
            }
            .sortedWith(
                compareBy<GoogleFontFamily> { f ->
                    when {
                        phrase.isEmpty() -> 0
                        f.key == phrase -> 0
                        f.key.startsWith(phrase) -> 1
                        else -> 2
                    }
                }.thenBy { it.popularityRank ?: Int.MAX_VALUE }.thenBy { it.key },
            )
            .toList()
        return query.limit?.let { matches.take(it.coerceAtLeast(0)) } ?: matches
    }

    /** Every family as a [PairingCandidate], to feed the pairing engine. */
    fun pairingCandidates(): List<PairingCandidate> = families.map { it.toPairingCandidate() }

    companion object {
        /** Reads catalog [text]. Lines that cannot be read are skipped and listed in [problems]. */
        fun parse(text: String): GoogleFontsCatalog {
            val result = GoogleFontsCatalogCodec.decode(text)
            return GoogleFontsCatalog(result.source, result.families, result.problems)
        }
    }
}

/** The ranks at or below which a family counts as a default choice, for [overuseFromRank]. */
private const val OVERUSE_RANK_HORIZON = 300

/**
 * How saturated a family is as a default choice, from its popularity rank: 1 for the most popular
 * family, falling to 0 at rank [OVERUSE_RANK_HORIZON] and beyond.
 */
fun overuseFromRank(rank: Int?): Float {
    if (rank == null || rank < 1) return 0f
    val share = 1f - (rank - 1).toFloat() / (OVERUSE_RANK_HORIZON - 1)
    return (share.coerceIn(0f, 1f)).let { it * it }
}

/**
 * Converts a catalog family to a [PairingCandidate].
 *
 * Handwriting families count as novelty faces, like script faces. Families whose primary Google
 * Fonts category is Display count as display-only faces. The overuse is the larger of the value
 * from the popularity rank and the value of [OverusedFontFamilies].
 */
fun GoogleFontFamily.toPairingCandidate(): PairingCandidate {
    val metrics = FontMetrics(
        familyName = family,
        subfamilyName = "Regular",
        weightClass = weights.minByOrNull { kotlin.math.abs(it - 400) },
        isItalic = false,
        xHeightRatio = xHeightRatio,
        capWidthRatio = capWidthRatio,
        contrastRatio = contrastRatio,
        serifScore = serifScore,
        isMono = isMono,
        subStyle = subStyle,
        variationAxes = axes,
        hasLatinCoverage = hasLatinCoverage,
    )
    val inferred = FontCategory.infer(metrics)
    val category = when {
        inferred != FontCategory.General -> inferred
        GoogleFontCategory.Handwriting in categories -> FontCategory.Novelty
        primaryCategory == GoogleFontCategory.Display -> FontCategory.DisplayOnly
        else -> inferred
    }
    val wght = axis("wght")
    return PairingCandidate(
        family = family,
        metrics = metrics,
        weights = weights.toSet(),
        weightRange = wght?.let { it.minValue.toInt()..it.maxValue.toInt() },
        hasItalic = hasItalic,
        isVariable = isVariable,
        latinCoverage = hasLatinCoverage == true,
        category = category,
        overuse = maxOf(overuseFromRank(popularityRank), OverusedFontFamilies.overuseOf(family)),
        source = CandidateSource.Catalog,
    )
}
