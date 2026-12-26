package dev.bnorm.storyboard.easel.export

import java.io.File

/** Where Homebrew links its programs: on Apple silicon, then on Intel. */
internal val HOMEBREW_BIN_DIRS = listOf("/opt/homebrew/bin", "/usr/local/bin")

/**
 * The `ffmpeg` command to run: the one on [searchPath], else the one Homebrew installed. An app
 * opened from Finder does not get the shell's `PATH`, so Homebrew's folders are not on it. When
 * there is none, this returns the plain name, and starting it fails.
 */
internal fun findFfmpeg(
    searchPath: String? = System.getenv("PATH"),
    fallbackDirs: List<String> = HOMEBREW_BIN_DIRS,
): String = installedFfmpeg(searchPath, fallbackDirs) ?: "ffmpeg"

/** The command of [findFfmpeg], or `null` when there is no ffmpeg in any of the folders. */
internal fun installedFfmpeg(searchPath: String?, fallbackDirs: List<String>): String? {
    fun ffmpegIn(dir: String): File? = File(dir, "ffmpeg").takeIf { it.isFile && it.canExecute() }
    val onPath = searchPath.orEmpty().split(File.pathSeparatorChar).any { it.isNotEmpty() && ffmpegIn(it) != null }
    if (onPath) return "ffmpeg"
    return fallbackDirs.firstNotNullOfOrNull(::ffmpegIn)?.path
}

/**
 * Runs [action] if the process is told to stop (Ctrl+C, a logout) before the returned function is
 * called. Such a stop runs no `finally` block.
 */
internal fun runAtShutdown(action: () -> Unit): () -> Unit {
    val hook = Thread(action, "ffmpeg-cleanup")
    Runtime.getRuntime().addShutdownHook(hook)
    return {
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (_: IllegalStateException) {
            // Already stopping: the hook runs, and finds nothing left to clean up.
        }
    }
}
