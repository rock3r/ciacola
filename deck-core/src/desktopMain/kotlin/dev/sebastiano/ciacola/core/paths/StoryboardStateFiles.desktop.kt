package dev.sebastiano.ciacola.core.paths

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.slf4j.Logger

/** Folder under [CiacolaAppPaths.configDir] that holds Studio state for each workspace folder. */
const val STORYBOARD_STATE_DIR_NAME: String = "storyboards"

/**
 * Holds the review folders of all decks: comments, claims, captures and the agent heartbeat. They are the
 * work of the author and cannot be made again, so they are data and not cache.
 */
val CiacolaAppPaths.reviewsDir: Path get() = dataDir.resolve("reviews")

/** Holds one small file for each Studio window, with its place and size. */
val CiacolaAppPaths.windowStateDir: Path get() = configDir.resolve("windows")

private const val HASH_HEX_CHARS = 16
private const val MAX_HINT_CHARS = 40

/**
 * The folder in the app config folder for the settings that belong to [storyboardDir]: the review
 * folder of a deck, or a folder that a command names with `--storyboard-dir`. Earlier releases also kept
 * the session of each workspace here, for its `.storyboard/` folder.
 *
 * Each [storyboardDir] gets its own folder, so two decks never share these settings. The
 * folder name is a readable hint plus a hash of the absolute path, for example
 * `<configDir>/storyboards/ciacola-1a2b3c4d5e6f7a8b`.
 */
fun CiacolaAppPaths.storyboardStateDir(storyboardDir: Path): Path {
    val normalized = storyboardDir.toAbsolutePath().normalize()
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(normalized.toString().toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(HASH_HEX_CHARS)
    val hint = storyboardStateHint(normalized)
    return configDir.resolve(STORYBOARD_STATE_DIR_NAME).resolve(if (hint.isEmpty()) hash else "$hint-$hash")
}

/** The parent folder name for a hidden folder such as `.storyboard/`, otherwise the folder's own name. */
private fun storyboardStateHint(normalized: Path): String {
    val name = normalized.fileName?.toString().orEmpty()
    val raw = if (name.startsWith(".")) normalized.parent?.fileName?.toString().orEmpty() else name
    return raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_').take(MAX_HINT_CHARS)
}

/**
 * Copies [legacyFile] to [targetFile] once, when [targetFile] does not exist yet and the text of
 * [legacyFile] passes [isReadable]. Never deletes or changes [legacyFile], and never replaces a
 * [targetFile] that appears in the meantime.
 *
 * Logs the move at INFO on [logger], with the two paths only.
 *
 * @return true when this call created [targetFile] from [legacyFile].
 */
fun migrateLegacyStateFile(
    legacyFile: Path,
    targetFile: Path,
    logger: Logger,
    isReadable: (String) -> Boolean,
): Boolean {
    if (Files.exists(targetFile) || !Files.isRegularFile(legacyFile)) return false
    val text = runCatching { Files.readString(legacyFile, StandardCharsets.UTF_8) }.getOrNull() ?: return false
    if (!runCatching { isReadable(text) }.getOrDefault(false)) return false
    val target = targetFile.toAbsolutePath().normalize()
    val parent = target.parent ?: return false
    return runCatching {
        Files.createDirectories(parent)
        val tmp = Files.createTempFile(parent, ".${target.fileName}.", ".migrating")
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8)
            // No REPLACE_EXISTING: a target written since the check above wins over the old file.
            Files.move(tmp, target)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
        logger.info("Migrated {} to {}; the old file stays in place", legacyFile.toAbsolutePath().normalize(), target)
        true
    }.getOrElse { error ->
        if (error !is FileAlreadyExistsException) {
            logger.warn("Could not migrate {} to {}: {}", legacyFile.toAbsolutePath().normalize(), target, error.javaClass.simpleName)
        }
        false
    }
}

/** The most damaged copies kept of one file. Past that, the newest copy replaces the last one. */
private const val MAX_DAMAGED_COPIES = 20

/**
 * Copies [file], which Studio could not read and is about to replace, next to it as
 * `<name>.corrupt.<extension>`. An earlier copy with other content stays: the new one is then
 * called `<name>.corrupt-2.<extension>`, and so on. The same content is copied only once.
 *
 * @return the copy, or null when it could not be made.
 */
fun copyDamagedStateFile(file: Path): Path? {
    if (!Files.isRegularFile(file)) return null
    val name = file.fileName.toString()
    val extension = name.substringAfterLast('.', "")
    val base = if (extension.isEmpty()) name else name.substringBeforeLast('.')
    val suffix = if (extension.isEmpty()) "" else ".$extension"
    return try {
        for (number in 1..MAX_DAMAGED_COPIES) {
            val copy = file.resolveSibling(if (number == 1) "$base.corrupt$suffix" else "$base.corrupt-$number$suffix")
            if (Files.isRegularFile(copy) && Files.mismatch(file, copy) == -1L) return copy
            if (number == MAX_DAMAGED_COPIES) return Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING)
            try {
                return Files.copy(file, copy)
            } catch (_: FileAlreadyExistsException) {
                // Another damaged file has this name. Try the next one.
            }
        }
        null
    } catch (_: IOException) {
        null
    }
}
