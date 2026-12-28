package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.documentOfWorkingFile
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.Surface

enum class ConversationIdSource {
    None,
    Config,
    Environment,
}

data class ResolvedConversationId(
    val id: String,
    val source: ConversationIdSource,
    val sourceName: String = "",
) {
    val isConfigured: Boolean get() = id.isNotBlank()
    val isAutoDetected: Boolean get() = source == ConversationIdSource.Environment && id.isNotBlank()
}

internal val CONVERSATION_ID_ENV_VARS = listOf(
    "CIACOLA_CONVERSATION_ID",
    "AGENT_CONVERSATION_ID",
    "ANTIGRAVITY_CONVERSATION_ID",
    "CONVERSATION_ID",
)

/**
 * Pushes [items] to the agent and records the outcome.
 *
 * Not cancellable: the caller is a click in the review UI, and its scope ends when the author
 * switches deck. The comments already say "sent" on disk, so a push that then fails must still be
 * recorded, or they look sent for ever.
 */
internal suspend fun ReviewCommentStore.dispatchItemsToAgent(
    items: List<SlideReviewComment>,
): List<SlideReviewComment> = withContext(NonCancellable + Dispatchers.IO) {
    val convId = effectiveConversationId()
    if (convId.isBlank()) {
        ReviewQueueLog.sendSkippedNoConversation(items.map { it.id })
        postNotice(
            kind = ReviewNoticeKind.NothingToPushTo,
            text = queuedNotice(numbers = displayNumbersOf(items), agentConfigured = false),
            autoDismissMillis = STICKY_NOTICE_MILLIS,
        )
        return@withContext markDeliveryFailure(
            items = items,
            fallbackStatus = ReviewCommentStatus.Queued,
            reason = "No agent connection. " +
                StudioKeymap.Default.labelWithShortcut("Open the Review panel", StudioActions.ReviewPanel) +
                ", paste the agent's conversation ID under Agent connection, then click Send now.",
        )
    }

    val bin = effectiveAgentApiBin()
    // Retry Send stays live while a comment is Applying, so a second push can start on top of
    // the first. Reserving has to be one step, or two dispatches both see the id unreserved;
    // and the message has to be built from what this dispatch actually owns, not from what it
    // was asked for, or the push describes comments another one is already sending.
    val mine = synchronized(deliveryLock) {
        val free = items.filterNot { it.id in deliveringIds }
        if (free.isNotEmpty()) {
            Snapshot.withMutableSnapshot {
                deliveringIds.addAll(free.map { it.id })
            }
            storesWithSends.add(this@dispatchItemsToAgent)
        }
        free
    }
    if (mine.isEmpty()) return@withContext items
    // Every notice from here on describes what this dispatch actually owns: another one may
    // already be sending the rest, and naming those would report its progress as ours.
    val numbers = displayNumbersOf(mine)
    val message = formatAgentMessage(mine)
    postNotice(
        kind = ReviewNoticeKind.Sending,
        text = sendingNotice(numbers),
        autoDismissMillis = null,
    )
    val sentIds = mine.map { it.id }
    ReviewQueueLog.sending(sentIds)
    val sendStartNanos = System.nanoTime()
    val result = runCatching {
        val pb = ProcessBuilder(
            bin,
            "send-message",
            "--title=Ciacola Slide Review",
            convId,
            message,
        )
        pb.environment().remove("ANTIGRAVITY_SOURCE_METADATA")
        pb.directory(workspaceRoot.toFile())
        val proc = pb.start()
        val finished = proc.waitFor(15, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            error("Timed out invoking agentapi after 15s")
        }
        val stderr = proc.errorStream.bufferedReader().readText().trim()
        val stdout = proc.inputStream.bufferedReader().readText().trim()
        if (proc.exitValue() != 0) {
            error("agentapi exited with ${proc.exitValue()}: ${stderr.ifBlank { stdout }}")
        }
    }

    synchronized(deliveryLock) {
        val mineIds = mine.map { it.id }.toSet()
        Snapshot.withMutableSnapshot {
            deliveringIds.removeAll(mineIds)
        }
        if (deliveringIds.isEmpty()) storesWithSends.remove(this@dispatchItemsToAgent)
    }

    if (result.isFailure) {
        val cause = result.exceptionOrNull()
        val err = cause?.message ?: "Unknown agentapi error"
        // Having no agent binary on PATH is not a delivery failure. There is simply nothing
        // listening to push to, and the comment is perfectly well served by staying queued for
        // an agent that polls (`:deck:reviewWait`). Reporting it in red trains the author to
        // ignore the one signal that should mean something went wrong.
        // Ask the filesystem rather than the exception text: ProcessBuilder says "Cannot run
        // program" for a command that is present but not executable, or whose interpreter is
        // missing, and reporting those as "nothing installed" hides a fault the author can fix.
        // Absent is the only case that means "nothing to push to"; present-but-unrunnable
        // keeps its diagnostic, because that one the author can act on.
        withContext(ioDispatcher) {
            refreshPushAvailabilityInternal()
        }
        val noAgentInstalled = isAgentBinaryMissing(cause) &&
            !commandExistsAnywhere(
                bin = effectiveAgentApiBin(),
                path = envProvider("PATH"),
                baseDir = workspaceRoot,
                pathExt = envProvider("PATHEXT"),
            )
        ReviewQueueLog.sendFailed(sentIds, CiacolaLoggers.elapsedMs(sendStartNanos), cause, noAgentInstalled)
        postNotice(
            kind = if (noAgentInstalled) ReviewNoticeKind.NothingToPushTo else ReviewNoticeKind.Failed,
            text = if (noAgentInstalled) {
                nothingToPushToNotice(numbers)
            } else {
                deliveryFailedNotice(numbers, err.take(300))
            },
            autoDismissMillis = STICKY_NOTICE_MILLIS,
        )
        markDeliveryFailure(
            // Only what this dispatch reserved: another dispatch may own the rest, and
            // marking its comments failed would offer them to a waiter mid-flight.
            items = mine,
            fallbackStatus = if (noAgentInstalled) ReviewCommentStatus.Queued else ReviewCommentStatus.Failed,
            reason = if (noAgentInstalled) "" else err.take(300),
        )
    } else {
        ReviewQueueLog.sent(sentIds, CiacolaLoggers.elapsedMs(sendStartNanos))
        // The agent's conversation just accepted these requests, which is the freshest sign of
        // life there is. Only a wait or a resolve used to record one, so an agent that got its
        // requests this way read as "not listening" while it was working on them.
        ReviewAgentHeartbeat.touch(agentHeartbeatFile, Instant.now())
        postNotice(
            kind = ReviewNoticeKind.Delivered,
            text = deliveredNotice(numbers),
            autoDismissMillis = QUEUED_NOTICE_MILLIS,
        )
        items
    }
}

