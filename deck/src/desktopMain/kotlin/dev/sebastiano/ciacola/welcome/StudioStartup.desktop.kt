package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.studio.ACTIVE_DECK_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.studio.DECK_SWITCH_PROBE_PROPERTY
import dev.sebastiano.ciacola.studio.DebugFrameTimes
import kotlin.math.abs

/** What the app shows first. */
internal sealed interface StudioStart {
    /** The welcome window. */
    data object Welcome : StudioStart

    /** The deck that `-Dciacola.deck` names, else the last one, as `resolveInitialDeck` finds it. */
    data object NamedOrLastDeck : StudioStart

    /** The deck that was open when the user chose Restart App in a hot-reload run. */
    data class Reopen(val deckId: String, val file: String?) : StudioStart
}

/**
 * Chooses what the app shows first.
 *
 * @param namedDeck The value of `-Dciacola.deck`.
 * @param restart What the app process before this one left for a restart, or `null`.
 * @param isHotReloadRun A run under Compose Hot Reload. Its tools can restart the app themselves, and
 *   the new process cannot tell that from a first start. So it opens the last deck if there is one.
 * @param runsByItself A debug run that steps through a deck or switches decks with nobody at the
 *   keyboard, so it needs a deck.
 */
internal fun chooseStudioStart(
    namedDeck: String?,
    restart: StudioRestart?,
    isHotReloadRun: Boolean,
    hasLastDeck: () -> Boolean,
    runsByItself: Boolean,
): StudioStart = when {
    restart != null -> restart.deckId?.let { StudioStart.Reopen(it, restart.file) } ?: StudioStart.Welcome
    !namedDeck.isNullOrBlank() || runsByItself -> StudioStart.NamedOrLastDeck
    isHotReloadRun && hasLastDeck() -> StudioStart.NamedOrLastDeck
    else -> StudioStart.Welcome
}

/** [chooseStudioStart] with the properties and the environment of this process. */
internal fun chooseStudioStart(isHotReloadRun: Boolean, hasLastDeck: () -> Boolean): StudioStart = chooseStudioStart(
    namedDeck = System.getProperty(ACTIVE_DECK_SYSTEM_PROPERTY),
    restart = StudioRestart.from(System.getenv(), System.currentTimeMillis()),
    isHotReloadRun = isHotReloadRun,
    hasLastDeck = hasLastDeck,
    runsByItself = listOf(DebugFrameTimes.AUTO_ADVANCE_PROPERTY, DECK_SWITCH_PROBE_PROPERTY)
        .any { !System.getProperty(it).isNullOrBlank() },
)

/**
 * What an app process hands to the one that replaces it when the user chooses Restart App: the open
 * deck, or no [deckId] when the welcome window was open. It wins over `-Dciacola.deck`, which the new
 * process gets again, because the user may have opened another deck since.
 */
internal data class StudioRestart(val deckId: String?, val file: String?) {
    fun writeTo(environment: MutableMap<String, String>, nowMillis: Long) {
        environment[RESTARTED_AT] = nowMillis.toString()
        environment[DECK_ID] = deckId.orEmpty()
        environment[DECK_FILE] = file.orEmpty()
    }

    companion object {
        private const val RESTARTED_AT = "CIACOLA_RESTARTED_AT"
        private const val DECK_ID = "CIACOLA_RESTART_DECK"
        private const val DECK_FILE = "CIACOLA_RESTART_DECK_FILE"

        /** A process started later from this environment gets it too, so an old note does not count. */
        private const val VALID_FOR_MS = 60_000L

        fun of(openDeck: DeckEntry?): StudioRestart = StudioRestart(openDeck?.id, openDeck?.externalFilePath)

        fun from(environment: Map<String, String>, nowMillis: Long): StudioRestart? {
            val restartedAt = environment[RESTARTED_AT]?.toLongOrNull() ?: return null
            if (abs(nowMillis - restartedAt) > VALID_FOR_MS) return null
            return StudioRestart(
                deckId = environment[DECK_ID]?.takeIf { it.isNotBlank() },
                file = environment[DECK_FILE]?.takeIf { it.isNotBlank() },
            )
        }
    }
}
