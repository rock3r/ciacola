package dev.sebastiano.ciacola.core.paths

import java.nio.file.Files
import java.nio.file.Path

/**
 * The folder that holds the images and embedded fonts of the deck in [deckFile]: `<file stem>.assets`
 * when it exists, or else `<deckId>.assets`. `null` when neither exists: the first image or font then
 * creates `<deckId>.assets`. A renamed or copied deck file keeps its id, so the file name comes first.
 * The unpacked files of a `.ciacola` document use [deckAssetsFolderOfFile] instead.
 */
fun existingDeckAssetsFolder(deckFile: Path, deckId: String): Path? {
    val byId = deckFile.toAbsolutePath().normalize().resolveSibling("$deckId.assets")
    return listOf(deckAssetsFolderOfFile(deckFile), byId).firstOrNull { Files.isDirectory(it) }
}

/** `<file stem>.assets` beside [deckFile], also when it does not exist. It stays the same when the deck id changes. */
fun deckAssetsFolderOfFile(deckFile: Path): Path {
    val file = deckFile.toAbsolutePath().normalize()
    val fileName = file.fileName?.toString().orEmpty()
    val stem = deckJsonFileStem(fileName) ?: fileName.substringBeforeLast('.', fileName)
    return file.resolveSibling("$stem.assets")
}
