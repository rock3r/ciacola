package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineWarningBanner
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.component.banner.BannerLinkActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * What just happened to one or more review comments.
 *
 * The statuses on a pin say where a comment *is*; a notice records what the last click *did*.
 * Only the kinds in [isShown] reach the screen: the rest are kept for the store's own record.
 */
enum class ReviewNoticeKind {
    /** Saved, waiting for an agent to pick it up. */
    Queued,

    /** Being pushed to a configured agent conversation right now. */
    Sending,

    /** The push succeeded; the agent now has it. */
    Delivered,

    /** A push was asked for but there was nothing to push to; the comment stayed waiting. */
    NothingToPushTo,

    /** A send or a save was attempted and failed. */
    Failed,

    /** A send was refused because an agent already has the comment. */
    AlreadyTaken,
}

/** A short-lived message shown over the stage after a review action. */
data class ReviewActivityNotice(
    val id: Long,
    val kind: ReviewNoticeKind,
    val title: String,
    val detail: String,
    /** How long before it fades on its own; `null` keeps it up until something replaces it. */
    val autoDismissMillis: Long?,
)

/** Long enough to read two lines without having to hunt for them. */
internal const val QUEUED_NOTICE_MILLIS = 6_000L

/** Something did not go the way the click asked for: give it time to be read. */
internal const val STICKY_NOTICE_MILLIS = 14_000L

/** Renders `#9`, `#9 and #10`, `#9, #10 and #11`. Only for notices that are never shown. */
internal fun formatCommentNumbers(numbers: List<Int>): String = when (numbers.size) {
    0 -> "the comment"
    1 -> "#${numbers.single()}"
    else -> numbers.dropLast(1).joinToString(", ") { "#$it" } + " and #${numbers.last()}"
}

private fun plural(numbers: List<Int>, one: String, many: String) =
    if (numbers.size == 1) one else many

/** `1 comment`, `2 comments`. */
internal fun commentCount(count: Int): String = if (count == 1) "1 comment" else "$count comments"

/** `1 comment needs attention`, `2 comments need attention`. */
internal fun commentsNeedAttention(count: Int): String =
    "${commentCount(count)} ${if (count == 1) "needs" else "need"} attention"

internal fun queuedNotice(numbers: List<Int>, agentConfigured: Boolean): Pair<String, String> {
    val subject = formatCommentNumbers(numbers)
    val title = "Queued ${plural(numbers, "comment", "comments")} $subject"
    val push = if (agentConfigured) " Or click Send to send ${itThem(numbers)} now." else ""
    return title to
        "A listening agent picks ${itThem(numbers)} up within seconds.$push"
}

internal fun sendingNotice(numbers: List<Int>): Pair<String, String> =
    "Sending ${formatCommentNumbers(numbers)} to the agent…" to
        "Pushing to the configured conversation."

private fun isAre(numbers: List<Int>) = if (numbers.size == 1) "is" else "are"

private fun itThem(numbers: List<Int>) = if (numbers.size == 1) "it" else "them"

private fun comments(numbers: List<Int>) = if (numbers.size == 1) "This comment" else "These comments"

/** Shown: plain words, no comment numbers, no protocol terms. */
internal fun alreadyWithAnAgentNotice(numbers: List<Int>): Pair<String, String> =
    "${comments(numbers)} ${isAre(numbers)} already with an agent" to
        "Sending again would give two agents the same slide. If that agent has stopped, " +
        "use Take Back from Agent on the pin."

/** Shown: plain words. [title] names the action that failed; the file name stays out. */
internal fun queueBusyNotice(title: String): Pair<String, String> =
    title to
        "Another program is using the review file. Nothing changed. Try again in a moment."

/** Shown: plain words. A disk error means nothing to the author, so it stays out. */
private const val REVIEW_FILE_NOT_SAVED =
    "The review file could not be saved. Nothing changed. Check that the disk has space and try again."

/** Shown: for a comment that is not on disk. The composer gets its text back. */
internal fun commentNotSavedNotice(): Pair<String, String> = "Could not save the comment" to REVIEW_FILE_NOT_SAVED

/** Shown: the deck has changed, but some comments still have their old step number or element id. */
internal fun stepsNotFollowedNotice(): Pair<String, String> =
    "Could not move the comments with their Build Step or element" to
        "The review file could not be saved. Studio tries again the next time a comment changes."

/** Shown: the applied comments are all still there. */
internal fun clearAppliedFailedNotice(): Pair<String, String> =
    "Could not clear applied comments" to REVIEW_FILE_NOT_SAVED

