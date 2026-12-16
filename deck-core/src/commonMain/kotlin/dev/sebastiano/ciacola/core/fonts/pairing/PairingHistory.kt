package dev.sebastiano.ciacola.core.fonts.pairing

/**
 * The companions that a [FontPairingSession] has already shown, so that a later session can carry
 * on where it stopped instead of offering the same kits again.
 *
 * A caller that keeps a history between runs (Studio per deck, or a command-line tool in a small
 * state file) never sees the same companion twice for a role until it resets. Read the current
 * value from [FontPairingSession.history], store it with [encode], and pass [decode]d text to
 * `FontPairingEngine.session` later.
 *
 * @property shown The family keys ([PairingCandidate.key]) shown for each role, oldest first.
 * @property rounds The number of rounds served. A session that resumes with a non-zero value adds
 *   its seeded jitter from the first round, so it does not start with the plain best kit again.
 */
data class PairingHistory(
    val shown: Map<FontRole, List<String>> = emptyMap(),
    val rounds: Int = 0,
) {
    /** The family keys shown for [role], oldest first. */
    fun shownFor(role: FontRole): List<String> = shown[role].orEmpty()

    /** `true` when no round has been served and nothing has been shown. */
    val isEmpty: Boolean
        get() = rounds == 0 && shown.values.all { it.isEmpty() }

    /**
     * Writes the history as plain text: one `rounds` line, then one `Role<TAB>key` line per shown
     * family. [decode] reads it back.
     */
    fun encode(): String = buildString {
        append(ROUNDS).append('\t').append(rounds).append('\n')
        for (role in FontRole.entries) {
            for (key in shownFor(role)) {
                if (key.isBlank() || key.any { it == '\t' || it == '\n' || it == '\r' }) continue
                append(role.name).append('\t').append(key).append('\n')
            }
        }
    }

    companion object {
        /** A history with nothing shown. */
        val Empty: PairingHistory = PairingHistory()

        private const val ROUNDS = "rounds"

        /**
         * Reads text written by [encode]. It never throws: lines it cannot read are skipped, and a
         * key that appears twice for a role counts once.
         */
        fun decode(text: String): PairingHistory {
            var rounds = 0
            val shown = FontRole.entries.associateWith { LinkedHashSet<String>() }
            for (line in text.lineSequence()) {
                val parts = line.trim().split('\t')
                if (parts.size != 2) continue
                val (name, value) = parts
                if (name == ROUNDS) {
                    rounds = value.trim().toIntOrNull()?.coerceAtLeast(0) ?: rounds
                    continue
                }
                val role = FontRole.entries.firstOrNull { it.name == name } ?: continue
                val key = value.trim().lowercase()
                if (key.isNotEmpty()) shown.getValue(role) += key
            }
            return PairingHistory(shown.filterValues { it.isNotEmpty() }.mapValues { it.value.toList() }, rounds)
        }
    }
}