/** Stores with a send that has not ended. A deck switch closes a store, but its send goes on. */
private val storesWithSends = ConcurrentHashMap.newKeySet<ReviewCommentStore>()

private fun closedStoresWithSends(): List<ReviewCommentStore> = snapshotOf(storesWithSends).filter { it.closed.get() }

/** Waits for the sends of the decks that were open before. Call it with a timeout, before the app exits. */
suspend fun awaitSendsOfClosedStores() {
    closedStoresWithSends().forEach { it.awaitIdle() }
}

/**
 * Marks the comments whose send has not ended as failed, also those of the decks that were open
 * before. Call it only when the app is about to exit: nobody records the result of the send after
 * that, and the comments would look sent for ever.
 */
suspend fun ReviewCommentStore.markUnfinishedSends() {
    (closedStoresWithSends() + this).distinct().forEach { it.markOwnUnfinishedSends() }
}

private suspend fun ReviewCommentStore.markOwnUnfinishedSends() {
    withContext(NonCancellable + Dispatchers.IO) {
        val ids = deliveringIds.toSet()
        if (ids.isEmpty()) return@withContext
        try {
            ReviewQueueFile.withLock(storyboardDir, EXIT_LOCK_WAIT) {
                synchronized(this@markOwnUnfinishedSends) {
                    reloadFromDiskInternal()
                    persistCommentsInternal(
                        updated = comments.map { existing ->
                            if (existing.id in ids && existing.status == ReviewCommentStatus.Applying) {
                                existing.copy(status = ReviewCommentStatus.Failed, deliveryError = SEND_INTERRUPTED)
                            } else {
                                existing
                            }
                        },
                        failureNotice = sendFailureNotSavedNotice(ids.size),
                    )
                }
            }
        } catch (e: IOException) {
            ReviewQueueLog.queueActionFailed(e)
        }
    }
}