/** Shown: the comment is still in the list. */
internal fun discardFailedNotice(): Pair<String, String> = "Could not discard the comment" to REVIEW_FILE_NOT_SAVED

/** Shown: the comment is still in the discarded list, so Undo works again later. */
internal fun restoreFailedNotice(): Pair<String, String> = "Could not restore the comment" to REVIEW_FILE_NOT_SAVED

/** Shown: the agent still has the comment. */
internal fun takeBackFailedNotice(): Pair<String, String> =
    "Could not take the comment back from the agent" to REVIEW_FILE_NOT_SAVED

/** Shown: the connection works until Studio quits, but the next start reads the old one. */
internal fun agentConnectionNotSavedNotice(): Pair<String, String> =
    "Could not save the agent connection" to
        "Studio uses it until you quit. Check that the disk has space, then enter it again."

/** Shown: the comment keeps the status it had. */
internal fun markAppliedFailedNotice(): Pair<String, String> =
    "Could not mark the comment as applied" to REVIEW_FILE_NOT_SAVED

/** Shown: nothing was sent, because the comments could not be marked as sent first. */
internal fun sendNotStartedNotice(count: Int): Pair<String, String> =
    "Could not send ${if (count == 1) "the comment" else "the comments"} to the agent" to REVIEW_FILE_NOT_SAVED

/** Shown: the agent did not get the comments, and the file still says that it did. */
internal fun sendFailureNotSavedNotice(count: Int): Pair<String, String> {
    val one = count == 1
    return "Could not send ${if (one) "the comment" else "the comments"} to the agent" to
        "The review file could not be saved, so ${if (one) "the comment still looks" else "the comments still look"} " +
        "sent. Check that the disk has space, then send ${if (one) "it" else "them"} again."
}

/** Shown: as [sendFailureNotSavedNotice], while another program holds the review file. */
internal fun sendFailureBusyNotice(count: Int): Pair<String, String> {
    val one = count == 1
    return sendFailureNotSavedNotice(count).first to
        "Another program is using the review file, so ${if (one) "the comment still looks" else "the comments still look"} " +
        "sent. Send ${if (one) "it" else "them"} again in a moment."
}

internal fun deliveredNotice(numbers: List<Int>): Pair<String, String> =
    "The agent has ${formatCommentNumbers(numbers)}" to
        "The ${if (numbers.size == 1) "pin turns" else "pins turn"} green once the agent " +
        "reports ${itThem(numbers)} applied."

internal fun nothingToPushToNotice(numbers: List<Int>): Pair<String, String> =
    "${formatCommentNumbers(numbers)} ${isAre(numbers)} still queued" to
        "No push command is installed, so nothing was pushed. A listening agent picks " +
        "${itThem(numbers)} up from the queue instead."

/** Shown: the reason is the command's own message, which the author may need to act on. */
internal fun deliveryFailedNotice(numbers: List<Int>, reason: String): Pair<String, String> =
    "Could not send ${if (numbers.size == 1) "the comment" else "the comments"} to the agent" to
        reason.ifBlank { "The agent command failed." }

/**
 * Whether a notice of this kind is shown at all.
 *
 * What went right needs no message: the pin changes state and the App Bar agent status counts
 * the request. Only a click that did not do what it asked for gets a banner.
 */
internal val ReviewNoticeKind.isShown: Boolean
    get() = this == ReviewNoticeKind.Failed || this == ReviewNoticeKind.AlreadyTaken

/**
 * A Jewel inline banner docked along the top of the stage, for a review action that did not
 * work. Success and progress are shown in place instead (the pin, and the agent status).
 */
@Composable
internal fun BoxScope.ReviewActivityNoticeBar(
    notice: ReviewActivityNotice,
    onDismiss: () -> Unit,
    onOpenReviewPanel: () -> Unit,
) {
    if (!notice.kind.isShown) return

    LaunchedEffect(notice.id) {
        val millis = notice.autoDismissMillis ?: return@LaunchedEffect
        delay(millis)
        onDismiss()
    }

    val modifier = Modifier
        .align(Alignment.TopCenter)
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 8.dp)
        .widthIn(max = 720.dp)
        .testTag("ciacola-review-notice")
    // Jewel 0.42 remembers banner actions from the first composition only, so they read the latest callbacks.
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestOnOpenReviewPanel by rememberUpdatedState(onOpenReviewPanel)
    val links: BannerLinkActionScope.() -> Unit = { action("Open Review Panel") { latestOnOpenReviewPanel() } }
    val icons: BannerIconActionScope.() -> Unit = {
        iconAction(AllIconsKeys.General.Close, contentDescription = "Dismiss", tooltipText = "Dismiss") { latestOnDismiss() }
    }
    // A new notice is a new banner, even with the same text.
    key(notice.id) {
        if (notice.kind == ReviewNoticeKind.Failed) {
            InlineErrorBanner(
                text = notice.detail,
                title = notice.title,
                modifier = modifier,
                linkActions = links,
                iconActions = icons,
            )
        } else {
            InlineWarningBanner(
                text = notice.detail,
                title = notice.title,
                modifier = modifier,
                linkActions = links,
                iconActions = icons,
            )
        }
    }
}

