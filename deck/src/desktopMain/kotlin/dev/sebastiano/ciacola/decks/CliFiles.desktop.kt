package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DocumentIssue
import java.io.IOException
import java.io.PrintStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** The text of [file]. The error for one that is not UTF-8 names it, which the JDK's own error does not. */
internal fun readUtf8Text(file: Path): String = try {
    Files.readString(file, StandardCharsets.UTF_8)
} catch (e: CharacterCodingException) {
    throw IOException("$file is not saved as UTF-8 text. Save it again with the UTF-8 encoding.", e)
}

/** Prints why the deck from [source] does not load, with its file, on [err]. */
internal fun printDeckErrors(source: DeckSource, errors: List<DocumentIssue>, err: PrintStream = System.err) {
    val name = when (source) {
        is DeckSource.File -> source.file.toString()
        is DeckSource.Resource -> source.resourcePath
    }
    err.println("Error: $name does not load:")
    errors.forEach { err.println("  [${it.severity}] ${it.code} @ ${it.address}: ${it.message}") }
}