/** Shorter than for a click: the app is closing and the author waits for it. */
private val EXIT_LOCK_WAIT: Duration = Duration.ofSeconds(1)

private const val SEND_INTERRUPTED =
    "Studio closed before the agent confirmed this comment. If nothing changes on the slide, send it again."

internal suspend fun ReviewCommentStore.markDeliveryFailure(
    items: List<SlideReviewComment>,
    fallbackStatus: ReviewCommentStatus,
    reason: String,
): List<SlideReviewComment> = inQueueTransactionOrNotify(
    failureNotice = sendFailureNotSavedNotice(items.size),
    busyNotice = sendFailureBusyNotice(items.size),
) {
    val ids = items.map { it.id }.toSet()
    val before = comments.toList()
    // The transaction has already synced `comments` from disk, so this reads the live status.
    // A push can time out after 15 seconds, by which time the agent may already have written
    // Applied through review-resolve; transitioning on a stale copy would merge that
    // verdict away. Only a comment still being pushed is a delivery failure.
    fun failed(existing: SlideReviewComment): SlideReviewComment =
        if (existing.id in ids && existing.status == ReviewCommentStatus.Applying) {
            existing.copy(status = fallbackStatus, deliveryError = reason)
        } else {
            existing
        }
    val updated = before.map(::failed)
    // A comment discarded during the push failed too: Undo must not bring it back as "Applying".
    synchronized(trashLock) {
        for (i in trashedComments.indices) trashedComments[i] = failed(trashedComments[i])
    }
    // When the write fails, the comments stay "Applying" in the file and in the list. The notice
    // replaces the one about the push, because it is the one that tells the author what to do.
    val saved = updated == before ||
        persistCommentsInternal(updated, failureNotice = sendFailureNotSavedNotice(items.size))
    (if (saved) updated else before).filter { it.id in ids }
} ?: items

internal fun ReviewCommentStore.warmAgentMessagePathCacheInternal(items: List<SlideReviewComment>) {
    val absWorkspace = workspaceRoot.toAbsolutePath()
    val candidates = buildSet {
        defaultDeckFilePath?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
        for (item in items) {
            item.deckFilePath?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
        }
    }
    for (pathText in candidates) {
        val candidate = runCatching { Path.of(pathText) }.getOrNull() ?: continue
        val resolved = (if (candidate.isAbsolute) candidate else absWorkspace.resolve(candidate)).normalize()
        existingDeckFileCache[resolved] = Files.isRegularFile(resolved)
    }
}

/** The first of [paths] that names an existing file. */
private fun ReviewCommentStore.firstExistingDeckFile(vararg paths: String?): String? {
    val absWorkspace = workspaceRoot.toAbsolutePath()
    return paths.firstNotNullOfOrNull { path ->
        path?.trim()?.takeIf(String::isNotEmpty)?.takeIf { pathText ->
            val candidate = runCatching { Path.of(pathText) }.getOrNull() ?: return@takeIf false
            val resolved = (if (candidate.isAbsolute) candidate else absWorkspace.resolve(candidate)).normalize()
            existingDeckFileCache[resolved] ?: Files.isRegularFile(resolved).also {
                existingDeckFileCache[resolved] = it
            }
        }
    }
}

/**
 * What a prompt gives as the deck of a review command: the file of the open deck, because a copy of the
 * deck has the same id and other comments. It is the id for a deck without a file.
 */
internal fun ReviewCommentStore.reviewCommandDeckArg(items: List<SlideReviewComment> = emptyList()): String =
    firstExistingDeckFile(defaultDeckFilePath, *items.map { it.deckFilePath }.toTypedArray())
        ?: items.firstNotNullOfOrNull { it.deckId?.trim()?.takeIf(String::isNotEmpty) }
        ?: defaultDeckId?.trim()?.takeIf(String::isNotEmpty)
        ?: "<deckId>"

