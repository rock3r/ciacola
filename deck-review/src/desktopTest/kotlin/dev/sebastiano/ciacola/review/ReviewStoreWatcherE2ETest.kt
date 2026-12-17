package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.Snapshot
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ReviewStoreWatcherE2ETest {

    /**
     * Holds the cross-process queue lock for [dir] on another thread until [release]. A call that
     * waits for the lock cannot return while [holding] is true, so reading [holding] right after a
     * call proves that the call did not wait. Unlike a time limit, this holds however slowly a busy
     * machine runs the test.
     */
    private class QueueLockHolder(dir: java.nio.file.Path) {
        private val acquired = CountDownLatch(1)
        private val released = CountDownLatch(1)

        @Volatile
        var holding: Boolean = false
            private set

        private val thread = Thread {
            ReviewQueueFile.withLock(dir) {
                holding = true
                acquired.countDown()
                released.await(60, TimeUnit.SECONDS)
                // Still inside the lock: whatever waited for it is still waiting.
                holding = false
            }
        }.apply {
            isDaemon = true
            start()
        }

        init {
            check(acquired.await(60, TimeUnit.SECONDS)) { "The holder never got the queue lock" }
        }

        fun release() {
            released.countDown()
            thread.join(60_000)
        }
    }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun sampleComment(
        id: String,
        note: String = "Note for $id",
        status: ReviewCommentStatus = ReviewCommentStatus.Queued,
    ): SlideReviewComment = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide 1",
        sceneHeader = "Slide 1",
        themePreset = "StageDark",
        stageX = 120f,
        stageY = 140f,
        target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
        note = note,
        status = status,
        createdAt = "2026-11-30T00:00:00Z",
    )

    @Test
    fun watchServiceDetectsExternalDirectoryCreationAndCoalescesQueueAndClaimsUpdatesAtomically() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-watcher-e2e-")
        val storyboardDir = tempDir.resolve(".storyboard/decks/custom-talk")
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
            watcherDebounceMs = 50L,
            watcherFallbackPollIntervalMs = 60_000L,
        )
        val observedPairs = CopyOnWriteArrayList<Pair<List<String>, List<String>>>()
        val initialTargetReady = CompletableDeferred<Long>()
        val burstTargetReady = CompletableDeferred<Long>()
        val recreatedTargetReady = CompletableDeferred<Long>()
        val observerHandle = Snapshot.registerApplyObserver { _, _ ->
            // The store updates its lists from its IO dispatcher. Iterating a live SnapshotStateList while
            // another thread applies a change throws ConcurrentModificationException, so take an immutable
            // copy with toList() before iterating.
            val commentIds = store.comments.toList().map { it.id }
            val claimIds = store.claimedIds.toList()
            observedPairs.add(commentIds to claimIds)
            if (commentIds == listOf("rc-1", "rc-2") && claimIds == listOf("rc-1") && !initialTargetReady.isCompleted) {
                initialTargetReady.complete(System.nanoTime())
            }
            if (commentIds == listOf("rc-1", "rc-2", "rc-3") && claimIds.isEmpty() && !burstTargetReady.isCompleted) {
                burstTargetReady.complete(System.nanoTime())
            }
            if (commentIds == listOf("rc-recreated") && claimIds == listOf("rc-recreated") && !recreatedTargetReady.isCompleted) {
                recreatedTargetReady.complete(System.nanoTime())
            }
        }
        try {
            store.awaitReady()
            assertFalse(Files.exists(storyboardDir), "Precondition: watched directory must not exist initially")

            // Start watching before storyboardDir exists; must gracefully watch existing ancestor.
            store.startWatching()
            withTimeout(5_000) {
                while (!store.isWatcherRegistered) {
                    kotlinx.coroutines.delay(5)
                }
            }
            assertTrue(store.isWatcherActive)

            // 1. Externally create the nested storyboardDir + config + comments + claims.
            val writeStart1 = System.nanoTime()
            Files.createDirectories(storyboardDir)
            Files.createDirectories(store.configFile.parent)
            store.configFile.writeText(json.encodeToString(ReviewConfig(conversationId = "conv-e2e")))
            store.commentsFile.writeText(json.encodeToString(listOf(sampleComment("rc-1"), sampleComment("rc-2"))))
            ReviewClaims.write(store.claimsFile, listOf(ReviewClaim("rc-1")))

            val observed1 = withTimeout(5_000) { initialTargetReady.await() }
            val latency1Ms = (observed1 - writeStart1) / 1_000_000.0
            println("[E2E-LATENCY] dir-create+watch-notify=${"%.2f".format(latency1Ms)} ms")
            assertEquals("conv-e2e", store.config.conversationId)

            // Verify atomic publication: no torn snapshot where comments updated without claimedIds.
            assertFalse(
                observedPairs.any { (c, cl) -> c == listOf("rc-1", "rc-2") && cl.isEmpty() },
                "Observed torn snapshot between comments and claimedIds: $observedPairs",
            )

            // 2. Burst of modifications to comments + claims must coalesce and update atomically.
            val writeStart2 = System.nanoTime()
            store.commentsFile.writeText(
                json.encodeToString(listOf(sampleComment("rc-1"), sampleComment("rc-2"))),
            )
            store.commentsFile.writeText(
                json.encodeToString(
                    listOf(sampleComment("rc-1"), sampleComment("rc-2"), sampleComment("rc-3")),
                ),
            )
            ReviewClaims.write(store.claimsFile, emptyList())

            val observed2 = withTimeout(5_000) { burstTargetReady.await() }
            val latency2Ms = (observed2 - writeStart2) / 1_000_000.0
            println("[E2E-LATENCY] burst-modify+watch-notify=${"%.2f".format(latency2Ms)} ms")

            // 3. Delete watched directory and recreate it -> watcher falls back and re-attaches.
            storyboardDir.toFile().deleteRecursively()
            Files.createDirectories(storyboardDir)
            val writeStart3 = System.nanoTime()
            store.commentsFile.writeText(json.encodeToString(listOf(sampleComment("rc-recreated"))))
            ReviewClaims.write(store.claimsFile, listOf(ReviewClaim("rc-recreated")))

            val observed3 = withTimeout(5_000) { recreatedTargetReady.await() }
            val latency3Ms = (observed3 - writeStart3) / 1_000_000.0
            println("[E2E-LATENCY] delete+recreate+watch-notify=${"%.2f".format(latency3Ms)} ms")
            // 4. Rename watched directory (replacing directory inode) + recreate -> watcher detects new inode.
            val inodeReplacedReady = CompletableDeferred<Long>()
            val inodeObserver = Snapshot.registerApplyObserver { _, _ ->
                if (store.comments.toList().map { it.id } == listOf("rc-new-inode") && !inodeReplacedReady.isCompleted) {
                    inodeReplacedReady.complete(System.nanoTime())
                }
            }
            try {
                val movedAside = storyboardDir.resolveSibling("moved-aside-storyboard")
                Files.move(storyboardDir, movedAside)
                Files.createDirectories(storyboardDir)
                val writeStart4 = System.nanoTime()
                store.commentsFile.writeText(json.encodeToString(listOf(sampleComment("rc-new-inode"))))
                val observed4 = withTimeout(5_000) { inodeReplacedReady.await() }
                val latency4Ms = (observed4 - writeStart4) / 1_000_000.0
                println("[E2E-LATENCY] inode-replace+watch-notify=${"%.2f".format(latency4Ms)} ms")
            } finally {
                inodeObserver.dispose()
            }
        } finally {
            observerHandle.dispose()
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closingStoreAndWatcherStopsWatchServiceWithZeroLeakedJobsOrThreads() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-watcher-dispose-")
        try {
            repeat(10) { idx ->
                val dir = Files.createDirectories(tempDir.resolve("run-$idx/.storyboard"))
                val store = ReviewCommentStore(
                    storyboardDir = dir,
                    workspaceRoot = tempDir,
                    envProvider = { null },
                    systemPropertyProvider = { null },
                    watcherDebounceMs = 40L,
                    watcherFallbackPollIntervalMs = 60_000L,
                )
                store.awaitReady()
                val seen = CompletableDeferred<Unit>()
                val handle = Snapshot.registerApplyObserver { _, _ ->
                    if (store.comments.toList().map { it.id } == listOf("rc-dispose-$idx")) {
                        seen.complete(Unit)
                    }
                }
                try {
                    store.startWatching()
                    assertTrue(store.isWatcherActive)
                    store.commentsFile.writeText(json.encodeToString(listOf(sampleComment("rc-dispose-$idx"))))
                    withTimeout(5_000) { seen.await() }
                } finally {
                    handle.dispose()
                    store.close()
                    withTimeout(2_000) { store.awaitWatcherStopped() }
                }
                assertFalse(store.isWatcherActive, "Watcher must be inactive after close() on run $idx")
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun storeConstructionPerformsZeroBlockingDiskOrPathIoOnCallerThread() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-nonblocking-init-")
        try {
            val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
            val binDir = Files.createDirectories(tempDir.resolve("bin"))
            val fakeAgentApi = binDir.resolve("agentapi").apply {
                writeText("#!/bin/sh\nexit 0\n")
                toFile().setExecutable(true)
            }
            assertTrue(Files.isExecutable(fakeAgentApi))

            storyboardDir.resolve("review-config.json").writeText(
                json.encodeToString(ReviewConfig(conversationId = "conv-preloaded")),
            )
            storyboardDir.resolve("review-comments.json").writeText(
                json.encodeToString(listOf(sampleComment("rc-preloaded"))),
            )
            ReviewClaims.write(
                storyboardDir.resolve(ReviewClaims.FILE_NAME),
                listOf(ReviewClaim("rc-preloaded")),
            )

            val callerThread = Thread.currentThread()
            val pathLookupThreads = CopyOnWriteArrayList<Thread>()
            val store = ReviewCommentStore(
                storyboardDir = storyboardDir,
                workspaceRoot = tempDir,
                envProvider = { key ->
                    if (key == "PATH") {
                        pathLookupThreads.add(Thread.currentThread())
                        binDir.toAbsolutePath().toString()
                    } else {
                        null
                    }
                },
                systemPropertyProvider = { null },
            )
            try {
                assertFalse(
                    callerThread in pathLookupThreads,
                    "ReviewCommentStore constructor must NOT scan PATH on caller thread",
                )

                store.awaitReady()

                assertTrue(pathLookupThreads.isNotEmpty(), "Expected background PATH lookup during awaitReady()")
                assertTrue(
                    pathLookupThreads.all { it !== callerThread },
                    "All PATH scanning must run off the caller thread, saw $pathLookupThreads",
                )
                assertEquals("conv-preloaded", store.config.conversationId)
                assertEquals(listOf("rc-preloaded"), store.comments.toList().map { it.id })
                assertEquals(listOf("rc-preloaded"), store.claimedIds.toList())
                assertTrue(store.agentPushAvailable())
            } finally {
                store.close()
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun uiClickMutationsNeverBlockCallerThreadAndPublishAtomicallyWithClaims() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-atomic-mutations-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        val tornObservations = CopyOnWriteArrayList<String>()
        val observerHandle = Snapshot.registerApplyObserver { _, _ ->
            val currentComments = store.comments.toList().associateBy { it.id }
            val currentClaims = store.claimedIds.toList().toSet()
            for (claimId in currentClaims) {
                val comment = currentComments[claimId]
                if (comment == null || comment.status == ReviewCommentStatus.Applied) {
                    tornObservations.add("claim=$claimId comments=$currentComments claims=$currentClaims")
                }
            }
        }
        try {
            store.awaitReady()
            store.submitComment(sampleComment("rc-1"), dispatchImmediate = false)
            store.submitComment(sampleComment("rc-2"), dispatchImmediate = false)
            ReviewClaims.write(store.claimsFile, listOf(ReviewClaim("rc-1"), ReviewClaim("rc-2")))
            store.reloadClaimsAsync()
            assertEquals(setOf("rc-1", "rc-2"), store.claimedIds.toList().toSet())

            // Hold cross-process queue file lock on another thread while invoking UI-click mutations.
            val holder = QueueLockHolder(storyboardDir)

            val startNanos = System.nanoTime()
            store.deleteComment("rc-1")
            store.markCommentApplied("rc-2")
            store.saveConfig(ReviewConfig(conversationId = "conv-nonblocking"))
            val callerElapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            println("[E2E-LATENCY] nonblocking-ui-mutations=${"%.2f".format(callerElapsedMs)} ms")
            assertTrue(
                holder.holding,
                "UI click mutations must return without waiting for the file lock, took ${callerElapsedMs}ms",
            )
            assertEquals("conv-nonblocking", store.config.conversationId)

            // Release lock and wait for queued IO lane transactions to finish.
            holder.release()
            withTimeout(5_000) { store.awaitIdle() }

            assertEquals(listOf("rc-2"), store.comments.toList().map { it.id })
            assertEquals(ReviewCommentStatus.Applied, store.comments.toList().single().status)
            assertTrue(store.claimedIds.isEmpty(), "Claims for deleted/applied comments must be cleared atomically")
            assertTrue(tornObservations.isEmpty(), "Observed torn comments/claimedIds snapshots: $tornObservations")
        } finally {
            observerHandle.dispose()
            store.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun fallbackReconciliationCatchesChangesAndUnchangedReloadIsZeroChurn() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-fallback-reconcile-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
            watcherDebounceMs = 40L,
            watcherFallbackPollIntervalMs = 120L,
            useWatchService = false,
        )
        try {
            store.awaitReady()
            store.saveConfigAsync(ReviewConfig(conversationId = "conv-stable"))
            store.submitComment(sampleComment("rc-stable"), dispatchImmediate = false)

            var snapshotApplyCount = 0
            val handle = Snapshot.registerApplyObserver { _, _ -> snapshotApplyCount++ }
            try {
                // Reloading when mtimes/sizes/fileKeys haven't changed must do zero snapshot writes.
                val changed = store.reloadFromDiskAsync()
                assertFalse(changed)
                assertEquals(0, snapshotApplyCount, "Idle reloadFromDiskAsync must not emit snapshot writes")

                // Write an initial external comment before starting fallback-only watcher so we
                // deterministically pass start()'s initial reconcile before testing the fallback tick.
                store.commentsFile.writeText(
                    json.encodeToString(listOf(sampleComment("rc-stable"), sampleComment("rc-pre-fallback"))),
                )
                val initialObserved = CompletableDeferred<Unit>()
                val fallbackObserved = CompletableDeferred<Long>()
                val watchHandle = Snapshot.registerApplyObserver { _, _ ->
                    val ids = store.comments.toList().map { it.id }
                    if (ids == listOf("rc-stable", "rc-pre-fallback") && !initialObserved.isCompleted) {
                        initialObserved.complete(Unit)
                    }
                    if (ids == listOf("rc-stable", "rc-pre-fallback", "rc-fallback") && !fallbackObserved.isCompleted) {
                        fallbackObserved.complete(System.nanoTime())
                    }
                }
                try {
                    store.startWatching()
                    withTimeout(5_000) { initialObserved.await() }

                    // With WatchService disabled, only the 120ms fallback loop can detect rc-fallback.
                    val fallbackStartNanos = System.nanoTime()
                    store.commentsFile.writeText(
                        json.encodeToString(
                            listOf(
                                sampleComment("rc-stable"),
                                sampleComment("rc-pre-fallback"),
                                sampleComment("rc-fallback"),
                            ),
                        ),
                    )
                    val observedNanos = withTimeout(5_000) { fallbackObserved.await() }
                    val fallbackMs = (observedNanos - fallbackStartNanos) / 1_000_000.0
                    println("[E2E-LATENCY] fallback-only-reconcile=${"%.2f".format(fallbackMs)} ms")
                } finally {
                    watchHandle.dispose()
                }
            } finally {
                handle.dispose()
            }
        } finally {
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun concurrentConfigAndPushAvailabilitySnapshotsNeverThrowConflictException() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-snapshot-stress-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { key -> if (key == "PATH") tempDir.toString() else null },
            systemPropertyProvider = { null },
        )
        try {
            store.awaitReady()
            val failures = CopyOnWriteArrayList<Throwable>()
            coroutineScope {
                val writer = launch(Dispatchers.Default) {
                    runCatching {
                        repeat(200) { i ->
                            store.saveConfig(ReviewConfig(conversationId = "conv-ui-$i"))
                        }
                    }.onFailure { failures.add(it) }
                }
                val loader = launch(Dispatchers.IO) {
                    runCatching {
                        repeat(100) {
                            store.loadConfigAsync()
                            store.reloadFromDiskAsync()
                            store.reconcileFromDiskAsync()
                        }
                    }.onFailure { failures.add(it) }
                }
                val pathChecker = launch(Dispatchers.IO) {
                    runCatching {
                        repeat(150) {
                            store.refreshPushAvailabilityAsync()
                        }
                    }.onFailure { failures.add(it) }
                }
                writer.join()
                loader.join()
                pathChecker.join()
            }
            store.awaitIdle()
            assertTrue(failures.isEmpty(), "Expected zero snapshot conflict exceptions, got: $failures")
        } finally {
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closeDrainsAlreadyEnqueuedPersistenceMutationsWithoutDroppingData() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-close-drain-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        try {
            store.awaitReady()
            store.submitComment(sampleComment("rc-keep"), dispatchImmediate = false)
            store.submitComment(sampleComment("rc-drop"), dispatchImmediate = false)

            // Hold queue lock briefly so deleteComment is queued when close() is invoked.
            val lockAcquired = CountDownLatch(1)
            val releaseLock = CountDownLatch(1)
            val holder = Thread {
                ReviewQueueFile.withLock(storyboardDir) {
                    lockAcquired.countDown()
                    releaseLock.await(5, TimeUnit.SECONDS)
                }
            }
            holder.start()
            assertTrue(lockAcquired.await(5, TimeUnit.SECONDS))

            store.deleteComment("rc-drop")
            store.saveConfig(ReviewConfig(conversationId = "conv-drained-on-close"))
            store.close()
            releaseLock.countDown()
            holder.join(5_000)

            withTimeout(5_000) { store.awaitIdle() }

            val persistedComments = json.decodeFromString<List<SlideReviewComment>>(
                Files.readString(store.commentsFile),
            )
            assertEquals(listOf("rc-keep"), persistedComments.map { it.id })
            val persistedConfig = json.decodeFromString<ReviewConfig>(
                Files.readString(store.configFile),
            )
            assertEquals("conv-drained-on-close", persistedConfig.conversationId)
        } finally {
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun loadConfigAsyncDoesNotClobberPendingSaveConfigAndDismissTrashIsNonBlocking() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-config-race-and-trash-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        storeWriteInitialConfig(storyboardDir, "conv-old")
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        try {
            store.awaitReady()
            assertEquals("conv-old", store.config.conversationId)

            // saveConfig followed immediately by loadConfigAsync must not revert to stale disk state.
            store.saveConfig(ReviewConfig(conversationId = "conv-new"))
            val loaded = store.loadConfigAsync()
            assertEquals("conv-new", loaded.conversationId)
            assertEquals("conv-new", store.config.conversationId)
            store.awaitIdle()
            assertEquals("conv-new", store.config.conversationId)

            // dismissTrashItem must not block on held queue lock / IO monitor.
            store.submitComment(sampleComment("rc-trash-1"), dispatchImmediate = false)
            store.submitComment(sampleComment("rc-trash-2"), dispatchImmediate = false)
            store.deleteCommentAsync("rc-trash-1")
            assertEquals(listOf("rc-trash-1"), store.trashedComments.toList().map { it.id })

            val holder = QueueLockHolder(storyboardDir)

            store.deleteComment("rc-trash-2")
            val dismissStart = System.nanoTime()
            store.dismissTrashItem("rc-trash-1")
            val dismissMs = (System.nanoTime() - dismissStart) / 1_000_000.0
            assertTrue(holder.holding, "dismissTrashItem waited for the file lock (${dismissMs}ms)")
            assertTrue(store.trashedComments.toList().none { it.id == "rc-trash-1" })

            holder.release()
            store.awaitIdle()
        } finally {
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun saveConfigDuringInFlightReconcileIsNotClobbered() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-cfg-inflight-race-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val gate = CountDownLatch(1)
        val enteredPathScan = CountDownLatch(1)
        val armed = AtomicBoolean(false)
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { key ->
                if (key == "PATH" && armed.compareAndSet(true, false)) {
                    enteredPathScan.countDown()
                    gate.await(10, TimeUnit.SECONDS)
                }
                null
            },
            systemPropertyProvider = { null },
        )
        try {
            store.awaitReady()

            // Another process (agent/CLI) rewrites review-config.json.
            Files.createDirectories(store.configFile.parent)
            store.configFile.writeText("""{"conversationId":"external-edit"}""" + "\n")
            armed.set(true)
            val reconcile = launch(Dispatchers.Default) { store.reconcileFromDiskAsync() }
            assertTrue(
                enteredPathScan.await(10, TimeUnit.SECONDS),
                "reconcileFromDiskAsync never reached the PATH scan",
            )

            // User saves from the settings UI while reconcile is between its disk read and publish.
            store.saveConfig(ReviewConfig(conversationId = "user-choice"))
            assertEquals("user-choice", store.config.conversationId)

            gate.countDown()
            reconcile.join()
            store.awaitIdle()

            assertEquals("user-choice", store.config.conversationId, "in-memory config must keep the user's save")
            val persisted = json.decodeFromString<ReviewConfig>(Files.readString(store.configFile))
            assertEquals("user-choice", persisted.conversationId, "disk config must keep the user's save")

            // A subsequent reconcile must keep user-choice as well.
            store.reconcileFromDiskAsync()
            assertEquals("user-choice", store.config.conversationId)
        } finally {
            gate.countDown()
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun startWatchingAfterCloseCreatesNoWatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-watch-after-close-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        try {
            store.awaitReady()
            store.closeAndAwait()

            store.startWatching()
            assertFalse(store.isWatcherActive, "startWatching() after close() must not create an active watcher")
            assertFalse(store.isWatcherRegistered, "startWatching() after close() must not register a WatchService")
        } finally {
            store.closeAndAwait()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun closeAndAwaitDrainsQueuedWriteAndRespectsTightTimeoutWhenBlocked() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-close-bound-")
        try {
            // 1. Unblocked queued write drains cleanly within the timeout bound.
            val dir1 = Files.createDirectories(tempDir.resolve("s1/.storyboard"))
            val store1 = ReviewCommentStore(
                storyboardDir = dir1,
                workspaceRoot = tempDir,
                envProvider = { null },
                systemPropertyProvider = { null },
            )
            store1.awaitReady()
            store1.submitComment(sampleComment("rc-1"), dispatchImmediate = false)
            store1.submitComment(sampleComment("rc-2"), dispatchImmediate = false)
            store1.deleteComment("rc-1")
            store1.closeAndAwait(timeoutMs = 5_000L)
            val remaining = json.decodeFromString<List<SlideReviewComment>>(Files.readString(store1.commentsFile))
            assertEquals(listOf("rc-2"), remaining.map { it.id })

            // 2. Blocked queue transaction returns promptly when closeAndAwait timeout expires.
            val dir2 = Files.createDirectories(tempDir.resolve("s2/.storyboard"))
            val store2 = ReviewCommentStore(
                storyboardDir = dir2,
                workspaceRoot = tempDir,
                envProvider = { null },
                systemPropertyProvider = { null },
            )
            store2.awaitReady()
            store2.submitComment(sampleComment("rc-blocked"), dispatchImmediate = false)

            val holder = QueueLockHolder(dir2)

            store2.deleteComment("rc-blocked")
            val startNanos = System.nanoTime()
            store2.closeAndAwait(timeoutMs = 100L)
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            assertTrue(
                holder.holding,
                "closeAndAwait(100ms) must give up while the lock is still held, not wait for it (${elapsedMs}ms)",
            )

            holder.release()
            store2.awaitIdle()
            assertTrue(json.decodeFromString<List<SlideReviewComment>>(Files.readString(store2.commentsFile)).isEmpty())
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun signalDiscardedDuringPauseSetsDirtyFlagAndReconcilesImmediatelyOnResume() = runBlocking {
        val tempDir = Files.createTempDirectory("ciacola-pause-dirty-resume-")
        val storyboardDir = Files.createDirectories(tempDir.resolve(".storyboard"))
        val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
        val debouncingStarted = CompletableDeferred<Unit>()
        val allowDebounceFinish = CompletableDeferred<Unit>()
        val reconcileCount = AtomicInteger(0)
        val initialReconcileDone = CompletableDeferred<Unit>()
        val resumedReconcileDone = CompletableDeferred<Long>()
        val armed = AtomicBoolean(false)

        val watcher = ReviewStoryboardWatcher(
            targetDir = storyboardDir,
            watchedFileNames = setOf("review-comments.json"),
            ioDispatcher = ioDispatcher,
            debounceMs = 20L,
            // Far longer than the test runs, so only the dirty flag can reconcile after resume.
            fallbackPollIntervalMs = FALLBACK_NEVER_MS,
            useWatchService = true,
            onDebouncing = {
                if (armed.compareAndSet(true, false)) {
                    debouncingStarted.complete(Unit)
                    allowDebounceFinish.await()
                }
            },
            onReconcile = {
                val n = reconcileCount.incrementAndGet()
                if (n == 1) {
                    initialReconcileDone.complete(Unit)
                } else if (n >= 2 && !resumedReconcileDone.isCompleted) {
                    resumedReconcileDone.complete(System.nanoTime())
                }
            },
        )
        try {
            watcher.start(initiallyPaused = false)
            withTimeout(5_000) { initialReconcileDone.await() }
            withTimeout(5_000) {
                while (!watcher.isRegistered) {
                    delay(5)
                }
            }

            // Trigger a WatchService signal, then pause while the signal is mid-debounce.
            armed.set(true)
            storyboardDir.resolve("review-comments.json").writeText("[]")
            withTimeout(5_000) { debouncingStarted.await() }
            watcher.pause()
            allowDebounceFinish.complete(Unit)

            // Wait past the 20ms debounce window while paused: onReconcile must NOT run.
            delay(80)
            assertEquals(1, reconcileCount.get(), "Reconcile must not run while paused")

            // Resuming without triggerImmediate() must still reconcile via dirtyWhilePaused. The
            // fallback poll cannot fire during the test, so any reconcile here came from the flag.
            val resumeStart = System.nanoTime()
            watcher.resume()
            val observedNanos = withTimeout(60_000) { resumedReconcileDone.await() }
            val resumeMs = (observedNanos - resumeStart) / 1_000_000.0
            println("[E2E-LATENCY] dirtyWhilePaused-resume-reconcile=${"%.2f".format(resumeMs)} ms")
        } finally {
            allowDebounceFinish.complete(Unit)
            watcher.close()
            withTimeout(30_000) { watcher.awaitStopped() }
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun storeWriteInitialConfig(storyboardDir: java.nio.file.Path, convId: String) {
        storyboardDir.resolve("review-config.json").writeText(
            json.encodeToString(ReviewConfig(conversationId = convId)),
        )
    }

    private companion object {
        const val FALLBACK_NEVER_MS: Long = 60L * 60L * 1_000L
    }
}
