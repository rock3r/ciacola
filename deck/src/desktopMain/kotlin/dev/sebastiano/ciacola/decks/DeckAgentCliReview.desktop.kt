package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.easel.resolveStoryboardWorkspaceRoot
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.reviewsDir
import dev.sebastiano.ciacola.declaredDeckId
import dev.sebastiano.ciacola.document.StudioSessionState
import dev.sebastiano.ciacola.forExternalFile
import dev.sebastiano.ciacola.isSameFile
import dev.sebastiano.ciacola.resolveDeckFilePath
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.studio.deckFileStem
import dev.sebastiano.ciacola.studio.reviewDirForDeckFile
import dev.sebastiano.ciacola.studio.studioSessionStore
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Accepts the subset of statuses an agent may set on a comment it has acted on. */
internal fun parseReviewStatus(raw: String): ReviewCommentStatus =
    when (raw.trim().lowercase()) {
        "applied" -> ReviewCommentStatus.Applied
        "failed" -> ReviewCommentStatus.Failed
        "queued" -> ReviewCommentStatus.Queued
        else -> error("Invalid --review-status '$raw' (expected applied, failed or queued)")
    }

/** Accepts `30m`, `45s`, `2h`, `100ms` or bare milliseconds, as `cav review wait --timeout` does. */
internal fun parseReviewTimeout(raw: String): Long {
    require(raw.isNotEmpty()) { "Empty --timeout value" }
    // "ms" first: tested on the last character alone, 100ms leaves "100m", which parses as
    // nothing at all even though the usage text and the docs both offer it.
    val (numberPart, multiplier) = when {
        raw.endsWith("ms", ignoreCase = true) -> raw.dropLast(2) to 1L
        raw.last() in "sS" -> raw.dropLast(1) to 1_000L
        raw.last() in "mM" -> raw.dropLast(1) to 60_000L
        raw.last() in "hH" -> raw.dropLast(1) to 3_600_000L
        else -> raw to 1L
    }
    val value = numberPart.trim().toLongOrNull()
        ?: error("Invalid --timeout value '$raw' (expected e.g. 30m, 45s, 2h, 100ms or milliseconds)")
    require(value > 0) { "--timeout must be positive, got '$raw'" }
    // A deadline is now + this, so an overflowed product lands in the past and the wait returns
    // at once — the opposite of what an absurdly large timeout asked for.
    require(value <= Long.MAX_VALUE / multiplier) { "--timeout is too large: '$raw'" }
    return value * multiplier
}

/**
 * The deck id behind a `--deck` argument, which the usage text allows to be an id or a path.
 *
 * The app names a review folder after the id, so a path used as an id yields a directory no running
 * deck ever writes to: the agent then waits on an empty queue for ever and nobody is told why.
 */
internal fun reviewDeckIdFor(deckArg: String): String {
    val trimmed = deckArg.trim()
    // The other commands also find a deck by its file's stem, and the app names the queue after the
    // id inside that file, so a stem must become that id here too.
    if (!looksLikeAPath(trimmed)) return DeckCatalog.byIdOrNull(trimmed)?.id ?: trimmed
    val file = Path.of(trimmed).toAbsolutePath().normalize()
    // The id the app writes its queue under is the one declared inside the file, which need not
    // match the file's name: DeckEntry.forExternalFile reads conference-keynote.deck.json as
    // "conf-2026". The stem is only the fallback for a file we cannot read.
    val fromFile = runCatching { DeckEntry.forExternalFile(file).id }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
    return fromFile
        ?: file.fileName?.toString()?.let { deckFileStem(it) ?: it }?.takeIf { it.isNotEmpty() }
        ?: error("Cannot work out a deck id from --deck='$deckArg'")
}

private fun looksLikeAPath(deckArg: String): Boolean =
    deckFileStem(deckArg) != null || deckArg.endsWith(".json", ignoreCase = true) || deckArg.contains('/') || deckArg.contains('\\')

/**
 * The review folder of the deck [deckArg], the same one that Studio uses for that file (see
 * [reviewDirForDeckFile]).
 *
 * [storyboardDirArg] is the folder of all review folders, not the directory holding `*.deck.json` files —
 * those are two different things and `--dir` means the latter. With [createFolder] false, the
 * command leaves no folder behind for a deck without comments.
 */
internal fun reviewDirFor(storyboardDirArg: String?, deckArg: String, createFolder: Boolean = false): Path {
    val root = storyboardRootFor(storyboardDirArg)
    val session = studioSessionStore(root).load()
    val (id, file) = reviewDeckFor(deckArg.trim(), session)
    return reviewDirForDeckFile(root, id, file, createFolder)
}

/** The id and the file of [deckArg]. The file is null for a deck that has none, or when nothing says where it is. */
private fun reviewDeckFor(deckArg: String, session: StudioSessionState): Pair<String, Path?> {
    val openFile = session.openDeckFile()
    if (looksLikeAPath(deckArg)) {
        val file = Path.of(deckArg).toAbsolutePath().normalize()
        // Studio opens a file that gives no id, for example a damaged one, under the id it remembers.
        val rememberedId = session.activeDeckId.takeIf { openFile != null && isSameFile(openFile, file) }
        return (declaredDeckId(file) ?: rememberedId ?: reviewDeckIdFor(deckArg)) to file
    }
    // An id means the deck in the decks folder, as in the other commands, and only then the file that
    // Studio has open from somewhere else.
    val listed = DeckCatalog.byIdOrNull(deckArg)
    if (listed == null) return deckArg to openFile?.takeIf { session.hasOpen(deckArg) }
    val source = resolveDeckSource(listed, resolveDefaultDecksDirectory()?.toString())
    val file = resolveDeckFilePath(source, resolveStoryboardWorkspaceRoot())?.let { Path.of(it) }
    val isOtherFileOpen = openFile != null && session.activeDeckId == listed.id && Files.isRegularFile(openFile) &&
        (file == null || !isSameFile(file, openFile))
    if (isOtherFileOpen) {
        System.err.println(
            "Note: '$deckArg' is the deck in the decks folder. The deck that Studio opened last has the same id. " +
                "For its comments, use --deck=$openFile",
        )
    }
    return listed.id to file
}

