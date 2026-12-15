package dev.sebastiano.ciacola.core.fonts.google

import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A failure of the Google Fonts downloader or embedder, with a message that can be shown to the
 * author as it is. When one is thrown, neither the deck nor the cache is left half-written.
 */
class GoogleFontsException(val reason: Reason, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Reason {
        /** Neither download host answered, or both answered with an error. */
        Network,

        /** A downloaded or cached file is not what the repository holds: wrong size or hash, or not a font. */
        Integrity,

        /** A name from the catalog or `METADATA.pb` would leave its folder, or a symbolic link leaves it. */
        UnsafePath,

        /** The disk is full. */
        DiskFull,

        /** Another file-system error, such as a missing permission. */
        Disk,

        /** The deck refused the edit: its result would not load. */
        Rejected,
    }
}

/**
 * Checks every name that comes from the catalog or from `METADATA.pb` before it becomes part of a
 * path, and keeps every path inside its root folder.
 */
object GoogleFontsPathGuard {
    private val REPO_DIR = Regex("^(ofl|apache|ufl)/[a-z0-9_]+$")
    private val SLUG = Regex("^[a-z0-9_]+$")
    private val FILE_NAME = Regex("^[A-Za-z0-9_][A-Za-z0-9_.,+\\-\\[\\]]*$")
    private val REVISION = Regex("^([0-9a-f]{40}|main)$")
    private const val MAX_NAME_LENGTH = 200

    /** [repoDir], such as `ofl/bitter`, when it is a family folder of the repository. */
    fun requireRepoDir(repoDir: String): String = repoDir.also {
        if (!REPO_DIR.matches(it)) unsafe("The catalog folder '$it' is not a Google Fonts family folder.")
    }

    /** [slug], such as `bitter`, when it is one plain folder name. */
    fun requireSlug(slug: String): String = slug.also {
        if (!SLUG.matches(it) || it.length > MAX_NAME_LENGTH) unsafe("The font folder name '$it' is not allowed.")
    }

    /** [name], such as `Bitter[wght].ttf`, when it is one plain file name, with no folder part. */
    fun requireFileName(name: String): String = name.also {
        if (!FILE_NAME.matches(it) || it.length > MAX_NAME_LENGTH || ".." in it) unsafe("The file name '$it' is not allowed.")
    }

    /** [revision] when it is a full commit hash or `main`. */
    fun requireRevision(revision: String): String = revision.also {
        if (!REVISION.matches(it)) unsafe("The repository revision '$it' is not a commit hash.")
    }

    /** [deckId] when `<deckId>.assets` is one plain folder name. */
    fun requireDeckId(deckId: String): String = deckId.also {
        val bad = it.isBlank() || it.startsWith(".") || it.length > MAX_NAME_LENGTH ||
            it.any { ch -> ch == '/' || ch == '\\' || ch == ':' || ch.code < 0x20 }
        if (bad) unsafe("The deck id '$it' cannot name an assets folder.")
    }

    /**
     * [root] resolved with [segments], after checking that the result stays inside [root] and that
     * no existing part of it is a symbolic link that leads outside [root]. [root] must exist.
     */
    fun resolveInside(root: Path, vararg segments: String): Path {
        val base = root.toAbsolutePath().normalize()
        val realBase = try {
            base.toRealPath()
        } catch (error: IOException) {
            throw diskError("The folder $base cannot be read.", error)
        }
        var current = base
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == ".." || '/' in segment || '\\' in segment) {
                unsafe("The path part '$segment' is not allowed.")
            }
            current = current.resolve(segment).normalize()
            if (!current.startsWith(base)) unsafe("$current is outside $base.")
            if (Files.isSymbolicLink(current)) {
                val real = try {
                    current.toRealPath()
                } catch (error: IOException) {
                    unsafe("The symbolic link $current points to a missing file.")
                }
                if (!real.startsWith(realBase)) unsafe("The symbolic link $current leads outside $base.")
            }
        }
        return current
    }

    /** Whether [path] is a regular file that is not a symbolic link. */
    fun isPlainFile(path: Path): Boolean = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)

    private fun unsafe(message: String): Nothing = throw GoogleFontsException(GoogleFontsException.Reason.UnsafePath, message)
}

/**
 * Wraps a file-system [error] in a [GoogleFontsException], telling a full disk apart from other
 * errors so the message says what to do.
 */
internal fun diskError(context: String, error: IOException): GoogleFontsException {
    if (error is GoogleFontsException) return error
    val text = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.joinToString(" ")
    val full = "No space left" in text || "not enough space" in text.lowercase() || "disk full" in text.lowercase()
    return if (full) {
        GoogleFontsException(GoogleFontsException.Reason.DiskFull, "$context The disk is full. Free some space and try again.", error)
    } else {
        val detail = (error as? FileSystemException)?.reason ?: error.message ?: error.javaClass.simpleName
        GoogleFontsException(GoogleFontsException.Reason.Disk, "$context $detail", error)
    }
}
