package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingHistory
import dev.sebastiano.ciacola.core.fonts.pairing.PairingKit
import dev.sebastiano.ciacola.core.fonts.pairing.PairingRegister

/**
 * The Options popover of the Pair Fonts sheet.
 *
 * @property register The style range: Familiar, Balanced (the default) or Distinct.
 * @property preferVariable Puts kits whose suggested fonts are variable first.
 * @property showDetails Shows why the engine chose each suggested font, under the audition.
 */
data class PairFontsOptions(
    val register: PairingRegister = PairingRegister.Balanced,
    val preferVariable: Boolean = false,
    val showDetails: Boolean = false,
)

/**
 * The state of the Pair Fonts sheet, with no UI in it.
 *
 * [families] holds the font that each role's dropdown shows. The roles in [locked] keep their font;
 * the engine suggests the others, and an open role shows the selected pairing's font ([showingKit]). At most [MAX_LOCKS] roles can be locked, so at least one role is
 * always open. [history] holds the companions that earlier rounds showed, so Shuffle never shows
 * them again. Every change to the locks or to the style range starts a new history.
 */
data class PairFontsState(
    val families: Map<FontRole, String>,
    val locked: Set<FontRole>,
    val options: PairFontsOptions = PairFontsOptions(),
    val history: PairingHistory = PairingHistory.Empty,
    val selected: Int = 0,
) {
    /** The roles the engine fills in. */
    val openRoles: List<FontRole>
        get() = FontRole.entries.filter { it !in locked }

    /** The locked roles and their fonts. */
    val locks: Map<FontRole, String>
        get() = locked.mapNotNull { role -> families[role]?.let { role to it } }.toMap()

    /** Whether [role] can be locked now: it already is, or fewer than [MAX_LOCKS] roles are. */
    fun canLock(role: FontRole): Boolean = role in locked || locked.size < MAX_LOCKS

    /** Locks or unlocks [role]. A lock past [MAX_LOCKS] does nothing. */
    fun toggleLock(role: FontRole): PairFontsState = when {
        role in locked -> restart(locked = locked - role)
        canLock(role) -> restart(locked = locked + role)
        else -> this
    }

    /**
     * Sets [role]'s font to [family] and locks the role when it can, since an author who picks a
     * font for a role wants to keep it. With two roles already locked, an open role's pick only
     * changes its dropdown.
     */
    fun withFamily(role: FontRole, family: String): PairFontsState {
        val next = families + (role to family)
        return restart(families = next, locked = if (canLock(role)) locked + role else locked)
    }

    /** Changes the options. A new style range or variable preference starts a new history. */
    fun withOptions(next: PairFontsOptions): PairFontsState =
        if (next.register != options.register || next.preferVariable != options.preferVariable) {
            restart(options = next)
        } else {
            copy(options = next)
        }

    /**
     * The next Shuffle round: every open-role companion in [shown] joins [history], so the next
     * suggestions leave them out. The first kit of the new round is selected.
     */
    fun shuffled(shown: List<PairingKit>): PairFontsState {
        if (shown.isEmpty()) return this
        val added = HashMap<FontRole, MutableList<String>>()
        for (kit in shown) {
            for ((role, choice) in kit.choices) {
                if (choice.locked || role in locked) continue
                added.getOrPut(role) { mutableListOf() } += choice.candidate.key
            }
        }
        val shownByRole = FontRole.entries.associateWith { role ->
            (history.shownFor(role) + added[role].orEmpty()).distinct()
        }.filterValues { it.isNotEmpty() }
        return copy(history = PairingHistory(shownByRole, history.rounds + 1), selected = 0)
    }

    /**
     * Shows the selected pairing in the role dropdowns: every open role takes its font from
     * [kitFamilies]; the locked roles keep theirs. It keeps the suggestions, the history and the
     * selection, so the bar always names what `Use pairing` will apply.
     */
    fun showingKit(kitFamilies: Map<FontRole, String>): PairFontsState {
        val next = families + kitFamilies.filterKeys { it !in locked }
        return if (next == families) this else copy(families = next)
    }

    /** Selects kit [index]. */
    fun select(index: Int): PairFontsState = copy(selected = index.coerceAtLeast(0))

    private fun restart(
        families: Map<FontRole, String> = this.families,
        locked: Set<FontRole> = this.locked,
        options: PairFontsOptions = this.options,
    ): PairFontsState = PairFontsState(families, locked, options, PairingHistory.Empty, selected = 0)

    companion object {
        /** The most roles that can be locked; the engine needs at least one open role. */
        const val MAX_LOCKS: Int = 2

        /** How many kits the sheet shows at once. */
        const val KIT_COUNT: Int = 4

        /** The sheet's first state: the deck's current [families], with [lockedRole] locked. */
        fun initial(families: Map<FontRole, String>, lockedRole: FontRole = FontRole.Display): PairFontsState =
            PairFontsState(families, if (families[lockedRole] != null) setOf(lockedRole) else emptySet())
    }
}

/**
 * What Use pairing changes: the theme roles in [roles], the Google Fonts families in [download]
 * that the deck needs to embed first, and the bundled families in [builtIn] that it declares.
 */
data class PairFontsApplyPlan(
    val roles: Map<FontRole, String>,
    val download: List<GoogleFontFamily>,
    val builtIn: Map<String, List<DeckFontDeclaration>>,
) {
    companion object {
        /**
         * The plan for [kit]: a family that the deck declares needs nothing; a bundled family is
         * declared from the bundled files; any other family comes from [catalog]. A family that is
         * in none of them throws [IllegalArgumentException]. Each role in [roles] uses the exact
         * spelling it will have in the deck: the deck's own, the bundled one, or the catalog's.
         */
        fun of(kit: Map<FontRole, String>, declaredFamilies: List<String>, catalog: GoogleFontsCatalog): PairFontsApplyPlan {
            val download = LinkedHashMap<String, GoogleFontFamily>()
            val builtIn = LinkedHashMap<String, List<DeckFontDeclaration>>()
            val names = LinkedHashMap<String, String>()
            for (family in kit.values.distinct()) {
                val declared = DeckFontFamilyChoices.declaredName(family, declaredFamilies)
                if (declared != null) {
                    names[family] = declared
                    continue
                }
                val bundled = BundledFontCatalog.AllBundled.filter {
                    it.role != DeckFontDeclaration.ROLE_EMOJI && DeckFontFamilyChoices.sameFamily(it.family, family)
                }
                if (bundled.isNotEmpty()) {
                    builtIn[bundled.first().family] = bundled
                    names[family] = bundled.first().family
                    continue
                }
                val entry = requireNotNull(catalog.family(family)) { "The font \"$family\" is not in the deck or the Google Fonts catalog." }
                download[entry.key] = entry
                names[family] = entry.family
            }
            return PairFontsApplyPlan(kit.mapValues { (_, family) -> names.getValue(family) }, download.values.toList(), builtIn)
        }
    }
}
