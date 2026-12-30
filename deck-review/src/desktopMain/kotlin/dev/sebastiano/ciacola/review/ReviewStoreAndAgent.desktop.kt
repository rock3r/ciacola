package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.ui.DesktopClipboard
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * The review queue of one deck, kept in [storyboardDir], the review folder of the deck file.
 *
 * The review settings ([configFile]) are app-scoped and live in the app config folder. When
 * [configFile] does not exist yet, the store copies the `review-config.json` that earlier releases
 * kept in [storyboardDir] ([legacyConfigFile]) on first read. It never writes or deletes that file.
 */
class ReviewCommentStore(
    val storyboardDir: Path,
    /** The folder where the agent's push command runs. */
    val workspaceRoot: Path = storyboardDir.toAbsolutePath(),
    internal val envProvider: (String) -> String? = System::getenv,
    internal val systemPropertyProvider: (String) -> String? = System::getProperty,
    var defaultDeckId: String? = null,
    var defaultDeckFilePath: String? = null,
    internal val clipboardWriter: (String) -> Unit = { DesktopClipboard.copyText(it) },
    internal val ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val watcherDebounceMs: Long = ReviewStoryboardWatcher.DEFAULT_DEBOUNCE_MS,
    private val watcherFallbackPollIntervalMs: Long = ReviewStoryboardWatcher.DEFAULT_FALLBACK_POLL_INTERVAL_MS,
    private val useWatchService: Boolean = true,
    val configFile: Path = CiacolaAppPaths.current().storyboardStateDir(storyboardDir).resolve(CONFIG_FILE_NAME),
    /** How the prompts for an agent run a Ciacola command. */
    internal val command: CiacolaCommand = CiacolaCommand.current(),
) : AutoCloseable {
    /**
     * The `.ciacola` document of the open deck when Studio only shows it, or `null`. [defaultDeckFilePath] is then a
     * temporary copy: the review commands take it, but what an agent writes there is lost.
     */
    var viewedDocument: Path? = null

    internal val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val commentsFile: Path = storyboardDir.resolve("review-comments.json")
    val claimsFile: Path = storyboardDir.resolve(ReviewClaims.FILE_NAME)
    val legacyConfigFile: Path = storyboardDir.resolve(CONFIG_FILE_NAME)
    val capturesDir: Path = storyboardDir.resolve("review-captures")

    val comments = SnapshotStateList<SlideReviewComment>()

    /** Replaced once, when a review window shows this deck again; see [keepTrashOf]. */
    internal var trash: ReviewTrash by mutableStateOf(ReviewTrash())
    val trashedComments: SnapshotStateList<SlideReviewComment> get() = trash.comments
    private val discardedFrom: MutableMap<String, DiscardedFrom> get() = trash.discardedFrom

    var config by mutableStateOf(ReviewConfig())
        private set

    /**
     * Comment ids whose push to the agent is in flight right now. A comment is `Applying` both
     * while it is being pushed and for as long as the agent holds it afterwards, and those two
     * mean very different things to whoever just clicked Send, so the in-flight half is tracked
     * here rather than persisted.
     */
    val deliveringIds = SnapshotStateList<String>()

    /**
     * Comment ids an agent has claimed, refreshed by the same poll that reloads the queue.
     *
     * A claimed comment is still `Queued` — the agent has not reported back — so without this the
     * UI would call it "waiting for an agent" while an agent is in fact working on it, and offer
     * to send it to a second one.
     */
    val claimedIds = SnapshotStateList<String>()

    internal val closed = AtomicBoolean(false)
    private val queueLockDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val storeScope = CoroutineScope(SupervisorJob() + ioDispatcher + CoroutineName("ReviewCommentStore"))
    private val pendingJobs = ConcurrentHashMap.newKeySet<Job>()

    @Volatile
    private var drainJob: Job? = null

    internal val configLock = Any()
    internal val configSnapshotLock = Any()
    internal val pushStateLock = Any()
    internal val trashLock: Any get() = trash.lock
    internal var configWriteSeq: Long = 0L
    internal var appliedConfigWriteSeq: Long = 0L

    private val watcherLock = Any()
    private var watchers: List<ReviewStoryboardWatcher> = emptyList()
    private var closingWatchers: List<ReviewStoryboardWatcher> = emptyList()

    internal var lastClaimsStat: TargetFileStat? = null
    internal var lastObservedStat: TargetFileStat? = null
    internal var lastConfigStat: TargetFileStat? = null

    internal val existingDeckFileCache = ConcurrentHashMap<Path, Boolean>()

    /** Whether a push command exists; see [agentPushAvailable]. */
    internal var pushBinAvailable: Boolean by mutableStateOf(false)

    /** What the last review action did, for [ReviewActivityNoticeBar]. */
    var activityNotice: ReviewActivityNotice? by mutableStateOf(null)
        private set

    private var noticeSeq: Long = 0L

    private val noticeLock = Any()

    internal val deliveryLock = Any()

    /** Where the slide of a comment is in the open deck now; set while a review window shows the deck. */
    @Volatile
    internal var currentSlideOf: ((SlideReviewComment) -> CurrentSlide?)? = null

    /** Changes of the open deck that the comments have not followed yet; see [followSlideEditsInternal]. */
    internal val pendingSlideEdits = ConcurrentLinkedQueue<SlideEdit>()
    internal val stepFollower = CommentStepFollower()

    /** The changes that the comment in the open composer follows; null while no composer is open. */
    @Volatile
    internal var composerSlideEdits: ComposerSlideEdits? = null

    private data class FlushOutcome(
        val dispatched: List<SlideReviewComment>,
        val allClaimed: List<SlideReviewComment>,
    )

    private data class RetryOutcome(val comment: SlideReviewComment?, val claimedAlready: Boolean)

    internal fun applyConfigSnapshot(newConfig: ReviewConfig) {
        config = newConfig
    }

    private fun launchIo(
        dispatcher: CoroutineDispatcher = ioDispatcher,
        block: suspend CoroutineScope.() -> Unit,
    ): Job {
        if (closed.get()) return CompletableDeferred<Unit>().apply { cancel() }
        val job = storeScope.launch(dispatcher, start = CoroutineStart.LAZY, block = block)
        pendingJobs.add(job)
        job.invokeOnCompletion { pendingJobs.remove(job) }
        if (closed.get()) {
            job.cancel()
        } else {
            job.start()
        }
        return job
    }

    /**
     * Runs a save or a send to its end, also when the caller's scope ends: a comment that is on disk as
     * sent must really be sent. [awaitIdle] and [closeAndAwait] wait for it.
     */
    private suspend fun <T> untilDone(block: suspend () -> T): T = withContext(NonCancellable) {
        val running = Job()
        pendingJobs.add(running)
        try {
            block()
        } finally {
            pendingJobs.remove(running)
            running.complete()
        }
    }

    private fun launchQueueIo(block: suspend CoroutineScope.() -> Unit): Job =
        launchIo(dispatcher = queueLockDispatcher, block = block)

    internal fun postNotice(
        kind: ReviewNoticeKind,
        text: Pair<String, String>,
        autoDismissMillis: Long?,
    ) {
        // Notices are posted from Dispatchers.IO as well as the UI thread. Allocating the id and
        // publishing it have to be one step, or two notices share an id and the auto-dismiss
        // timer for the first one takes the second one down with it.
        synchronized(noticeLock) {
            noticeSeq += 1
            Snapshot.withMutableSnapshot {
                activityNotice = ReviewActivityNotice(
                    id = noticeSeq,
                    kind = kind,
                    title = text.first,
                    detail = text.second,
                    autoDismissMillis = autoDismissMillis,
                )
            }
        }
    }

    /** Clears the notice only while it is still the one [noticeId] named. */
    fun dismissNotice(noticeId: Long) {
        synchronized(noticeLock) {
            if (activityNotice?.id == noticeId) {
                Snapshot.withMutableSnapshot {
                    activityNotice = null
                }
            }
        }
    }

    internal fun displayNumbersOf(items: List<SlideReviewComment>): List<Int> {
        // One immutable snapshot: this runs on Dispatchers.IO, and walking the live
        // SnapshotStateList while the author queues or a reload swaps it can throw mid-dispatch,
        // after the comment has already been persisted as Applying.
        val snapshot = comments.toList()
        return items.map { reviewDisplayNumber(snapshot, it.id) }.sorted()
    }

    // Trigger initial config load, $PATH scan, and queue/claims load asynchronously on ioDispatcher
    // so ReviewCommentStore construction performs zero blocking disk or $PATH I/O on the caller thread.
    private val initialLoadJob: Job = launchIo {
        initializeOnIo()
    }

    init {
        // Last of the initialisers, so a constructor that throws earlier is not counted as open.
        OPEN_STORES.incrementAndGet()
    }

    /** Suspends until the initial async load and `$PATH` executable discovery have finished. */
    suspend fun awaitReady() {
        initialLoadJob.join()
    }

    /** Suspends until initial load and all queued store I/O operations have completed. */
    suspend fun awaitIdle() {
        initialLoadJob.join()
        while (true) {
            val snapshot = snapshotOf(pendingJobs)
            if (snapshot.isEmpty()) break
            snapshot.joinAll()
        }
        drainJob?.join()
    }

    fun startWatching() {
        synchronized(watcherLock) {
            if (closed.get()) return
            val existing = watchers
            if (existing.isNotEmpty() && existing.none { it.isClosed }) {
                existing.forEach { it.resume() }
                return
            }
            existing.forEach { it.close() }
            // The queue lives in storyboardDir, the settings in the app config folder: one watcher
            // per folder. The legacy settings file is watched too, so a copy written there before
            // the migration still shows up.
            val watchedByDir = listOf(commentsFile, claimsFile, legacyConfigFile, configFile)
                .groupBy({ it.toAbsolutePath().normalize().parent }, { it.fileName.toString() })
            val created = watchedByDir.map { (dir, names) -> createWatcher(dir, names.toSet()) }
            watchers = created
            created.forEach { it.start(initiallyPaused = false) }
        }
    }

    private fun createWatcher(dir: Path, fileNames: Set<String>): ReviewStoryboardWatcher =
        ReviewStoryboardWatcher(
            targetDir = dir,
            watchedFileNames = fileNames,
            ioDispatcher = ioDispatcher,
            debounceMs = watcherDebounceMs,
            fallbackPollIntervalMs = watcherFallbackPollIntervalMs,
            useWatchService = useWatchService,
            onReconcile = {
                if (!closed.get()) {
                    withContext(ioDispatcher) {
                        synchronized(this@ReviewCommentStore) {
                            reconcileFromDiskInternal()
                        }
                    }
                }
            },
        )

    fun pauseWatching() {
        synchronized(watcherLock) {
            watchers.forEach { it.pause() }
        }
    }

    fun triggerImmediateRefresh() {
        if (closed.get()) return
        // Any one watcher reconciles the whole store, queue and settings alike.
        val activeWatcher = synchronized(watcherLock) { watchers.firstOrNull { !it.isClosed } }
        if (activeWatcher != null) {
            activeWatcher.triggerImmediate()
        } else {
            launchIo {
                synchronized(this@ReviewCommentStore) {
                    reconcileFromDiskInternal()
                }
            }
        }
    }

    fun stopWatching() {
        val current = synchronized(watcherLock) {
            watchers.also {
                if (it.isNotEmpty()) closingWatchers = it
                watchers = emptyList()
            }
        }
        current.forEach { it.close() }
    }

    internal suspend fun awaitWatcherStopped() {
        val targets = synchronized(watcherLock) {
            watchers + closingWatchers
        }
        targets.forEach { it.awaitStopped() }
        synchronized(watcherLock) {
            if (closingWatchers.none { it.isActive }) {
                closingWatchers = emptyList()
            }
        }
    }

    internal val isWatcherActive: Boolean
        get() = synchronized(watcherLock) {
            watchers.any { it.isActive } || closingWatchers.any { it.isActive }
        }

    internal val isWatcherRegistered: Boolean
        get() = synchronized(watcherLock) { watchers.isNotEmpty() && watchers.all { it.isRegistered } }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        OPEN_STORES.decrementAndGet()
        stopWatching()
        val remaining = snapshotOf(pendingJobs)
        if (remaining.isEmpty()) {
            storeScope.cancel()
            return
        }
        drainJob = CLOSE_DRAIN_SCOPE.launch {
            try {
                withTimeoutOrNull(CLOSE_DRAIN_TIMEOUT_MS) {
                    remaining.joinAll()
                }
            } finally {
                storeScope.cancel()
            }
        }
    }

    /**
     * Closes the store and waits, also for the sends of stores that were closed before. A send that is
     * still running after [timeoutMs] is marked as failed. Call it only when the app is about to exit.
     */
    suspend fun closeAndAwait(timeoutMs: Long = CLOSE_DRAIN_TIMEOUT_MS) {
        close()
        withTimeoutOrNull(timeoutMs) {
            drainJob?.join()
            awaitWatcherStopped()
            awaitSendsOfClosedStores()
        }
        markUnfinishedSends()
    }

    suspend fun loadConfigAsync(): ReviewConfig = withContext(ioDispatcher) {
        synchronized(this@ReviewCommentStore) {
            val pending = readApplicableDiskConfig(force = true)
            if (pending != null) {
                val binAvailable = resolvePushAvailability(resolveAgentApiBinForConfig(pending.config))
                synchronized(configSnapshotLock) {
                    synchronized(pushStateLock) {
                        if (isPendingDiskConfigStillValid(pending)) {
                            Snapshot.withMutableSnapshot {
                                config = pending.config
                                pushBinAvailable = binAvailable
                            }
                        }
                    }
                }
            }
            config
        }
    }

    fun loadConfig(): ReviewConfig = runBlocking(ioDispatcher) {
        loadConfigAsync()
    }

    fun saveConfig(newConfig: ReviewConfig) {
        val targetSeq = synchronized(configSnapshotLock) {
            val nextSeq = synchronized(configLock) {
                configWriteSeq += 1L
                configWriteSeq
            }
            Snapshot.withMutableSnapshot {
                config = newConfig
            }
            nextSeq
        }
        launchIo {
            writeConfigInternal(newConfig, expectedSeq = targetSeq)
        }
    }

    suspend fun saveConfigAsync(newConfig: ReviewConfig) {
        val targetSeq = synchronized(configSnapshotLock) {
            val nextSeq = synchronized(configLock) {
                configWriteSeq += 1L
                configWriteSeq
            }
            Snapshot.withMutableSnapshot {
                config = newConfig
            }
            nextSeq
        }
        withContext(ioDispatcher) {
            writeConfigInternal(newConfig, expectedSeq = targetSeq)
        }
    }

    fun resolveConversationId(): ResolvedConversationId {
        val fromConfig = config.conversationId.trim()
        if (fromConfig.isNotEmpty()) {
            return ResolvedConversationId(
                id = fromConfig,
                source = ConversationIdSource.Config,
                sourceName = "review-config.json",
            )
        }
        for (envKey in CONVERSATION_ID_ENV_VARS) {
            val candidate = envProvider(envKey)?.trim()?.takeIf(String::isNotEmpty)
            if (candidate != null) {
                return ResolvedConversationId(
                    id = candidate,
                    source = ConversationIdSource.Environment,
                    sourceName = envKey,
                )
            }
        }
        val sysProp = systemPropertyProvider("ciacola.conversationId")?.trim()?.takeIf(String::isNotEmpty)
        if (sysProp != null) {
            return ResolvedConversationId(
                id = sysProp,
                source = ConversationIdSource.Environment,
                sourceName = "ciacola.conversationId",
            )
        }
        return ResolvedConversationId(id = "", source = ConversationIdSource.None)
    }

    fun effectiveConversationId(): String = resolveConversationId().id

    /**
     * Resolves the `agentapi` binary to execute.
     *
     * Security hardening: ignores arbitrary binary paths from on-disk `review-config.json` (only
     * the literal `"agentapi"` command name is accepted from workspace config); custom binary paths
     * are accepted only from trusted JVM system properties or environment variables.
     */
    fun effectiveAgentApiBin(): String = resolveAgentApiBinForConfig(config)

    internal fun resolveAgentApiBinForConfig(cfg: ReviewConfig): String {
        val fromProp = sequenceOf(
            systemPropertyProvider("ciacola.agentapi.bin"),
            systemPropertyProvider("agentapi.bin"),
        ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull()
        if (fromProp != null) return fromProp

        val fromEnv = sequenceOf(
            envProvider("CIACOLA_AGENTAPI_BIN"),
            envProvider("AGENTAPI_BIN"),
        ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .firstOrNull()
        if (fromEnv != null) return fromEnv

        val fromConfig = cfg.agentApiBin.trim()
        if (fromConfig == "agentapi") return fromConfig

        return "agentapi"
    }

    /**
     * Whether there is a command on this machine to push a comment to at all.
     *
     * Without one, Send can only ever end where Queue already put the comment, so offering it is
     * a dead end dressed up as an action. The queue is the real path: an agent on
     * `:deck:reviewWait` collects from it.
     *
     * The answer is snapshot state so that [refreshPushAvailability] reaches the open UI, and it
     * is only ever *read* here: this is called from composition, and resolving lazily would mean
     * writing state while composing, which costs a wasted frame on every store and invites the
     * loop where the write invalidates its own reader.
     */
    fun agentPushAvailable(): Boolean = pushBinAvailable

    internal fun resolvePushAvailability(bin: String): Boolean =
        isExecutableAvailable(
            bin = bin,
            path = envProvider("PATH"),
            baseDir = workspaceRoot,
            pathExt = envProvider("PATHEXT"),
        )

    internal fun refreshPushAvailabilityInternal() {
        val available = resolvePushAvailability(effectiveAgentApiBin())
        synchronized(pushStateLock) {
            if (pushBinAvailable != available) {
                Snapshot.withMutableSnapshot {
                    pushBinAvailable = available
                }
            }
        }
    }

    /**
     * Re-checks the push command asynchronously on [ioDispatcher], for the moments where the answer
     * plausibly just changed: the review panel opening, and a launch that failed.
     */
    fun refreshPushAvailability() {
        launchIo {
            withContext(ioDispatcher) {
                refreshPushAvailabilityInternal()
            }
        }
    }

    suspend fun refreshPushAvailabilityAsync() {
        withContext(ioDispatcher) {
            withContext(ioDispatcher) {
                refreshPushAvailabilityInternal()
            }
        }
    }

    /**
     * Re-reads the claims sidecar when it has changed, running on [ioDispatcher].
     */
    suspend fun reloadClaimsAsync(): Boolean = withContext(ioDispatcher) {
        synchronized(this@ReviewCommentStore) {
            reloadClaimsInternal()
        }
    }

    /** Synchronous compatibility helper; executes on [ioDispatcher]. Prefer [reloadClaimsAsync]. */
    fun reloadClaims() {
        runBlocking(ioDispatcher) {
            synchronized(this@ReviewCommentStore) {
                reloadClaimsInternal()
            }
        }
    }

    /**
     * Hands a claim back, so the comment is offered to an agent again.
     *
     * The author's escape hatch when the agent that took a note is gone: a claim has no expiry,
     * because guessing one would hand a comment to a second agent while the first is still
     * thinking.
     */
    suspend fun releaseClaim(commentId: String) {
        // On IO: this takes a cross-process lock, and the caller is a button in the review UI.
        inQueueTransactionOrNotify(takeBackFailedNotice()) {
            val updatedClaims = releaseClaimsInternal(listOf(commentId))
            if (updatedClaims != null) {
                ReviewQueueLog.claimReleased(commentId)
                Snapshot.withMutableSnapshot {
                    claimedIds.clear()
                    claimedIds.addAll(updatedClaims)
                }
            }
        }
    }

    suspend fun reconcileFromDiskAsync(): Boolean = withContext(ioDispatcher) {
        synchronized(this@ReviewCommentStore) {
            reconcileFromDiskInternal()
        }
    }

    suspend fun reloadFromDiskAsync(): Boolean = withContext(ioDispatcher) {
        synchronized(this@ReviewCommentStore) {
            reloadFromDiskInternal()
        }
    }

    /** Synchronous compatibility helper; executes on [ioDispatcher]. Prefer [reloadFromDiskAsync]. */
    fun reloadFromDisk(): Boolean = runBlocking(ioDispatcher) {
        synchronized(this@ReviewCommentStore) {
            reloadFromDiskInternal()
        }
    }

    /**
     * Runs [block] on [ioDispatcher] holding the queue's file lock and then this store's monitor,
     * in that order.
     *
     * Every mutation goes through here so the two are always taken the same way round. A path
     * that took the monitor first would deadlock against one already holding the file lock and
     * waiting for the monitor, which is exactly what reading claims before marking a comment
     * `Applying` used to do.
     *
     * The wait is bounded. The other holder is a separate process, and a stuck one must not be
     * able to freeze the deck for ever; [ReviewQueueFile.Busy] surfaces as a notice instead.
     */
    internal var queueLockWait: java.time.Duration = QUEUE_LOCK_WAIT

    private suspend fun <T> inQueueTransaction(block: () -> T): T = withContext(queueLockDispatcher) {
        ReviewQueueFile.withLock(storyboardDir, queueLockWait) {
            synchronized(this@ReviewCommentStore) {
                // Every mutation starts from what disk says, not from a potentially stale in-memory
                // snapshot. The stat guard makes this free when nothing has changed.
                reloadFromDiskInternal()
                // Then each action, a send too, sees every comment on the step it is on now.
                followSlideEditsInternal()
                block()
            }
        }
    }

    /**
     * As [inQueueTransaction], but tells the author when the queue is busy or a file cannot be
     * written, rather than throwing. Most callers are buttons, with nobody to catch the exception.
     *
     * [failureNotice] names the action that failed. [busyNotice] replaces it while another program
     * holds the queue. Returns null for a busy queue and [onWriteFailed] for a failed write.
     */
    internal suspend fun <T> inQueueTransactionOrNotify(
        failureNotice: Pair<String, String>,
        busyNotice: Pair<String, String> = queueBusyNotice(failureNotice.first),
        onWriteFailed: T? = null,
        block: () -> T,
    ): T? = withContext(queueLockDispatcher) {
        try {
            inQueueTransaction(block)
        } catch (e: IOException) {
            val busy = e is ReviewQueueFile.Busy
            ReviewQueueLog.queueActionFailed(e)
            postNotice(
                kind = ReviewNoticeKind.Failed,
                text = if (busy) busyNotice else failureNotice,
                autoDismissMillis = STICKY_NOTICE_MILLIS,
            )
            if (busy) null else onWriteFailed
        }
    }

    /**
     * Moves the comments with their Build Step, animation or renamed element after a committed change of the open deck
     * ([dev.sebastiano.ciacola.document.DeckDocumentStore.onDocumentCommitted]). It returns at once.
     */
    fun followDeckChange(before: DeckDocument, after: DeckDocument, external: Boolean) {
        // While the queue loads or a save runs, a comment can be missing from the lists.
        val listsAreComplete = pendingJobs.isEmpty()
        val changes = slideEditsOf(before, after, external)
        composerSlideEdits?.add(changes)
        val edits = changes.filter { !listsAreComplete || concernsComments(it) }
        if (edits.isEmpty()) return
        pendingSlideEdits.addAll(edits)
        val notice = stepsNotFollowedNotice()
        launchQueueIo { inQueueTransactionOrNotify(failureNotice = notice, busyNotice = notice) {} }
    }

    /**
     * Saves [comment] to the queue and, with [dispatchImmediate], sends it to the agent.
     *
     * Returns null when the comment is not on disk, because the queue was busy or a file could not
     * be written. The author then sees a notice, and the caller must keep the author's text.
     */
    suspend fun submitComment(
        comment: SlideReviewComment,
        dispatchImmediate: Boolean,
        pngBytes: ByteArray? = null,
    ): SlideReviewComment? = untilDone { saveAndSend(comment, dispatchImmediate, pngBytes) }

    private suspend fun saveAndSend(
        comment: SlideReviewComment,
        dispatchImmediate: Boolean,
        pngBytes: ByteArray?,
    ): SlideReviewComment? {
        val savedScreenshotPath = if (pngBytes != null && pngBytes.isNotEmpty()) {
            try {
                withContext(ioDispatcher) {
                    Files.createDirectories(capturesDir)
                    val targetFile = capturesDir.resolve("${comment.id}.png").toAbsolutePath()
                    targetFile.writeBytes(pngBytes)
                    targetFile.toString()
                }
            } catch (_: IOException) {
                postNotice(
                    kind = ReviewNoticeKind.Failed,
                    text = commentNotSavedNotice(),
                    autoDismissMillis = STICKY_NOTICE_MILLIS,
                )
                return null
            }
        } else {
            comment.screenshotPath
        }

        val initialStatus = if (dispatchImmediate) {
            ReviewCommentStatus.Applying
        } else {
            ReviewCommentStatus.Queued
        }
        val prepared = comment.copy(
            status = initialStatus,
            screenshotPath = savedScreenshotPath,
            deliveryError = null,
            deckId = comment.deckId ?: defaultDeckId,
            // The temporary copy of a viewed document is gone soon, and nobody may edit it.
            deckFilePath = if (viewedDocument != null) null else comment.deckFilePath ?: defaultDeckFilePath,
            nodeId = comment.nodeId ?: comment.target.nodeId,
        )
        // On ioDispatcher, not the caller's dispatcher: this takes a cross-process lock, and the
        // caller is a Compose click handler.
        // OrNotify, not the throwing form: a busy queue must surface as a notice and leave the
        // composer's text where the author can send it again. Thrown from here it would escape
        // the click handler's scope with the note already discarded.
        val snapshot = inQueueTransactionOrNotify(commentNotSavedNotice()) {
            val next = comments.toList() + prepared
            prepared.takeIf { persistCommentsInternal(next, failureNotice = commentNotSavedNotice()) }
        } ?: return null
        ReviewQueueLog.requestSaved(snapshot, sendNow = dispatchImmediate)

        if (!dispatchImmediate) {
            postNotice(
                kind = ReviewNoticeKind.Queued,
                text = queuedNotice(
                    numbers = displayNumbersOf(listOf(snapshot)),
                    // Not "is a conversation set": whether a Send button exists to be pressed.
                    agentConfigured = effectiveConversationId().isNotBlank() && agentPushAvailable(),
                ),
                autoDismissMillis = QUEUED_NOTICE_MILLIS,
            )
            return snapshot
        }
        return dispatchItemsToAgent(listOf(snapshot)).singleOrNull()
    }

    /**
     * Pushes everything still waiting, except what an agent has already taken.
     *
     * Status alone is not enough to decide. A comment collected by `:deck:reviewWait` stays
     * `Queued` until the agent resolves it, so selecting on status would hand a note somebody is
     * already acting on to a second agent, and two of them would edit the same slide.
     *
     * Returns how many comments it tried to send. When they cannot be marked as sent on disk, it
     * sends nothing: a waiting agent could take the same comments from the file.
     */
    suspend fun flushQueued(): Int = untilDone { sendQueued() }

    private suspend fun sendQueued(): Int {
        // Reading the claims and writing `Applying` have to be one transaction: a reviewWait
        // landing in the gap claims the same comments before the status says they are taken, and
        // two agents edit the same slide.
        val outcome = inQueueTransactionOrNotify(sendNotStartedNotice(count = 2)) {
            val claimed = ReviewClaims.readIds(claimsFile) {}
            val waiting = comments.filter {
                it.status == ReviewCommentStatus.Queued ||
                    it.status == ReviewCommentStatus.Failed
            }
            val pending = waiting.filterNot { it.id in claimed }
            if (pending.isEmpty()) {
                FlushOutcome(dispatched = emptyList(), allClaimed = waiting)
            } else {
                val pendingIds = pending.map { it.id }.toSet()
                val updated = comments.map { c ->
                    if (c.id in pendingIds) {
                        c.copy(status = ReviewCommentStatus.Applying, deliveryError = null)
                    } else {
                        c
                    }
                }
                val saved = persistCommentsInternal(updated, failureNotice = sendNotStartedNotice(pending.size))
                FlushOutcome(
                    dispatched = if (saved) updated.filter { it.id in pendingIds } else emptyList(),
                    allClaimed = emptyList(),
                )
            }
        } ?: return 0
        if (outcome.dispatched.isEmpty()) {
            if (outcome.allClaimed.isNotEmpty()) {
                postNotice(
                    // Not Delivered: nothing was pushed, the comments simply stayed where they
                    // already were, and a green tick on that reads as success.
                    kind = ReviewNoticeKind.AlreadyTaken,
                    text = alreadyWithAnAgentNotice(displayNumbersOf(outcome.allClaimed)),
                    autoDismissMillis = QUEUED_NOTICE_MILLIS,
                )
            }
            return 0
        }
        dispatchItemsToAgent(outcome.dispatched)
        return outcome.dispatched.size
    }

    fun deleteComment(commentId: String) {
        launchQueueIo {
            deleteCommentAsync(commentId)
        }
    }

    suspend fun deleteCommentAsync(commentId: String) {
        inQueueTransactionOrNotify(discardFailedNotice()) {
            val target = comments.firstOrNull { it.id == commentId }
            // Comments discarded earlier count too: they can come back first.
            val discardedBefore = synchronized(trashLock) { discardedFrom.filterValues { commentId !in it.idsBefore }.keys.toSet() }
            val from = DiscardedFrom(
                idsBefore = discardedBefore + comments.takeWhile { it.id != commentId }.map { it.id },
                claim = ReviewClaims.read(claimsFile) {}.firstOrNull { it.id == commentId },
            )
            persistCommentsInternal(
                updated = comments.filterNot { it.id == commentId },
                failureNotice = discardFailedNotice(),
                releasedClaimIds = listOf(commentId),
                trashedUpdate = {
                    if (target != null && trashedComments.none { it.id == target.id }) {
                        trashedComments.add(target)
                        while (trashedComments.size > 20) {
                            trashedComments.removeAt(0)
                        }
                        discardedFrom[target.id] = from
                        discardedFrom.keys.retainAll(trashedComments.mapTo(mutableSetOf()) { it.id })
                    }
                },
            )
        }
    }

    suspend fun restoreComment(commentId: String): Boolean = inQueueTransactionOrNotify(restoreFailedNotice()) {
        val item = synchronized(trashLock) { trashedComments.firstOrNull { it.id == commentId } }
        item != null && restoreInternal(item)
    } ?: false

    fun restoreLastDeleted() {
        launchQueueIo {
            restoreLastDeletedAsync()
        }
    }

    suspend fun restoreLastDeletedAsync(): SlideReviewComment? = inQueueTransactionOrNotify(restoreFailedNotice()) {
        val last = synchronized(trashLock) { trashedComments.lastOrNull() }
        last?.takeIf { restoreInternal(it) }
    }

    /** Puts [item] back where it was in the list, and back with the agent that had it. */
    private fun restoreInternal(item: SlideReviewComment): Boolean {
        val from = synchronized(trashLock) { discardedFrom[item.id] }
        val restored = comments.toMutableList()
        if (restored.none { it.id == item.id }) {
            val index = if (from == null) restored.size else restored.indexOfLast { it.id in from.idsBefore } + 1
            restored.add(index, item)
        }
        return persistCommentsInternal(
            updated = restored,
            failureNotice = restoreFailedNotice(),
            restoredClaim = from?.claim,
            trashedUpdate = { trashedComments.removeAll { it.id == item.id } },
        )
    }

    fun dismissTrashItem(commentId: String) {
        synchronized(trashLock) {
            Snapshot.withMutableSnapshot {
                trashedComments.removeAll { it.id == commentId }
            }
        }
    }

    fun markCommentApplied(
        commentId: String,
        resolutionNote: String = "Marked applied manually",
    ) {
        launchQueueIo {
            markCommentAppliedAsync(commentId, resolutionNote)
        }
    }

    suspend fun markCommentAppliedAsync(
        commentId: String,
        resolutionNote: String = "Marked applied manually",
    ) {
        inQueueTransactionOrNotify(markAppliedFailedNotice()) {
            var changed = false
            val updated = comments.map { existing ->
                // Already applied, by an agent that got there first: leave its resolution alone
                // rather than replacing it with this placeholder.
                if (existing.id == commentId && existing.status != ReviewCommentStatus.Applied) {
                    changed = true
                    existing.copy(
                        status = ReviewCommentStatus.Applied,
                        deliveryError = null,
                        // Text that is here now is from an agent that did not apply the comment, for example why
                        // it could not. Next to "Applied" it would look like a report of the finished work.
                        resolution = resolutionNote,
                    )
                } else {
                    existing
                }
            }
            if (changed) {
                persistCommentsInternal(
                    updated = updated,
                    failureNotice = markAppliedFailedNotice(),
                    releasedClaimIds = listOf(commentId),
                )
            }
        }
    }

    fun clearAppliedComments() {
        launchQueueIo {
            clearAppliedCommentsAsync()
        }
    }

    /**
     * Deletes every applied comment and says what happened.
     *
     * The Review window's Clear applied button and `:deck:reviewClearApplied` both run this, so
     * the two cannot drift apart. When the queue is busy or the write fails, nothing changes:
     * not the file, not the claims and not the window. The author gets a notice either way.
     */
    suspend fun clearAppliedCommentsAsync(): ClearAppliedOutcome =
        inQueueTransactionOrNotify(
            failureNotice = clearAppliedFailedNotice(),
            onWriteFailed = ClearAppliedOutcome.WriteFailed,
        ) {
            val cleared = comments.filter { it.status == ReviewCommentStatus.Applied }
            if (cleared.isEmpty()) return@inQueueTransactionOrNotify ClearAppliedOutcome.Cleared(0)
            val written = persistCommentsInternal(
                updated = comments.filterNot { it.status == ReviewCommentStatus.Applied },
                failureNotice = clearAppliedFailedNotice(),
                releasedClaimIds = cleared.map { it.id },
            )
            if (written) ClearAppliedOutcome.Cleared(cleared.size) else ClearAppliedOutcome.WriteFailed
        } ?: ClearAppliedOutcome.QueueBusy

    suspend fun retryComment(commentId: String) = untilDone { sendAgain(commentId) }

    private suspend fun sendAgain(commentId: String) {
        val outcome = inQueueTransactionOrNotify(sendNotStartedNotice(count = 1)) {
            val target = comments.firstOrNull { it.id == commentId }
            when {
                // The agent may have applied it since the button was drawn: sending it again would
                // reopen finished work.
                target == null || target.status == ReviewCommentStatus.Applied ->
                    RetryOutcome(null, claimedAlready = false)
                // An agent is already on it; pushing would be the same double delivery
                // flushQueued avoids, one comment at a time.
                commentId in ReviewClaims.readIds(claimsFile) {} ->
                    RetryOutcome(target, claimedAlready = true)
                else -> {
                    val retrying =
                        target.copy(status = ReviewCommentStatus.Applying, deliveryError = null)
                    val saved = persistCommentsInternal(
                        updated = comments.map { if (it.id == commentId) retrying else it },
                        failureNotice = sendNotStartedNotice(count = 1),
                    )
                    // Not marked as sent on disk, so not sent: a waiting agent could take it too.
                    RetryOutcome(retrying.takeIf { saved }, claimedAlready = false)
                }
            }
        } ?: return
        val item = outcome.comment ?: return
        if (outcome.claimedAlready) {
            postNotice(
                kind = ReviewNoticeKind.AlreadyTaken,
                text = alreadyWithAnAgentNotice(displayNumbersOf(listOf(item))),
                autoDismissMillis = QUEUED_NOTICE_MILLIS,
            )
            return
        }
        dispatchItemsToAgent(listOf(item))
    }

    /** [inQueue] is `false` for a note that the author has not queued or sent yet. */
    suspend fun copyPromptToClipboardAsync(items: List<SlideReviewComment>, inQueue: Boolean = true): String {
        val message = withContext(ioDispatcher) {
            warmAgentMessagePathCacheInternal(items)
            formatAgentMessage(items, inQueue)
        }
        clipboardWriter(message)
        return message
    }

    fun formatAgentMessage(items: List<SlideReviewComment>, inQueue: Boolean = true): String =
        formatAgentMessageInternal(items, inQueue)

    companion object {
        private val OPEN_STORES = AtomicInteger(0)

        /** File name of the review settings, in the app config folder and in legacy `.storyboard/` folders. */
        const val CONFIG_FILE_NAME: String = "review-config.json"

        /**
         * How many stores in this JVM are open: created and not yet [closed][close].
         *
         * A store that nobody closes keeps its IO scope and its watcher running. Tests read this
         * count to fail when they leave a store open (#288).
         */
        val openStoreCount: Int
            get() = OPEN_STORES.get()

        /**
         * How long a queue transaction waits for another process before giving up.
         *
         * Long enough that an agent mid-write is never interrupted, short enough that a stuck one
         * cannot hold the author's deck hostage.
         */
        private val QUEUE_LOCK_WAIT: java.time.Duration = java.time.Duration.ofSeconds(5)

        private const val CLOSE_DRAIN_TIMEOUT_MS: Long = 10_000L

        private val CLOSE_DRAIN_SCOPE = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineName("ReviewCommentStoreDrain"),
        )
    }
}

/**
 * Copies a concurrent set that other threads change while we read it.
 *
 * Kotlin's `toList()` reads `size` first and, for one element, then calls `iterator().next()`; if
 * that element is removed in between, `next()` throws `NoSuchElementException` (#288). `ArrayList`
 * copies through `toArray()`, which a [ConcurrentHashMap] key set fills without throwing. The
 * parameter type keeps it to such sets: a plain `HashSet` has no such guarantee.
 */
internal fun <T> snapshotOf(set: ConcurrentHashMap.KeySetView<T, Boolean>): List<T> = ArrayList(set)

/** What [ReviewCommentStore.clearAppliedCommentsAsync] did. */
sealed interface ClearAppliedOutcome {
    /** [count] applied comments are gone from disk; zero when there were none. */
    data class Cleared(val count: Int) : ClearAppliedOutcome

    /** Another process held the queue lock for too long. Nothing changed. */
    data object QueueBusy : ClearAppliedOutcome

    /** The queue could not be written. Nothing changed. */
    data object WriteFailed : ClearAppliedOutcome
}
