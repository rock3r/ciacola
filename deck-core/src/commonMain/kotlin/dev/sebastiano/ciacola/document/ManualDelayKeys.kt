package dev.sebastiano.ciacola.document

import dev.bnorm.storyboard.text.magic.MagicTextDiff

/**
 * The keys of `stagger.manual` in a text morph.
 *
 * A key is the address of a piece. A leaving `>` and an arriving `->` would both be `->#0`, so the
 * leaving one is then `->#00` ([MagicTextDiff.fragmentAddresses]). The zero always means "leaving
 * piece". A text edit can end the clash: the piece is then `->#0` again, but the saved key keeps its
 * zero. Every reader of the keys goes through [byPieceAddress], which accepts both forms.
 */
object ManualDelayKeys {

    /** Whether the occurrence in [key] has a leading zero, as in `->#00`, `->#01` or `->#010`. */
    fun isPadded(key: String): Boolean {
        val occurrence = key.substring(key.lastIndexOf('#') + 1)
        return occurrence.length > 1 && occurrence.length < key.length && occurrence[0] == '0' && occurrence.all { it in '0'..'9' }
    }

    /**
     * [manual] with each delay of a [leaving] piece under the address the piece has now. When both
     * forms of a key are saved, the exact address wins and the padded one goes.
     *
     * It never reads a key without the zero for a piece whose address has it: that key belongs to
     * the target piece.
     */
    fun byPieceAddress(manual: Map<String, Int>, leaving: Collection<String>): Map<String, Int> {
        if (manual.keys.none(::isPadded)) return manual
        val result = LinkedHashMap(manual)
        for (address in leaving) {
            if (isPadded(address)) continue
            val delayMs = result.remove(MagicTextDiff.withPaddedOccurrence(address)) ?: continue
            if (address !in result) result[address] = delayMs
        }
        return result
    }

    /** The addresses of the pieces that leave in [pieces]. Only a text morph has them, not an exit build. */
    fun leavingAddresses(pieces: PieceSchedule?): List<String> {
        val slots = pieces?.slots.orEmpty()
        // Every text morph has the `@size` slot, and no delivery has it.
        if (slots.none { it.address == Slot.SIZE_ADDRESS }) return emptyList()
        return slots.filter { it.phase == SlotPhase.Exit }.map { it.address }
    }

    /** The addresses of all pieces of [text], as target pieces. */
    internal fun targetAddresses(text: String, by: FragmentUnit): Set<String> =
        TextTokenizer.tokenizeFragments(text, by).mapTo(HashSet()) { it.address }

    /**
     * [manual] with a leading zero on each leaving piece's key that is an address in [targets].
     * Without it, the delay would go to the target piece. A key in [ownedByTarget] stays: it already
     * is the target piece's.
     */
    internal fun padClashingExits(
        manual: Map<String, Int>,
        targets: Set<String>,
        ownedByTarget: Set<String> = emptySet(),
    ): Map<String, Int> {
        val clashing = manual.keys.filter {
            it in targets && it !in ownedByTarget && FragmentProvenance.parseAddress(it)?.isExit == true
        }
        if (clashing.isEmpty()) return manual
        val result = LinkedHashMap(manual)
        for (key in clashing) {
            result[MagicTextDiff.withPaddedOccurrence(key)] = manual.getValue(key)
            result.remove(key)
        }
        return result
    }

    /**
     * Runs [remap] for an edit of the source text on the leaving pieces' keys only. A key such as
     * `->#0` that is an address in [targets] is the arriving piece's, so it stays as it is.
     */
    internal fun remapExits(
        manual: Map<String, Int>,
        targets: Set<String>,
        remap: (Map<String, Int>) -> ManualDelayRemapResult,
    ): ManualDelayRemapResult {
        val arriving = manual.filterKeys { it in targets && FragmentProvenance.parseAddress(it)?.isExit == true }
        val result = remap(manual - arriving.keys)
        return result.copy(updatedManual = padClashingExits(result.updatedManual, targets) + arriving)
    }
}
