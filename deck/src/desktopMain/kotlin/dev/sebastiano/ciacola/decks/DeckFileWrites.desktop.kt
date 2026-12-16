package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckFileSync
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Safe deck file writes for the command-line tools. A tool reads a deck, keeps [fingerprint] of the
 * bytes, and before it writes compares that with the file on disk, so it never overwrites a save that
 * happened in between. [writeAtomically] then replaces the file in one step, so a crash never leaves
 * a half-written deck.
 */
internal object DeckFileWrites {
    /** SHA-256 of [bytes], the same fingerprint [DeckFileSync] uses. */
    fun fingerprint(bytes: ByteArray): String = DeckFileSync.sha256Hex(bytes)

    /** SHA-256 of the bytes of [file]; null when it cannot be read. */
    fun fingerprintOf(file: Path): String? = try {
        fingerprint(Files.readAllBytes(file))
    } catch (_: IOException) {
        null
    }

    /** Writes [text] to a temporary file next to [target], then moves it over [target] atomically. */
    fun writeAtomically(target: Path, text: String) {
        val temp = Files.createTempFile(target.toAbsolutePath().parent, ".${target.fileName}.", ".tmp")
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8)
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
