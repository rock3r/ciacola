package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.core.diskErrorReason
import dev.sebastiano.ciacola.document.CLOSE_RECOVERY_LABEL
import dev.sebastiano.ciacola.document.CiacolaDocumentException
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictInfo
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.QuarantineKind
import dev.sebastiano.ciacola.document.WriteFailure
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Path

// Saving and recovery write their problems for the log and for developers. This file is the one place
// that turns them into words for the author. The exact technical text never goes on screen.

/** Words that only make sense to somebody who knows how Studio writes files. */
private val TechnicalWords = Regex(
    "quarantin|exchange|baseline|hash|journal|\\bsync|errno|rename(x|at)|persist|flush|staging|displaced|classpath|\\w+(Exception|Error)\\b",
    RegexOption.IGNORE_CASE,
)

/** [message] when it is written for the author already, or `null` when it is technical. */
private fun plainOrNull(message: String?): String? =
    message?.trim()?.takeIf { it.isNotEmpty() && !TechnicalWords.containsMatchIn(it) }?.let { if (it.last() in ".!?") it else "$it." }

private fun isDiskFull(message: String): Boolean =
    listOf("no space left", "not enough space", "disk full").any { it in message.lowercase() }

/** What the operating system said, for the messages that carry it, or `null` when they do not say. */
private fun diskCauseOrNull(message: String): String? {
    val text = message.lowercase()
    return when {
        isDiskFull(message) -> diskErrorReason(IOException(message))
        "permission denied" in text || "operation not permitted" in text || "read-only file system" in text ||
            "accessdenied" in text -> diskErrorReason(AccessDeniedException(null))
        else -> null
    }
}

private fun isUnsupportedDisk(message: String): Boolean =
    "unsupported on filesystem" in message || "exchange probe failed" in message || "symbol unavailable" in message

/** The reason on a system that is not macOS, Windows or Linux. No other disk can help there. */
private fun isUnsupportedSystem(message: String): Boolean = "exchange is not supported on OS" in message

/**
 * Why Studio could not save, and what to do when only the author can fix it. One or two plain sentences,
 * to show after "Studio could not save the deck file."; `null` when there is nothing useful to add.
 */
fun saveFailureReason(failure: WriteFailure): String? {
    val message = failure.message
    return when {
        failure is WriteFailure.FileMissing -> message
        // Studio saves again by itself, so this does not ask for another try as [diskErrorReason] does.
        isDiskFull(message) -> "The disk is full. Free some space."
        failure is WriteFailure.AfterExchange -> diskCauseOrNull(message)
        diskCauseOrNull(message) != null -> diskCauseOrNull(message)
        message.startsWith("Another Studio has") -> "Another Studio has this deck open. Close the deck there."
        message.startsWith("Cannot save unsaved edits while read-only") -> "The deck is open read-only."
        message.startsWith("Refused to persist") -> "The deck has errors, and Studio could not open it again after saving it. Fix the errors to save the deck."
        message.startsWith("Could not create the sync folder") -> "Studio could not create a folder next to the deck file."
        message.startsWith("Could not create the deck file") -> "Studio could not create the file."
        message.startsWith("Failed to read target") -> "Studio could not read the deck file."
        message.startsWith("Failed preparing save files") -> "Studio could not write its temporary files next to the deck file."
        else -> plainOrNull(message)
    }
}

/** What happened to a save, in full: for a dialog, where no other text says it. */
fun saveFailureText(failure: WriteFailure): String = when (failure) {
    is WriteFailure.AfterExchange ->
        if (failure.isFileMissing) SyncBannerLabels.UNFINISHED_SAVE_TEXT else SyncBannerLabels.CLEANUP_FAILED_TEXT
    is WriteFailure.FileMissing -> failure.message
    is WriteFailure.BeforeExchange -> withReason(SyncBannerLabels.WRITE_FAILED_TEXT, saveFailureReason(failure))
}

/**
 * The line of the banner for a failed save: what failed, why, and whether Studio tries again by itself. The banner
 * goes away when a save works, so it asks for something only when Studio cannot go on without the author.
 */
internal fun failedSaveBannerText(failure: WriteFailure): String = when (failure) {
    is WriteFailure.BeforeExchange -> {
        val text = withReason(SyncBannerLabels.WRITE_FAILED_TEXT, saveFailureReason(failure))
        val attempts = if (failure.waitsForChange) "" else " ${SyncBannerLabels.KEEPS_TRYING_TEXT}"
        "$text$attempts ${SyncBannerLabels.EDITS_IN_STUDIO_TEXT}"
    }
    is WriteFailure.AfterExchange -> if (failure.isFileMissing) {
        SyncBannerLabels.UNFINISHED_SAVE_TEXT
    } else {
        "${withReason(SyncBannerLabels.CLEANUP_FAILED_TEXT, saveFailureReason(failure))} ${SyncBannerLabels.KEEPS_TRYING_TEXT}"
    }
    is WriteFailure.FileMissing ->
        if (failure.folderMissing) SyncBannerLabels.FOLDER_MISSING_TEXT else SyncBannerLabels.FILE_MISSING_TEXT
}

