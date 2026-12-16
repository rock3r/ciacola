package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsQuery
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole

/** The category strip of the Browse Google Fonts sheet. [All] matches every family. */
enum class BrowseFontsCategory(val label: String, val categories: Set<GoogleFontCategory>) {
    All("All", emptySet()),
    Sans("Sans", setOf(GoogleFontCategory.SansSerif)),
    Serif("Serif", setOf(GoogleFontCategory.Serif)),
    Display("Display", setOf(GoogleFontCategory.Display)),
    Mono("Mono", setOf(GoogleFontCategory.Monospace)),
    Handwriting("Handwriting", setOf(GoogleFontCategory.Handwriting)),
}

/**
 * What the Browse Google Fonts sheet lists: the search [text], one [category], and the two
 * switches of its Filter popover. [multiAxis] keeps families with two or more variable axes.
 */
data class BrowseFontsFilter(
    val text: String = "",
    val category: BrowseFontsCategory = BrowseFontsCategory.All,
    val variableOnly: Boolean = false,
    val multiAxis: Boolean = false,
) {
    /** How many Filter popover switches are on, for the Filter button's label. */
    val activeFilterCount: Int
        get() = listOf(variableOnly, multiAxis).count { it }

    /** The catalog query for this filter. */
    fun toQuery(): GoogleFontsQuery = GoogleFontsQuery(
        text = text.trim().takeIf { it.isNotEmpty() },
        categories = category.categories,
        variableOnly = variableOnly,
        minAxisCount = if (multiAxis) MULTI_AXIS_MIN else 0,
    )

    companion object {
        /** The fewest variable axes a family needs to count as multi-axis. */
        const val MULTI_AXIS_MIN: Int = 2
    }
}

/** One row of the Browse sheet: a catalog [family], and whether the deck already declares it. */
data class BrowseFontsRow(val family: GoogleFontFamily, val inDeck: Boolean)

/** The search and the row text of the Browse Google Fonts sheet. Reads no network. */
object BrowseFonts {
    /** The most rows the sheet lists at once: enough to browse, few enough to stay quick. */
    const val RESULT_LIMIT: Int = 80

    /**
     * The catalog families that match [filter], popular first, at most [limit]. A family the deck
     * already declares ([declaredFamilies]) stays in the list, marked [BrowseFontsRow.inDeck], so
     * the author still finds it and can pair it.
     */
    fun search(
        catalog: GoogleFontsCatalog,
        filter: BrowseFontsFilter,
        declaredFamilies: List<String>,
        limit: Int = RESULT_LIMIT,
    ): List<BrowseFontsRow> =
        catalog.search(filter.toQuery().copy(limit = limit.coerceAtLeast(0)))
            .map { BrowseFontsRow(it, DeckFontFamilyChoices.isDeclared(it.family, declaredFamilies)) }

    /** The quiet line under a row's name: its first category, and `Variable` for a variable family. */
    fun caption(family: GoogleFontFamily): String {
        val category = when (family.primaryCategory) {
            GoogleFontCategory.SansSerif -> "Sans serif"
            GoogleFontCategory.Serif -> "Serif"
            GoogleFontCategory.Display -> "Display"
            GoogleFontCategory.Handwriting -> "Handwriting"
            GoogleFontCategory.Monospace -> "Monospace"
            null -> null
        }
        return listOfNotNull(category, if (family.isVariable) "Variable" else null).joinToString(" · ")
    }

    /**
     * The role that `Pair…` locks [family] in: a monospaced family pairs as Code, a display or
     * handwriting family as Display. Any other family takes [preferred] (the role of the picker
     * that opened the sheet) when there is one, else Display.
     */
    fun pairRoleFor(family: GoogleFontFamily, preferred: FontRole?): FontRole = when {
        family.isMono == true || family.primaryCategory == GoogleFontCategory.Monospace -> FontRole.Code
        family.primaryCategory == GoogleFontCategory.Display || family.primaryCategory == GoogleFontCategory.Handwriting -> FontRole.Display
        preferred != null && preferred != FontRole.Code -> preferred
        else -> FontRole.Display
    }
}
