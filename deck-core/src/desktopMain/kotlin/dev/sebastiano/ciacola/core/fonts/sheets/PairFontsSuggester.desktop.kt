package dev.sebastiano.ciacola.core.fonts.sheets

import dev.sebastiano.ciacola.core.fonts.pairing.CandidateSource
import dev.sebastiano.ciacola.core.fonts.pairing.FontAnchor
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairing
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingHistory
import dev.sebastiano.ciacola.core.fonts.pairing.PairingKit
import dev.sebastiano.ciacola.core.fonts.pairing.PairingOptions
import dev.sebastiano.ciacola.core.fonts.pairing.UnknownFontException
import java.io.File

/**
 * The kits the Pair Fonts sheet shows for one [PairFontsState], or [message] when there are none:
 * no role is locked, a locked font cannot be measured, or no companion is left.
 */
data class PairFontsSuggestions(val kits: List<PairingKit>, val message: String? = null)

/**
 * Turns a [PairFontsState] into kits with [pairing]. Reads no network and writes no files.
 *
 * A locked family is found in the Google Fonts catalog first. A family the catalog does not have,
 * such as a font that only this deck embeds, is measured from its file, which [localFile] finds.
 */
class PairFontsSuggester(
    val pairing: FontPairing = FontPairing(),
    private val localFile: (family: String) -> File? = { null },
) {
    /** The anchor that locks [family], or `null` when Studio cannot measure it. */
    fun anchorFor(family: String): FontAnchor? {
        if (pairing.catalog.family(family) != null) return FontAnchor.GoogleFont(family)
        val file = localFile(family)?.takeIf { it.isFile } ?: return null
        return FontAnchor.LocalFile(file)
    }

    /**
     * Up to [PairFontsState.KIT_COUNT] kits for [state], best first, without the companions in its
     * history. When Shuffle has shown every companion, it starts again from the best kits.
     */
    fun suggest(state: PairFontsState): PairFontsSuggestions {
        val locks = state.locks
        if (locks.isEmpty()) return PairFontsSuggestions(emptyList(), "Lock one or two roles to see pairings.")
        val anchors = LinkedHashMap<FontRole, FontAnchor>()
        for ((role, family) in locks) {
            anchors[role] = anchorFor(family)
                ?: return PairFontsSuggestions(emptyList(), "Studio cannot measure $family, so it cannot pair around it. Pick another ${role.name} font.")
        }
        val options = PairingOptions(register = state.options.register)
        val kits = try {
            kitsFor(anchors, options, state)
                .ifEmpty { if (state.history.isEmpty) emptyList() else kitsFor(anchors, options, state.copy(history = PairingHistory.Empty)) }
        } catch (error: UnknownFontException) {
            return PairFontsSuggestions(emptyList(), error.message)
        }
        if (kits.isEmpty()) return PairFontsSuggestions(emptyList(), "No pairing fits these locks. Unlock a role or change the style range.")
        // A locked font keeps the name the deck uses, even when its file names itself differently.
        return PairFontsSuggestions(
            kits.map { kit ->
                kit.copy(
                    choices = kit.choices.mapValues { (role, choice) ->
                        val name = locks[role]
                        if (choice.locked && name != null) choice.copy(candidate = choice.candidate.copy(family = name)) else choice
                    },
                )
            },
        )
    }

    private fun kitsFor(anchors: Map<FontRole, FontAnchor>, options: PairingOptions, state: PairFontsState): List<PairingKit> {
        val count = PairFontsState.KIT_COUNT
        if (!state.options.preferVariable) return pairing.suggest(anchors, options, limit = count, history = state.history)
        // Prefer variable: look further down the list, then put the kits with fewer static
        // suggestions first. The sort is stable, so equal kits keep the engine's order.
        return pairing.suggest(anchors, options, limit = count * PREFER_VARIABLE_DEPTH, history = state.history)
            .sortedBy { kit -> kit.choices.values.count { !it.locked && !it.candidate.isVariable } }
            .take(count)
    }

    /** The family of each role of [kit], by name. */
    fun familiesOf(kit: PairingKit): Map<FontRole, String> = kit.choices.mapValues { it.value.candidate.family }

    /** Whether [kit]'s [role] font comes from the catalog, so it may need a download. */
    fun isCatalogChoice(kit: PairingKit, role: FontRole): Boolean = kit[role].candidate.source == CandidateSource.Catalog

    private companion object {
        /** How many times more kits Prefer variable fonts looks at before it sorts them. */
        const val PREFER_VARIABLE_DEPTH = 4
    }
}