/**
 * Whether [bin] names something executable: a path that is executable, or a bare name on [path].
 *
 * A relative command resolves against [baseDir], not the process's working directory, because
 * that is what the push itself does — it sets `ProcessBuilder.directory(workspaceRoot)`. Checking
 * the two against different roots hides Send for a `./tools/agentapi` that would have run, or
 * offers it for one that would not.
 *
 * Windows is not an afterthought here: the deck ships an MSI, and this runs while the store is
 * being constructed, so a `PATH` this cannot parse would stop the deck opening. Hence both
 * separators, quoted entries, `PATHEXT`, and no path parse that can escape as an exception.
 */
internal fun isExecutableAvailable(
    bin: String,
    path: String?,
    baseDir: java.nio.file.Path? = null,
    pathExt: String? = System.getenv("PATHEXT"),
    // Injectable so Windows behaviour can be tested from a POSIX host, where this is ":" and
    // every quoted "C:\..." entry would otherwise split down the middle.
    pathSeparator: Char = java.io.File.pathSeparatorChar,
    isExecutable: (java.nio.file.Path) -> Boolean = {
        java.nio.file.Files.isExecutable(it) && !java.nio.file.Files.isDirectory(it)
    },
): Boolean {
    val trimmed = bin.trim().removeSurrounding("\"")
    if (trimmed.isEmpty()) return false

    // Only the extensions the push itself can launch count. Windows CreateProcess appends .exe
    // to a bare name and nothing else: a .cmd or .bat shim on PATH is found by a PATHEXT search
    // but ProcessBuilder cannot start it, so counting those would offer Send for a command every
    // push would then fail to run. On POSIX there is no PATHEXT, so this adds nothing.
    val exeSuffixes = pathExt.orEmpty()
        .split(pathSeparator)
        .map { it.trim() }
        .filter { it.equals(".exe", ignoreCase = true) }
    // Trying the name as given is right on POSIX and wrong on Windows. npm installs an
    // extensionless shell script beside its .cmd shim, and Files.isExecutable says yes to any
    // ordinary file there, so the bare name matches something CreateProcess cannot start.
    val onWindows = pathSeparator == ';' || pathExt != null
    val asGiven = if (onWindows && !trimmed.endsWith(".exe", ignoreCase = true)) {
        emptyList()
    } else {
        listOf("")
    }
    val suffixes = asGiven + exeSuffixes

    fun candidate(parent: String?, name: String): java.nio.file.Path? = runCatching {
        val raw = if (parent == null) {
            java.nio.file.Path.of(name)
        } else {
            java.nio.file.Path.of(parent.trim().removeSurrounding("\""), name)
        }
        if (raw.isAbsolute || baseDir == null) raw.normalize() else baseDir.resolve(raw).normalize()
    }.getOrNull()

    if (trimmed.contains('/') || trimmed.contains('\\')) {
        return suffixes.any { suffix ->
            candidate(null, trimmed + suffix)?.let(isExecutable) == true
        }
    }
    return path.orEmpty()
        .split(pathSeparator)
        .filter { it.isNotBlank() }
        .any { entry ->
            suffixes.any { suffix -> candidate(entry, trimmed + suffix)?.let(isExecutable) == true }
        }
}

/**
 * Whether [bin] names a file that exists at all, executable or not.
 *
 * Separate from [isExecutableAvailable] on purpose: a command that is there but has lost its
 * execute bit fails to launch exactly like a missing one, and the author needs to be told which
 * of the two it was.
 */
internal fun commandExistsAnywhere(
    bin: String,
    path: String?,
    baseDir: java.nio.file.Path? = null,
    pathExt: String? = System.getenv("PATHEXT"),
): Boolean = isExecutableAvailable(
    bin = bin,
    path = path,
    baseDir = baseDir,
    pathExt = pathExt,
    // A directory named like the command is not the command: without this, a "tools/agentapi/"
    // folder on PATH would be reported as a present-but-unrunnable binary.
    isExecutable = { java.nio.file.Files.exists(it) && !java.nio.file.Files.isDirectory(it) },
)
