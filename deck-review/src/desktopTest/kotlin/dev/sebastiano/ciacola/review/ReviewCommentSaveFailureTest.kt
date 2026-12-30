package dev.sebastiano.ciacola.review

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule

@OptIn(ExperimentalPathApi::class)
class ReviewCommentSaveFailureTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("review-save-failure")
    }

    @AfterTest
    fun tearDown() {
        restoreWritable(root)
        reviewStores.closeAll()
        root.deleteRecursively()
    }

    private fun restoreWritable(dir: Path) {
        if (!Files.exists(dir)) return
        runCatching {
            Files.walk(dir).use { stream ->
                stream.forEach { path ->
                    if (Files.isDirectory(path)) {
                        path.toFile().setWritable(true, false)
                    }
                }
            }
        }
        dir.toFile().setWritable(true, false)
    }

    private fun blockWrites(dir: Path) {
        assertTrue(dir.toFile().setWritable(false, false), "could not make $dir read-only")
        assertFalse(Files.isWritable(dir), "expected $dir to be read-only")
    }

    private fun unblockWrites(dir: Path) {
        assertTrue(dir.toFile().setWritable(true, false), "could not restore write permission on $dir")
    }

    private fun openStore(
        dir: Path = root,
        bin: Path? = null,
        conversationId: String = "conv-1",
    ): ReviewCommentStore {
        Files.createDirectories(dir)
        val env = buildMap {
            put("CIACOLA_CONVERSATION_ID", conversationId)
            if (bin != null) put("CIACOLA_AGENTAPI_BIN", bin.toString())
        }
        val store = ReviewCommentStore(
            storyboardDir = dir,
            workspaceRoot = dir,
            envProvider = env::get,
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        )
        reviewStores.track(store)
        return store
    }

    private fun comment(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide",
        sceneHeader = "",
        themePreset = "KeynoteLight",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "text", label = "Title"),
        note = "note $id",
        createdAt = "2026-11-24T00:00:00Z",
    )

    private fun writeScript(name: String, body: String): Path {
        val script = root.resolve(name)
        Files.writeString(script, "#!/bin/sh\n$body\n")
        assertTrue(script.toFile().setExecutable(true), "could not mark $script executable")
        return script
    }

    private fun ReviewCommentStore.onDisk(): List<SlideReviewComment> {
        if (!Files.exists(commentsFile)) return emptyList()
        return json.decodeFromString<List<SlideReviewComment>>(Files.readString(commentsFile))
    }

    private fun awaitFile(path: Path, timeoutMs: Long = 5_000L) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!Files.exists(path)) {
            check(System.nanoTime() < deadline) { "timed out waiting for $path" }
            Thread.sleep(5)
        }
    }

    private fun awaitThreadInQueueLock(excludeThread: Thread, timeoutMs: Long = 5_000L) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val waiting = Thread.getAllStackTraces().entries.any { (thread, frames) ->
                thread !== excludeThread && frames.any { frame ->
                    frame.className.contains("ReviewQueueFile") && frame.methodName.startsWith("withLock")
                }
            }
            if (waiting) return
            check(System.nanoTime() < deadline) { "timed out waiting for coroutine to enter ReviewQueueFile.withLock" }
            Thread.sleep(2)
        }
    }

    @Test
    fun aCommentThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-saved"), dispatchImmediate = false))
        blockWrites(root)

        val result = store.submitComment(comment("rc-lost"), dispatchImmediate = false)

        assertNull(result)
        assertEquals(listOf("rc-saved"), store.comments.map { it.id })
        assertEquals(listOf("rc-saved"), store.onDisk().map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }

    @Test
    fun aScreenshotThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        store.awaitReady()
        Files.writeString(store.capturesDir, "not a directory")

        val result = store.submitComment(comment("rc-lost"), dispatchImmediate = false, pngBytes = byteArrayOf(1))

        assertNull(result)
        assertTrue(store.comments.isEmpty())
        assertTrue(store.onDisk().isEmpty())
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }

    @Test
    fun aCommentThatCannotBeDiscardedStaysInTheList() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        val diskBefore = Files.readString(store.commentsFile)
        blockWrites(root)

        store.deleteCommentAsync("rc-1")

        assertEquals(diskBefore, Files.readString(store.commentsFile))
        assertEquals(listOf("rc-1"), store.comments.map { it.id })
        assertTrue(store.trashedComments.isEmpty())
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not discard the comment", store.activityNotice?.title)
    }

    @Test
    fun aCommentThatCannotBeMarkedAppliedKeepsItsStatus() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        blockWrites(root)

        store.markCommentAppliedAsync("rc-1")

        assertEquals(ReviewCommentStatus.Queued, store.comments.single().status)
        assertEquals(ReviewCommentStatus.Queued, store.onDisk().single().status)
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not mark the comment as applied", store.activityNotice?.title)
    }

    @Test
    fun aFailedWriteLeavesTheCommentWithItsAgent() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        val claim = ReviewClaim("rc-1", claimedAt = "2026-11-24T10:00:00Z")
        ReviewClaims.write(store.claimsFile, listOf(claim))
        store.reloadClaimsAsync()
        blockWrites(root)

        store.markCommentAppliedAsync("rc-1")
        assertEquals(ReviewCommentStatus.Queued, store.onDisk().single().status)
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not mark the comment as applied", store.activityNotice?.title)

        store.deleteCommentAsync("rc-1")
        assertEquals(listOf("rc-1"), store.onDisk().map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not discard the comment", store.activityNotice?.title)

        assertTrue("rc-1" in ReviewClaims.readIds(store.claimsFile))
        assertTrue("rc-1" in store.claimedIds)
    }

    @Test
    fun aCommentThatCannotBeRestoredStaysInTheDiscardedList() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-kept"), dispatchImmediate = false))
        assertNotNull(store.submitComment(comment("rc-gone"), dispatchImmediate = false))
        store.deleteCommentAsync("rc-gone")
        blockWrites(root)

        assertNull(store.restoreLastDeletedAsync())
        assertEquals(listOf("rc-kept"), store.comments.map { it.id })
        assertEquals(listOf("rc-kept"), store.onDisk().map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not restore the comment", store.activityNotice?.title)

        store.dismissNotice(assertNotNull(store.activityNotice).id)
        assertFalse(store.restoreComment("rc-gone"))
        assertEquals(listOf("rc-kept"), store.comments.map { it.id })
        assertEquals(listOf("rc-kept"), store.onDisk().map { it.id })
        assertEquals(listOf("rc-gone"), store.trashedComments.map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not restore the comment", store.activityNotice?.title)

        unblockWrites(root)
        assertEquals("rc-gone", store.restoreLastDeletedAsync()?.id)
        assertEquals(listOf("rc-kept", "rc-gone"), store.onDisk().map { it.id })
        assertTrue(store.trashedComments.isEmpty())
    }

    @Test
    fun retryDoesNotSendACommentThatCannotBeMarkedAsSent() = runBlocking {
        val sent = root.resolve("sent")
        val script = writeScript("agent-retry.sh", "touch '$sent'")
        val store = openStore(bin = script)
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        blockWrites(root)

        store.retryComment("rc-1")

        assertEquals(ReviewCommentStatus.Queued, store.comments.single().status)
        assertEquals(ReviewCommentStatus.Queued, store.onDisk().single().status)
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not send the comment to the agent", store.activityNotice?.title)
        assertFalse(Files.exists(sent))
    }

    @Test
    fun sendNowDoesNotSendCommentsThatCannotBeMarkedAsSent() = runBlocking {
        val sent = root.resolve("sent")
        val script = writeScript("agent-flush.sh", "touch '$sent'")
        val store = openStore(bin = script)
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        assertNotNull(store.submitComment(comment("rc-2"), dispatchImmediate = false))
        blockWrites(root)

        val dispatched = store.flushQueued()

        assertEquals(0, dispatched)
        assertTrue(store.comments.all { it.status == ReviewCommentStatus.Queued })
        assertTrue(store.onDisk().all { it.status == ReviewCommentStatus.Queued })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not send the comments to the agent", store.activityNotice?.title)
        assertFalse(Files.exists(sent))
    }

    @Test
    fun aFailedSendThatCannotBeSavedTellsTheAuthorToSendAgain() = runBlocking {
        val script = writeScript("agent-lockdown.sh", "chmod a-w '$root'\nexit 1")
        val store = openStore(bin = script)

        val returned = store.submitComment(comment("rc-1"), dispatchImmediate = true)

        assertEquals(ReviewCommentStatus.Applying, returned?.status)
        assertEquals(ReviewCommentStatus.Applying, store.comments.single().status)
        assertEquals(ReviewCommentStatus.Applying, store.onDisk().single().status)
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals(sendFailureNotSavedNotice(count = 1).second, store.activityNotice?.detail)
    }

    @Test
    fun aCommentThatCannotBeTakenBackStaysWithItsAgent() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        ReviewClaims.write(store.claimsFile, listOf(ReviewClaim("rc-1", claimedAt = "2026-11-24T10:00:00Z")))
        store.reloadClaimsAsync()
        blockWrites(root)

        store.releaseClaim("rc-1")

        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not take the comment back from the agent", store.activityNotice?.title)
        assertTrue("rc-1" in ReviewClaims.readIds(store.claimsFile))
        assertTrue("rc-1" in store.claimedIds)
    }

    @Test
    fun aFolderThatCannotHoldTheLockFileIsReportedForEachAction() = runBlocking {
        val store = openStore()
        store.awaitReady()
        blockWrites(root)

        assertNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not save the comment", store.activityNotice?.title)

        val cleared = store.clearAppliedCommentsAsync()
        assertEquals(ClearAppliedOutcome.WriteFailed, cleared)
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not clear applied comments", store.activityNotice?.title)
    }

    @Test
    fun aBusyReviewFileIsReportedAsTheActionThatFailed() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        store.queueLockWait = Duration.ofMillis(100)

        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            ReviewQueueFile.withLock(root) {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        holder.start()
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS), "lock holder did not acquire queue lock")
            store.deleteCommentAsync("rc-1")
        } finally {
            release.countDown()
            holder.join(5_000)
        }

        assertEquals(listOf("rc-1"), store.comments.map { it.id })
        assertEquals(listOf("rc-1"), store.onDisk().map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not discard the comment", store.activityNotice?.title)
        assertEquals(queueBusyNotice("").second, store.activityNotice?.detail)
    }

    @Test
    fun retryDoesNotReopenACommentTheAgentHasApplied() = runBlocking {
        val sent = root.resolve("sent")
        val script = writeScript("agent-applied.sh", "touch '$sent'")
        val store = openStore(bin = script)
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))
        store.markCommentAppliedAsync("rc-1")

        store.retryComment("rc-1")

        assertEquals(ReviewCommentStatus.Applied, store.comments.single().status)
        assertEquals(ReviewCommentStatus.Applied, store.onDisk().single().status)
        assertFalse(Files.exists(sent))
    }

    @Test
    fun aSendThatFailsAfterItsScopeEndedIsStillRecorded() = runBlocking {
        val started = root.resolve("started")
        val release = root.resolve("release")
        val script = writeScript(
            "agent-fail-after-cancel.sh",
            "touch '$started'\nwhile [ ! -e '$release' ]; do sleep 0.01; done\nexit 1",
        )
        val store = openStore(bin = script)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val click = scope.launch {
            store.submitComment(comment("rc-1"), dispatchImmediate = true)
        }
        try {
            awaitFile(started)
            click.cancel()
        } finally {
            Files.writeString(release, "")
            click.join()
            scope.cancel()
        }

        assertEquals(ReviewCommentStatus.Failed, store.onDisk().single().status)
    }

    @Test
    fun aCommentDiscardedDuringASendThatFailsComesBackAsFailed() = runBlocking {
        val started = root.resolve("started")
        val discarded = root.resolve("discarded")
        val script = writeScript(
            "agent-discard-during-send.sh",
            "touch '$started'\nwhile [ ! -e '$discarded' ]; do sleep 0.01; done\nexit 1",
        )
        val store = openStore(bin = script)
        val send = async(Dispatchers.Default) {
            store.submitComment(comment("rc-1"), dispatchImmediate = true)
        }
        try {
            awaitFile(started)
            store.deleteCommentAsync("rc-1")
            assertTrue(store.onDisk().isEmpty())
        } finally {
            Files.writeString(discarded, "")
            send.await()
        }

        val restored = assertNotNull(store.restoreLastDeletedAsync())
        assertEquals(ReviewCommentStatus.Failed, restored.status)
        assertNotNull(restored.deliveryError)
        assertEquals(listOf(restored), store.onDisk())
        assertEquals(listOf(restored), store.comments.toList())
    }

    @Test
    fun aSendWhoseScopeEndsWhileTheQueueIsBusyStillReachesTheAgent() = runBlocking {
        val sent = root.resolve("sent")
        val script = writeScript("agent-busy-cancel.sh", "touch '$sent'")
        val store = openStore(bin = script)
        store.awaitReady()

        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            ReviewQueueFile.withLock(root) {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        holder.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var click = scope.launch(start = CoroutineStart.LAZY) {}
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS), "lock holder did not acquire queue lock")
            click = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                store.submitComment(comment("rc-1"), dispatchImmediate = true)
            }
            awaitThreadInQueueLock(excludeThread = holder)
            click.cancel()
        } finally {
            release.countDown()
            holder.join(5_000)
            click.join()
            scope.cancel()
        }

        assertEquals(ReviewCommentStatus.Applying, store.onDisk().single().status)
        assertTrue(Files.exists(sent))
    }

    @Test
    fun aSendThatIsStillRunningWhenStudioClosesDoesNotLookSent() = runBlocking {
        val started = root.resolve("started")
        val release = root.resolve("release")
        val script = writeScript(
            "agent-close-during-send.sh",
            "touch '$started'\nwhile [ ! -e '$release' ]; do sleep 0.01; done",
        )
        val store = openStore(bin = script)
        val click = launch(Dispatchers.Default) {
            store.submitComment(comment("rc-1"), dispatchImmediate = true)
        }
        try {
            awaitFile(started)
            store.closeAndAwait(timeoutMs = 50)
            val saved = store.onDisk().single()
            assertEquals(ReviewCommentStatus.Failed, saved.status)
            assertTrue(saved.deliveryError.orEmpty().startsWith("Studio closed before"), saved.deliveryError)
        } finally {
            Files.writeString(release, "")
            click.join()
        }
    }

    @Test
    fun aSendOfTheDeckThatWasOpenBeforeDoesNotLookSentWhenStudioCloses() = runBlocking {
        val leftDir = root.resolve("left-deck")
        val openDir = root.resolve("other-deck")
        val started = root.resolve("started")
        val release = root.resolve("release")
        val script = writeScript(
            "agent-prev-deck-close.sh",
            "touch '$started'\nwhile [ ! -e '$release' ]; do sleep 0.01; done",
        )
        val left = openStore(dir = leftDir, bin = script)
        val click = launch(Dispatchers.Default) {
            left.submitComment(comment("rc-1"), dispatchImmediate = true)
        }
        try {
            awaitFile(started)
            left.close()
            val open = openStore(dir = openDir)
            open.awaitReady()
            open.closeAndAwait(timeoutMs = 50)

            val saved = left.onDisk().single()
            assertEquals(ReviewCommentStatus.Failed, saved.status)
            assertTrue(saved.deliveryError.orEmpty().startsWith("Studio closed before"), saved.deliveryError)
        } finally {
            Files.writeString(release, "")
            click.join()
        }
    }

    @Test
    fun closingStudioWaitsForASendOfTheDeckThatWasOpenBefore() = runBlocking {
        val leftDir = root.resolve("left-deck")
        val openDir = root.resolve("other-deck")
        val started = root.resolve("started")
        val release = root.resolve("release")
        val script = writeScript(
            "agent-prev-deck-wait.sh",
            "touch '$started'\nwhile [ ! -e '$release' ]; do sleep 0.01; done",
        )
        val left = openStore(dir = leftDir, bin = script)
        val click = launch(Dispatchers.Default) {
            left.submitComment(comment("rc-1"), dispatchImmediate = true)
        }
        try {
            awaitFile(started)
            left.close()
            val open = openStore(dir = openDir)
            open.awaitReady()

            val closeWaiter = async(Dispatchers.Default) { open.closeAndAwait(timeoutMs = 10_000) }
            delay(50)
            assertFalse(closeWaiter.isCompleted, "closing Studio should wait for the in-flight send of the previous deck")

            Files.writeString(release, "")
            closeWaiter.await()
            click.join()
            assertEquals(ReviewCommentStatus.Applying, left.onDisk().single().status)
        } finally {
            if (!Files.exists(release)) Files.writeString(release, "")
            click.join()
        }
    }

    @Test
    fun aSecondDamagedReviewFileKeepsTheCopyOfTheFirst() = runBlocking {
        val store = openStore()
        store.awaitReady()

        Files.writeString(store.commentsFile, "[{ first")
        assertNotNull(store.submitComment(comment("rc-0"), dispatchImmediate = false))

        Files.writeString(store.commentsFile, "[{ second one")
        assertNotNull(store.submitComment(comment("rc-1"), dispatchImmediate = false))

        assertEquals("[{ first", Files.readString(root.resolve("review-comments.corrupt.json")))
        assertEquals("[{ second one", Files.readString(root.resolve("review-comments.corrupt-2.json")))
    }

    @Test
    fun anAgentConnectionThatCannotBeSavedIsReported() = runBlocking {
        val store = openStore()
        store.awaitReady()
        Files.writeString(root.resolve("config"), "not a directory")

        store.saveConfigAsync(ReviewConfig(conversationId = "conversation"))

        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
        assertEquals("Could not save the agent connection", store.activityNotice?.title)
    }
}