internal fun ReviewCommentStore.formatAgentMessageInternal(items: List<SlideReviewComment>, inQueue: Boolean): String {
    val absWorkspace = workspaceRoot.toAbsolutePath()
    val absComments = commentsFile.toAbsolutePath()
    // The comments of the open deck belong to its file, also when the deck was moved after a comment was
    // made. The old path in the comment can then be another copy, so it is only the second choice.
    fun deckFileOf(comment: SlideReviewComment): String? {
        val deckId = comment.deckId?.trim()?.takeIf(String::isNotEmpty)
        val isOfOpenDeck = deckId == null || deckId == defaultDeckId?.trim()
        return if (isOfOpenDeck) {
            firstExistingDeckFile(defaultDeckFilePath, comment.deckFilePath)
        } else {
            firstExistingDeckFile(comment.deckFilePath, defaultDeckFilePath)
        }
    }
    fun deckIdOf(comment: SlideReviewComment): String =
        comment.deckId?.trim()?.takeIf(String::isNotEmpty)
            ?: defaultDeckId?.trim()?.takeIf(String::isNotEmpty)
            ?: "<deckId>"
    // Each deck once: its id, and its file when it has one.
    val decks = items.map { deckIdOf(it) to deckFileOf(it) }
        .distinctBy { (id, file) -> file ?: id }
        .ifEmpty { listOf((defaultDeckId?.trim()?.takeIf(String::isNotEmpty) ?: "<deckId>") to firstExistingDeckFile(defaultDeckFilePath)) }

    return buildString {
        appendLine(
            "The user submitted ${items.size} interactive slide review comment" +
                "${if (items.size == 1) "" else "s"} from " +
                // The app package can start in any folder, so its folder says nothing about the deck.
                if (command.isPackaged) "Ciacola Studio:" else "the live Ciacola viewer ($absWorkspace):"
        )
        appendLine()
        for (c in items) {
            val itemDeckId = c.deckId?.trim()?.takeIf(String::isNotEmpty)
                ?: defaultDeckId?.trim()?.takeIf(String::isNotEmpty)
            val itemDeckFile = deckFileOf(c)
            val itemNodeId = c.nodeId?.trim()?.takeIf(String::isNotEmpty)
                ?: c.target.nodeId?.trim()?.takeIf(String::isNotEmpty)

            appendLine("- Comment ID: `${c.id}`")
            if (itemDeckId != null) {
                appendLine("  Deck ID: `$itemDeckId`")
            }
            if (itemDeckFile != null) {
                appendLine("  Deck file: `$itemDeckFile`")
            }
            appendLine(
                buildString {
                    // The number saved with the comment is wrong once slides were added or moved.
                    val saved = "Slide ${c.sceneIndex + 1}/${c.sceneCount}"
                    val current = currentSlideOf?.invoke(c)
                    append("  Slide: ")
                    append(
                        when {
                            current == null -> saved
                            current.number == null -> "not shown in the deck any more, was $saved"
                            else -> "Slide ${current.number}/${current.count}"
                        },
                    )
                    if (!c.slideId.isNullOrBlank()) {
                        append(" (slideId=${c.slideId})")
                    }
                    if (c.sceneTitle.isNotBlank()) {
                        append(" \"${c.sceneTitle}\"")
                    }
                    append(", ${stepPromptText(c, current)}")
                    if (c.sceneHeader.isNotBlank()) {
                        append(" · Header: \"${c.sceneHeader}\"")
                    }
                }
            )
            appendLine("  Theme preset: `${c.themePreset}`")
            // A comment about an animation whose element was not on stage has no stage position.
            if (c.hasStagePin) appendLine(
                "  Stage position (${stageUnits(c)}): (${c.stageX.toInt()}, ${c.stageY.toInt()})" +
                    (c.selectionBounds?.let { b ->
                        " · Bounds: [${b.left.toInt()}, ${b.top.toInt()} -> ${b.right.toInt()}, ${b.bottom.toInt()}]"
                    } ?: "")
            )
            appendLine(
                "  Target element: [${c.target.kind}] ${c.target.label}" +
                    if (itemNodeId != null) " (nodeId=$itemNodeId)" else ""
            )
            if (c.target.clickedToken.isNotBlank()) {
                appendLine("  Clicked word/token: \"${c.target.clickedToken}\"")
            }
            if (c.target.textSnippet.isNotBlank()) {
                appendLine("  Element text: \"${c.target.textSnippet}\"")
            }
            multiElementPromptLines(c).forEach(::appendLine)
            c.animation?.let { animation -> animationPromptLines(animation).forEach(::appendLine) }
            if (!c.screenshotPath.isNullOrBlank()) {
                appendLine("  Annotated slide PNG: `${c.screenshotPath}`")
            }
            appendLine("  Instruction / feedback: ${c.note}")
            appendLine()
        }
        appendLine("Please:")
        val steps = deckSteps(decks)
        steps.forEachIndexed { index, step -> appendLine("${index + 1}. $step") }
        // Never tell an agent to edit the queue by hand. That write would miss
        // review-queue.lock, and the author queueing a comment at the same moment would lose
        // it — the race this whole file's locking exists to close.
        appendLine(
            "${steps.size + 1}. Close each comment with `${resolveCommand(items)}`, which takes the queue lock and " +
                "turns the live viewer's pin green. Do not edit `$absComments` by hand: that " +
                "bypasses the lock and can erase a comment queued at the same moment."
        )
        // The author can still queue the note after copying it, or never do so.
        if (!inQueue) {
            appendLine(
                "   This comment was not in the review queue when this prompt was copied, but it may be " +
                    "there now. If the command says that there is no review comment with this id, there is " +
                    "nothing to close."
            )
        }
        command.shellNote?.let { appendLine(it) }
    }
}