/** What happened to the deck file in a conflict. */
fun conflictText(info: ConflictInfo): String = when {
    // A document that Studio could not read again after a change: its text says why.
    info.reason.startsWith("Studio ") -> plainOrNull(info.reason) ?: conflictTextOf(info.kind)
    else -> conflictTextOf(info.kind)
}

private fun conflictTextOf(kind: ConflictKind): String = when (kind) {
    ConflictKind.Unwritten -> SyncBannerLabels.CONFLICT_UNWRITTEN_TEXT
    ConflictKind.Overwrote -> SyncBannerLabels.CONFLICT_OVERWROTE_TEXT
}

/** The title of the dialog that holds the close of a deck. After some of these problems, the edits are in the file already. */
fun heldCloseTitle(result: CloseFlushResult): String = when {
    result is CloseFlushResult.HeldWriteFailed && result.failure is WriteFailure.AfterExchange -> "The last save didn\u2019t finish"
    result is CloseFlushResult.HeldConflict && result.conflict.kind == ConflictKind.Overwrote -> "You haven\u2019t chosen a version yet"
    else -> "Unsaved changes couldn\u2019t be saved"
}

/** Why Studio holds the close of a deck, or `null` when everything is saved. It names no slide content. */
fun heldCloseText(result: CloseFlushResult): String? = when (result) {
    CloseFlushResult.Clean -> null
    is CloseFlushResult.HeldConflict -> when (result.conflict.kind) {
        ConflictKind.Unwritten ->
            "The deck file changed on disk while Studio had unsaved edits, so Studio did not overwrite it."
        ConflictKind.Overwrote -> SyncBannerLabels.CONFLICT_OVERWROTE_TEXT
    }
    is CloseFlushResult.HeldWriteFailed -> saveFailureText(result.failure)
    is CloseFlushResult.HeldExternalInvalid -> {
        val count = result.errors.size
        val errors = if (count == 1) "1 error" else "$count errors"
        "The deck file on disk has $errors, so Studio did not overwrite it."
    }
}

/** Why the deck is open read-only. */
fun readOnlyReasonText(reason: String): String = when {
    reason.startsWith("Another Studio instance") -> "Another Studio has this deck open, so this one does not save changes."
    reason.startsWith("Opened from packaged") -> "This deck comes with Ciacola, so Studio cannot save changes to it."
    reason.startsWith("Read-only file:") -> "Studio may not write to this deck file, so it does not save changes."
    isNewerFormatMessage(reason) -> "$NEWER_FORMAT_TITLE, so Studio does not save changes."
    isUnsupportedSystem(reason) -> "Studio cannot edit decks on this system. Open the deck on macOS, Windows or Linux to edit it."
    isUnsupportedDisk(reason) -> "Studio cannot save safely on this disk. Copy the deck to another disk to edit it."
    else -> plainOrNull(reason) ?: SyncBannerLabels.READ_ONLY_TEXT
}

/** Title for a deck that this Studio is too old for. */
const val NEWER_FORMAT_TITLE = "This deck needs a newer version of Ciacola"

private fun isNewerFormatMessage(message: String): Boolean = "is newer than supported version" in message

/** The text under [NEWER_FORMAT_TITLE]. */
fun newerFormatDetail(message: String): String =
    if (isNewerFormatMessage(message)) "Studio did not change the file." else plainOrNull(message) ?: "Studio did not change the file."

/** Why an action of the author on the deck file failed. */
fun fileActionFailureReason(error: Throwable): String {
    val message = error.message.orEmpty()
    return when {
        error is CiacolaDocumentException -> error.message
        message.startsWith("No active conflict") || message.startsWith("There is no conflict") || message.startsWith("Not in ExternalInvalid") ->
            "The problem with the deck file is already gone."
        message.startsWith("Target file is not a valid deck") -> "The deck file on disk has errors."
        message.startsWith("Quarantined") -> "The other version of the deck has errors."
        error is FileSystemException -> diskErrorReason(error)
        else -> diskCauseOrNull(message) ?: plainOrNull(message)
            ?: if (error is IOException) diskErrorReason(error) else "Studio met an unexpected problem."
    }
}

/** What a file is that Studio keeps next to the deck. */
internal fun keptVersionName(kind: QuarantineKind): String = when (kind) {
    QuarantineKind.Base -> "Older version"
    QuarantineKind.Theirs -> "Version from another app"
    QuarantineKind.Mine -> "Studio’s version"
    QuarantineKind.Unknown -> "Unknown version"
}

/** `<time>-<why Studio made it>-<8 hex digits>`, and the extension. */
private val RecoveryCopyFileName = Regex("""\d+-(.+)-[0-9a-f]{8}\..+""")

/** What the recovery [copy] is, from the reason in its file name. A file that Studio did not name keeps its own name. */
internal fun recoveryCopyName(copy: Path): String {
    val fileName = copy.fileName.toString()
    return when (RecoveryCopyFileName.matchEntire(fileName)?.groupValues?.get(1)) {
        CLOSE_RECOVERY_LABEL -> "Unsaved edits from when the deck closed"
        "mine-before-take-theirs", "replaced" -> "Studio’s version"
        "theirs-before-keep-mine" -> "Version from another app"
        "external-invalid" -> "Version with errors"
        else -> fileName
    }
}

internal fun withReason(text: String, reason: String?): String = if (reason == null) text else "$text $reason"
