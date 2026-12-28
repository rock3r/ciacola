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
 * them again. Every change to the locks or to the style range starts a new history. [picked] holds
 * the fonts the author chose for open roles that could not be locked; they replace the selected
 * pairing's fonts until the author selects a pairing, shuffles or changes the style range. [kept] holds
 * the roles whose font is still the one that the sheet opened with. `Use pairing` leaves such a role
 * alone while it is locked ([appliedRoles]).
 */
data class PairFontsState(
    val families: Map<FontRole, String>,
    val locked: Set<FontRole>,
    val options: PairFontsOptions = PairFontsOptions(),
    val history: PairingHistory = PairingHistory.Empty,
    val selected: Int = 0,
    val picked: Map<FontRole, String> = emptyMap(),
    val kept: Set<FontRole> = emptySet(),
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
        role in locked -> restart(locked = locked - role, picked = picked - role)
        canLock(role) -> restart(locked = locked + role, picked = picked - role)
        else -> this
    }

    /**
     * Sets [role]'s font to [family] and locks the role when it can, since an author who picks a
     * font for a role wants to keep it. With two roles already locked, the pick replaces the
     * selected pairing's font for that role ([picked]) and keeps the suggestions as they are.
     */
    fun withFamily(role: FontRole, family: String): PairFontsState {
        val next = families + (role to family)
        if (!canLock(role)) return copy(families = next, picked = picked + (role to family), kept = kept - role)
        return restart(families = next, locked = locked + role, picked = picked - role, kept = kept - role)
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
     *
     * A companion that is already in [history] is shown again only when Shuffle ran out of companions
     * and started again. The history then starts again too. Otherwise, every later round would run out
     * again and show the same kits.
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
        val startedAgain = added.any { (role, keys) ->
            val seen = history.shownFor(role)
            keys.any { it in seen }
        }
        val earlier = if (startedAgain) PairingHistory.Empty else history
        val shownByRole = FontRole.entries.associateWith { role ->
            (earlier.shownFor(role) + added[role].orEmpty()).distinct()
        }.filterValues { it.isNotEmpty() }
        return copy(history = PairingHistory(shownByRole, history.rounds + 1), selected = 0, picked = emptyMap())
    }

    /**
     * Shows the selected pairing in the role dropdowns: every open role takes its font from
     * [kitFamilies], or from [picked]; the locked roles keep theirs. It keeps the suggestions, the history and the
     * selection, so the bar always names what `Use pairing` will apply.
     */
    fun showingKit(kitFamilies: Map<FontRole, String>): PairFontsState {
        val next = families + rolesFor(kitFamilies).filterKeys { it !in locked }
        return if (next == families) this else copy(families = next, kept = kept.filterTo(HashSet()) { next[it] == families[it] })
    }

    /**
     * The fonts of a selected pairing with [kitFamilies]: its own, with the locked fonts and the author's
     * [picked] ones in their place. The bar shows those, so they also win over a pairing of older locks.
     */
    fun rolesFor(kitFamilies: Map<FontRole, String>): Map<FontRole, String> = kitFamilies + locks + picked

    /** What the suggestions depend on. Suggestions for another key belong to an earlier state. */
    val suggestionsKey: PairFontsSuggestionsKey
        get() = PairFontsSuggestionsKey(locks, options.register, options.preferVariable, history)

    /**
     * The fonts that `Use pairing` sets for a selected pairing with [kitFamilies]: those of [rolesFor],
     * without the locked roles that nobody changed. A pairing sets every style of a role to one font, so
     * writing such a role would also replace the font of a style that has its own.
     */
    fun appliedRoles(kitFamilies: Map<FontRole, String>): Map<FontRole, String> =
        rolesFor(kitFamilies).filterKeys { it !in locked || it !in kept }

    /** Selects kit [index] with its own fonts, so an earlier pick no longer applies. */
    fun select(index: Int): PairFontsState = copy(selected = index.coerceAtLeast(0), picked = emptyMap())

    private fun restart(
        families: Map<FontRole, String> = this.families,
        locked: Set<FontRole> = this.locked,
        options: PairFontsOptions = this.options,
        picked: Map<FontRole, String> = emptyMap(),
        kept: Set<FontRole> = this.kept,
    ): PairFontsState = PairFontsState(families, locked, options, PairingHistory.Empty, selected = 0, picked = picked, kept = kept)

    companion object {
        /** The most roles that can be locked; the engine needs at least one open role. */
        const val MAX_LOCKS: Int = 2

        /** How many kits the sheet shows at once. */
        const val KIT_COUNT: Int = 4

        /** The sheet's first state: the deck's current [families], with [lockedRole] locked. */
        fun initial(families: Map<FontRole, String>, lockedRole: FontRole = FontRole.Display): PairFontsState =
            PairFontsState(families, if (families[lockedRole] != null) setOf(lockedRole) else emptySet(), kept = families.keys)

        /**
         * The first state for a picker that shows [family] in [role]: the theme's [families], with [role]
         * locked to [family]. A style of the role can have another font than the theme's font for the role.
         * Without a [family], the role shows the theme's font.
         */
        fun forPicker(families: Map<FontRole, String>, role: FontRole?, family: String?): PairFontsState =
            initial(if (role != null && family != null) families + (role to family) else families, role ?: FontRole.Display)

        /** The first state for a [family] that the author chose for [role]: it is locked, and `Use pairing` sets it. */
        fun forChoice(families: Map<FontRole, String>, role: FontRole, family: String): PairFontsState =
            PairFontsState(families + (role to family), setOf(role), kept = families.keys - role)
    }
}

/** The parts of [PairFontsState] that the engine reads: the locked fonts, the two options and the Shuffle history. */
data class PairFontsSuggestionsKey(
    val locks: Map<FontRole, String>,
    val register: PairingRegister,
    val preferVariable: Boolean,
    val history: PairingHistory,
)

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
         * A declared family in [familiesWithoutFiles] is planned like one that the deck does not have, so it
         * gets its files. When there are no files for it, the deck's declaration stays.
         */
        fun of(
            kit: Map<FontRole, String>,
            declaredFamilies: List<String>,
            catalog: GoogleFontsCatalog,
            familiesWithoutFiles: Set<String> = emptySet(),
        ): PairFontsApplyPlan {
            val download = LinkedHashMap<String, GoogleFontFamily>()
            val builtIn = LinkedHashMap<String, List<DeckFontDeclaration>>()
            val names = LinkedHashMap<String, String>()
            for (family in kit.values.distinct()) {
                val declared = DeckFontFamilyChoices.declaredName(family, declaredFamilies)
                val complete = familiesWithoutFiles.none { DeckFontFamilyChoices.sameFamily(it, family) }
                if (declared != null && complete) {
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
                val entry = catalog.family(family)
                    ?: declared?.let { name -> catalog.families.firstOrNull { DeckFontFamilyChoices.sameFamily(it.family, name) } }
                if (entry == null && declared != null) {
                    names[family] = declared
                    continue
                }
                requireNotNull(entry) { "The font \"$family\" is not in the deck or the Google Fonts catalog." }
                download[entry.key] = entry
                names[family] = entry.family
            }
            return PairFontsApplyPlan(kit.mapValues { (_, family) -> names.getValue(family) }, download.values.toList(), builtIn)
        }
    }
}
