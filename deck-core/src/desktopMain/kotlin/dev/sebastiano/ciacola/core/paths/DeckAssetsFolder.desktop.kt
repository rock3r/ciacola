package dev.sebastiano.ciacola.core.paths

import java.nio.file.Files
import java.nio.file.Path

/**
 * The folder that holds the images and embedded fonts of the deck in [deckFile]: `<file stem>.assets`
 * when it exists, or else `<deckId>.assets`. `null` when neither exists: the first image or font then
 * creates `<deckId>.assets`. A renamed or copied deck file keeps its id, so the file name comes first.
 */
fun existingDeckAssetsFolder(deckFile: Path, deckId: String): Path? {
    val file = deckFile.toAbsolutePath().normalize()
    val fileName = file.fileName?.toString().orEmpty()
    val stem = if (fileName.endsWith(".deck.json")) {
        fileName.removeSuffix(".deck.json")
    } else {
        fileName.substringBeforeLast('.', fileName)
    }
    return listOf(stem, deckId).map { file.resolveSibling("$it.assets") }.firstOrNull { Files.isDirectory(it) }
}
