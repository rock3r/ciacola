package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import dev.bnorm.storyboard.easel.LocalStoryboardDir
import dev.bnorm.storyboard.easel.resolveDefaultStoryboardDir
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.STORYBOARD_STATE_DIR_NAME
import dev.sebastiano.ciacola.core.paths.migrateLegacyStateFile
import dev.sebastiano.ciacola.core.paths.reviewsDir
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import dev.sebastiano.ciacola.core.paths.windowStateDir
import dev.sebastiano.ciacola.document.StudioSessionStore
import dev.sebastiano.ciacola.isSameFile
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The folder that the app was launched from. Only for finding what earlier releases kept there. */
internal fun launchFolder(): Path = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().normalize()

/**
 * Where earlier releases kept state when they were launched from [launchDir]: in `.storyboard` of the
 * workspace around it, or of [launchDir] itself. Studio only reads them, to copy what is there.
 */
internal fun oldStoryboardDirs(launchDir: Path): List<Path> =
    listOf(resolveDefaultStoryboardDir(launchDir), launchDir.resolve(".storyboard")).distinct()

/** Whether [dir] is the folder where Studio keeps the review folders of all decks. */
internal fun isAppReviewsDir(dir: Path, appPaths: CiacolaAppPaths): Boolean {
    val normalized = dir.toAbsolutePath().normalize()
    return normalized == appPaths.reviewsDir || isSameFile(normalized, appPaths.reviewsDir)
}

/**
 * The session of the app. It is the same one from every launch folder, so that Studio and the commands
 * agree on the deck that is open.
 *
 * Earlier releases had one session for each workspace. The first read copies the one of the workspace
 * around [launchDir], or else the one that was saved last.
 */
internal fun appSessionStore(appPaths: CiacolaAppPaths, launchDir: Path = launchFolder()): StudioSessionStore {
    val sessionFile = appPaths.configDir.resolve(SESSION_FILE_NAME)
    val old = if (Files.exists(sessionFile)) emptyList() else oldSessionFiles(appPaths, launchDir)
    return StudioSessionStore(sessionFile, otherLegacySessionFiles = old)
}

private fun oldSessionFiles(appPaths: CiacolaAppPaths, launchDir: Path): List<Path> {
    val ofThisWorkspace = oldStoryboardDirs(launchDir).flatMap { dir ->
        listOf(appPaths.storyboardStateDir(dir).resolve(SESSION_FILE_NAME), dir.resolve(SESSION_FILE_NAME))
    }
    val ofAnyWorkspace = filesIn(appPaths.configDir.resolve(STORYBOARD_STATE_DIR_NAME))
        .map { it.resolve(SESSION_FILE_NAME) }
        .filter { Files.isRegularFile(it) }
        .sortedByDescending { file -> runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L) }
    return (ofThisWorkspace + ofAnyWorkspace).distinct()
}

/**
 * Copies the window places of earlier releases to the app config folder, each one only while the new file
 * does not exist. Call it before the first window. It never throws: without a copy, a window opens in its
 * default place.
 *
 * @return the folder with the review folders of all decks.
 */
internal fun prepareStudioState(
    appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    launchDir: Path = launchFolder(),
): Path {
    for (file in oldStoryboardDirs(launchDir).flatMap(::filesIn)) {
        val name = file.fileName.toString()
        if (!name.endsWith(".json")) continue
        migrateLegacyStateFile(file, appPaths.windowStateDir.resolve(name), CiacolaLoggers.Deck, ::isWindowState)
    }
    return appPaths.reviewsDir
}

/** The old folder also has other JSON files. Only the state of a window has these two fields. */
private fun isWindowState(text: String): Boolean {
    val json = Json.parseToJsonElement(text) as? JsonObject ?: return false
    return "placement" in json && json["size"] is JsonObject
}

private fun filesIn(dir: Path): List<Path> =
    runCatching { Files.list(dir).use { files -> files.sorted().toList() } }.getOrDefault(emptyList())

/** Makes the Studio windows keep their places in the app config folder. */
@Composable
internal fun provideWindowStateDir(): ProvidedValue<Path?> =
    LocalStoryboardDir provides remember { CiacolaAppPaths.current().windowStateDir }

/**
 * Where the agent's push command runs for the deck in [deckFile]: the Ciacola checkout, when Studio runs
 * from one, or else the folder of the deck. An installed app can be launched from any folder.
 */
internal fun agentWorkspaceFor(workspaceRoot: Path, deckFile: String?): Path = when {
    Files.isDirectory(workspaceRoot.resolve("deck/src/desktopMain/resources")) -> workspaceRoot
    else -> deckFile?.let { Path.of(it).toAbsolutePath().parent }
        ?: Path.of(System.getProperty("user.home", ".")).toAbsolutePath()
}
