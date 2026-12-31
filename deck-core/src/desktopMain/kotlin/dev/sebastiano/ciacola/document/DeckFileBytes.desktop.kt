package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * [DeckDocumentCodec.decode] for the raw [bytes] of a deck file.
 *
 * Bytes that are not valid UTF-8 are a load error. A lenient conversion would replace each of them
 * with U+FFFD, the deck would open, and the next save would write the damaged text to the file.
 *
 * A ZIP file, such as a `.ciacola` document, is not text either. It has its own message, because no
 * other encoding helps there.
 */
fun decodeDeckBytes(
    bytes: ByteArray,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    migrations: DeckMigrations = DeckMigrations.Default,
    assetExists: ((String) -> Boolean)? = null,
): DeckDecodeResult {
    if (startsLikeZip(bytes)) {
        return DeckDecodeResult.Failure(
            listOf(
                DocumentIssue(
                    severity = IssueSeverity.LoadError,
                    code = "NOT_DECK_JSON",
                    address = "<root>",
                    message = "This is a .ciacola document or another ZIP file, not a .deck.json file. " +
                        "Unpack the document first, with the unpack command, and use the .deck.json file from it.",
                ),
            ),
        )
    }
    val input = ByteBuffer.wrap(bytes)
    val text = try {
        // A new decoder reports malformed input; String and Charset.decode replace it.
        StandardCharsets.UTF_8.newDecoder().decode(input).toString()
    } catch (_: CharacterCodingException) {
        val lineFeed = '\n'.code.toByte()
        val validBytes = input.position()
        val lineStart = (validBytes - 1 downTo 0).firstOrNull { bytes[it] == lineFeed }?.plus(1) ?: 0
        return DeckDecodeResult.Failure(
            listOf(
                DocumentIssue(
                    severity = IssueSeverity.LoadError,
                    code = "INVALID_UTF8",
                    address = "<root>",
                    message = "The file is not saved as UTF-8 text. Save it again with the UTF-8 encoding.",
                    line = 1 + (0 until validBytes).count { bytes[it] == lineFeed },
                    column = 1 + String(bytes, lineStart, validBytes - lineStart, StandardCharsets.UTF_8).length,
                ),
            ),
        )
    }
    return DeckDocumentCodec.decode(text, specimens, effects, migrations, assetExists)
}

/** Whether [bytes] start with the signature of a ZIP file that has entries. */
private fun startsLikeZip(bytes: ByteArray): Boolean =
    bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

/**
 * The file that [file] points to when it is a symbolic link, otherwise [file] itself.
 *
 * A save replaces a directory entry. On a link, that would replace the link with a new regular file,
 * and the deck it points to would stop receiving the author's edits. A link whose target is missing
 * is returned as it is.
 */
fun followDeckLink(file: Path): Path = try {
    if (Files.isSymbolicLink(file)) file.toRealPath() else file
} catch (_: IOException) {
    file
}

/** Gives the file [to] the access rights of [from], the file that it replaces. */
internal fun keepPermissions(from: Path, to: Path) {
    if (!Files.exists(from)) return
    try {
        Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from))
    } catch (_: UnsupportedOperationException) {
        // Windows gives the file the rights of its folder.
    }
}

/**
 * Writes [bytes] to the new file [path], which then takes the place of [replaced].
 *
 * A new file has the default access rights. Without the rights of [replaced], a private deck would become
 * readable for others after a save, and a deck that a group shares would become read-only for the group.
 * It has no extended attributes either, so the deck would lose its Finder tags.
 */
internal fun AtomicFileOps.writeReplacementAndFsync(path: Path, bytes: ByteArray, replaced: Path) {
    writeFileAndFsync(path, bytes)
    keepExtendedAttributes(from = replaced, to = path)
    try {
        keepPermissions(from = replaced, to = path)
    } catch (_: IOException) {
        // Some network disks refuse to change the rights. The edits must still reach the file.
    }
}
