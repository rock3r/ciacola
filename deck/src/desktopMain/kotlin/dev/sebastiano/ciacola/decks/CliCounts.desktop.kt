package dev.sebastiano.ciacola.decks

/** A count in a message of the command line: "1 file", "2 files". Only for nouns that take a plain "s". */
internal fun countOf(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"
