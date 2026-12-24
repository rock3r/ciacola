package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.followDeckLink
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

    /** Why files cannot be written in [folder], or null. It does not need to exist yet. */
    fun folderProblem(folder: Path): String? {
        val existing = generateSequence(folder.toAbsolutePath()) { it.parent }.first { Files.exists(it) }
        return when {
            !Files.isDirectory(existing) -> "$existing is a file, not a folder."
            !Files.isWritable(existing) -> "$existing is not writable."
            else -> null
        }
    }

    /**
     * Writes [text] to a temporary file next to [target], then moves it over [target] atomically.
     * When [target] is a symbolic link, this writes the file it points to and keeps the link.
     * A file that exists keeps its permissions: a temporary file is readable by its owner only.
     */
    fun writeAtomically(target: Path, text: String) {
        val file = followDeckLink(target)
        val temp = Files.createTempFile(file.toAbsolutePath().parent, ".${file.fileName}.", ".tmp")
        try {
            Files.writeString(temp, text, StandardCharsets.UTF_8)
            if (Files.exists(file) && "posix" in file.fileSystem.supportedFileAttributeViews()) {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(file))
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