private fun StudioSessionState.openDeckFile(): Path? =
    activeDeckFile?.takeIf { it.isNotBlank() }?.let { runCatching { Path.of(it) }.getOrNull() }

/** Whether Studio opened the deck [deckId] last. The session keeps the id from the open, and the file can have a new one. */
private fun StudioSessionState.hasOpen(deckId: String): Boolean =
    activeDeckId == deckId || openDeckFile()?.let { declaredDeckId(it) } == deckId

private fun storyboardRootFor(storyboardDirArg: String?): Path =
    storyboardDirArg?.takeIf { it.isNotEmpty() }
        ?.let { Path.of(it).toAbsolutePath().normalize() }
        ?: CiacolaAppPaths.current().reviewsDir

/**
 * Why no deck can ever queue a comment for [deckArg], or `null` when one can. A deck without comments
 * has no queue file yet, so it counts when it is in the decks folder, when [deckArg] is its file, or
 * when Studio has it open, which can be a file from anywhere.
 */
private fun missingDeckError(storyboardDirArg: String?, deckArg: String, reviewDir: Path): String? {
    if (Files.exists(reviewDir.resolve(DeckReviewCli.COMMENTS_FILE_NAME))) return null
    if (studioSessionStore(storyboardRootFor(storyboardDirArg)).load().hasOpen(reviewDeckIdFor(deckArg))) return null
    return runCatching { DeckAgentCli.locateDeck(deckArg.trim(), dirArg = null) }.exceptionOrNull()?.message
}

/**
 * Turns an unreadable queue into the dedicated exit code and one sentence naming the file, or a JSON
 * object on stdout when the command was asked for JSON.
 *
 * Lives here rather than in `DeckAgentCli` only because that file is within a few lines of the
 * repository's god-file limit.
 */
private fun guardQueue(jsonOutput: Boolean = false, block: () -> Int): Int =
    try {
        block()
    } catch (e: ReviewQueueFile.Unreadable) {
        if (jsonOutput) printJsonError(e.message) else System.err.println(e.message)
        DeckReviewCli.EXIT_UNREADABLE
    }

private fun printJsonError(message: String?) {
    val report = buildJsonObject {
        put("ok", false)
        put("error", message)
    }
    println(DeckAgentCli.prettyJson.encodeToString(report))
}

/** Says why there is no deck [deckArg] and returns true, or returns false when there is one. */
private fun reportMissingDeck(storyboardDirArg: String?, deckArg: String, reviewDir: Path, jsonOutput: Boolean = false): Boolean {
    val problem = missingDeckError(storyboardDirArg, deckArg, reviewDir) ?: return false
    val hint = "For a deck outside the decks folder, give its file: --deck=<file.deck.json>"
    if (jsonOutput) printJsonError("$problem\n$hint") else System.err.println("Error: $problem\n$hint")
    return true
}

internal fun runReviewWaitMode(storyboardDirArg: String?, deckId: String, timeoutMillis: Long): Int {
    // The folder must be claimed before the wait: a copy that is opened later must not move the queue.
    val dir = reviewDirFor(storyboardDirArg, deckId, createFolder = true)
    if (reportMissingDeck(storyboardDirArg, deckId, dir)) return 1
    return guardQueue {
        DeckReviewCli.runWait(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = timeoutMillis,
            heartbeatFile = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME),
        )
    }
}

internal fun runReviewResolveMode(
    storyboardDirArg: String?,
    deckId: String,
    commentId: String,
    resolution: String,
    status: ReviewCommentStatus,
): Int {
    val dir = reviewDirFor(storyboardDirArg, deckId)
    if (reportMissingDeck(storyboardDirArg, deckId, dir)) return 1
    return guardQueue {
        DeckReviewCli.runResolve(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            commentId = commentId,
            resolution = resolution,
            status = status,
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            heartbeatFile = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME),
        )
    }
}

internal fun runReviewExportMode(
    storyboardDirArg: String?,
    deckId: String,
    includeTaken: Boolean,
    jsonOutput: Boolean,
): Int {
    val dir = reviewDirFor(storyboardDirArg, deckId)
    if (reportMissingDeck(storyboardDirArg, deckId, dir, jsonOutput)) return 1
    return guardQueue(jsonOutput) {
        DeckReviewCli.runExport(
            commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME),
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            includeTaken = includeTaken,
            jsonOutput = jsonOutput,
            heartbeatFile = dir.resolve(DeckReviewCli.HEARTBEAT_FILE_NAME),
        )
    }
}

internal fun runReviewClearAppliedMode(storyboardDirArg: String?, deckId: String): Int {
    val dir = reviewDirFor(storyboardDirArg, deckId)
    if (reportMissingDeck(storyboardDirArg, deckId, dir)) return 1
    return guardQueue { DeckReviewCli.runClearApplied(dir) }
}