/** What to do with [decks], pairs of an id and a file, before the comments are closed. */
private fun ReviewCommentStore.deckSteps(decks: List<Pair<String, String?>>): List<String> = buildList {
    val absWorkspace = workspaceRoot.toAbsolutePath()
    // A package has no sources, so a deck without a file is an example inside the app.
    val editable = if (command.isPackaged) decks.filter { (_, file) -> file != null } else decks
    val paths = editable.map { (id, file) -> file ?: "deck/src/desktopMain/resources/decks/$id.deck.json" }.distinct()
    val place = if (command.isPackaged) "" else " in `$absWorkspace`"
    val reload = "(Studio loads the change by itself)."
    val documents = paths.mapNotNull { path -> documentRule(path) }.joinToString("") { " $it" }
    when (paths.size) {
        0 -> Unit
        1 -> add("Edit `${paths.single()}` directly$place $reload$documents")
        else -> add("Edit each target deck file (${paths.joinToString(", ") { "`$it`" }}) directly$place $reload$documents")
    }
    for ((id, _) in decks - editable.toSet()) {
        add("The deck `$id` is an example inside the app and has no file to edit. Tell me what you would change.")
    }
    if (editable.isNotEmpty()) {
        val lints = editable.map { (id, file) -> "lint ${command.option("deck", file ?: id)}" }.distinct()
        val noun = if (lints.size == 1) "deck" else "decks"
        // One command for all decks: not every shell knows `&&`.
        add("Validate the updated $noun via `${command.line(lints.joinToString(" --then "))}`.")
    }
}

/**
 * What an agent must know when [deckFile] is the unpacked deck of a `.ciacola` document that Studio has
 * open, or null for a deck file of its own.
 */
internal fun documentRule(deckFile: String): String? {
    val document = runCatching { documentOfWorkingFile(Path.of(deckFile)) }.getOrNull() ?: return null
    return "This file belongs to the document `$document`, and Studio writes that document itself: " +
        "do not run `pack` on it while Studio has it open."
}

/** The command that closes a comment, with placeholders for the id and the note. */
internal fun ReviewCommentStore.resolveCommand(items: List<SlideReviewComment> = emptyList()): String = command.line(
    "review-resolve <commentId> ${command.option("deck", reviewCommandDeckArg(items))} " +
        command.placeholderOption("resolution", "<what you changed>"),
)

/** The units of the stage position of [comment]: the size of its stage, when the comment has it. */
private fun stageUnits(comment: SlideReviewComment): String {
    val width = comment.stageWidth
    val height = comment.stageHeight
    return if (width != null && height != null) "${width}x$height" else "in the units of the deck's stage"
}

