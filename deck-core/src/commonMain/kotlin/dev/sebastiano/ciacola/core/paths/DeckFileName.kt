package dev.sebastiano.ciacola.core.paths

private const val DECK_FILE_ENDING = ".deck.json"
private const val JSON_ENDING = ".json"

/** [fileName] without its `.deck.json` ending, or `null` when it has another one. `Talk.DECK.JSON` is a deck file too. */
fun deckJsonFileStem(fileName: String): String? = fileName.withoutEnding(DECK_FILE_ENDING)

/** The name that the files beside the deck file [fileName] start with. A deck file can also end in only `.json`. */
fun deckSideFileStem(fileName: String): String =
    deckJsonFileStem(fileName) ?: fileName.withoutEnding(JSON_ENDING) ?: fileName

private fun String.withoutEnding(ending: String): String? =
    if (endsWith(ending, ignoreCase = true)) dropLast(ending.length) else null