fun generateReviewCommentId(): String {
    val ts = java.lang.Long.toString(Instant.now().toEpochMilli(), 36)
    val rand = java.lang.Integer.toString((Math.random() * 1_679_616).toInt(), 36).padStart(4, '0')
    return "rc-$ts-$rand"
}

/**
 * The slide as the author saw it, with the selection and the click point marked, as PNG bytes.
 *
 * Returns null when there is no stage picture to draw ([stageBitmap] is missing, empty, or cannot
 * be drawn). A PNG with only the marks on a blank background would tell the agent the slide is
 * empty, so the comment goes out without a picture and the agent renders the slide itself.
 */
fun encodeAnnotatedStagePng(
    stageBitmap: ImageBitmap?,
    stageWidth: Float,
    stageHeight: Float,
    stageX: Float,
    stageY: Float,
    highlightRect: StageRectDto?,
    /** Every rectangle to outline; by default [highlightRect]. Several selected elements get one each. */
    highlightRects: List<StageRectDto> = listOfNotNull(highlightRect),
): ByteArray? {
    if (stageBitmap == null || stageBitmap.width <= 0 || stageBitmap.height <= 0) return null
    val width = stageBitmap.width.coerceAtLeast(64)
    val height = stageBitmap.height.coerceAtLeast(64)
    val surface = Surface.makeRasterN32Premul(width, height)
    val canvas: Canvas = surface.canvas
    canvas.clear(0xFF0B0D12.toInt())

    val drewStage = runCatching {
        val skiaImage = Image.makeFromBitmap(stageBitmap.asSkiaBitmap())
        canvas.drawImage(skiaImage, 0f, 0f)
    }.isSuccess
    if (!drewStage) return null

    val scaleX = width / stageWidth.coerceAtLeast(1f)
    val scaleY = height / stageHeight.coerceAtLeast(1f)

    for (highlightRect in highlightRects) {
        val r = SkiaRect.makeLTRB(
            highlightRect.left * scaleX,
            highlightRect.top * scaleY,
            highlightRect.right * scaleX,
            highlightRect.bottom * scaleY,
        )
        val fillPaint = Paint().apply {
            color4f = Color4f(1f, 0.42f, 0.37f, 0.14f)
            mode = PaintMode.FILL
            isAntiAlias = true
        }
        val strokePaint = Paint().apply {
            color4f = Color4f(1f, 0.42f, 0.37f, 0.95f)
            mode = PaintMode.STROKE
            strokeWidth = (3f * scaleX).coerceAtLeast(2f)
            isAntiAlias = true
        }
        canvas.drawRRect(r.inflate(4f * scaleX).withRadii(8f * scaleX), fillPaint)
        canvas.drawRRect(r.inflate(4f * scaleX).withRadii(8f * scaleX), strokePaint)
    }

    val px = stageX * scaleX
    val py = stageY * scaleY
    val pinOuter = Paint().apply {
        color4f = Color4f(1f, 0.42f, 0.37f, 1f)
        mode = PaintMode.FILL
        isAntiAlias = true
    }
    val pinInner = Paint().apply {
        color4f = Color4f(1f, 1f, 1f, 1f)
        mode = PaintMode.FILL
        isAntiAlias = true
    }
    val radius = (12f * scaleX).coerceAtLeast(8f)
    canvas.drawCircle(px, py, radius, pinOuter)
    canvas.drawCircle(px, py, radius * 0.42f, pinInner)

    return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)?.bytes
}

private fun SkiaRect.withRadii(radius: Float): org.jetbrains.skia.RRect =
    org.jetbrains.skia.RRect.makeLTRB(left, top, right, bottom, radius)

/**
 * Whether a dispatch failed only because the configured agent command is not installed.
 *
 * That is the ordinary state for an author whose agent polls the queue instead of being pushed to,
 * so it should leave the comment queued rather than marked as a delivery failure.
 */
internal fun isAgentBinaryMissing(cause: Throwable?): Boolean =
    cause is IOException && (cause.message ?: "").contains("Cannot run program")
