package dev.sebastiano.ciacola.review

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ReviewQueueMergeTest {

    private fun comment(id: String, note: String = "note") = SlideReviewComment(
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
        note = note,
        createdAt = "2026-11-24T00:00:00Z",
    )

    @Test
    fun anotherWritersCommentSurvivesThisWritersChange() {
        // The app knew about A only; an agent added B meanwhile. Writing the app's list wholesale
        // would erase B, which is the whole bug.
        val merged = mergeOntoDisk(
            onDisk = listOf(comment("A"), comment("B")),
            believed = listOf(comment("A")),
            updated = listOf(comment("A", note = "edited")),
        )
        assertEquals(listOf("A", "B"), merged.map { it.id })
        assertEquals("edited", merged.first().note)
    }

    @Test
    fun aDeletedCommentStaysDeletedRatherThanBeingResurrected() {
        // A plain union would bring A back every time the two writers disagree.
        val merged = mergeOntoDisk(
            onDisk = listOf(comment("A"), comment("B")),
            believed = listOf(comment("A"), comment("B")),
            updated = listOf(comment("B")),
        )
        assertEquals(listOf("B"), merged.map { it.id })
    }

    @Test
    fun anotherWritersEditOfACommentThisWriterDidNotTouchIsKept() {
        val merged = mergeOntoDisk(
            onDisk = listOf(comment("A", note = "resolved by the agent")),
            believed = listOf(comment("A")),
            updated = listOf(comment("A"), comment("B")),
        )
        assertEquals(listOf("A", "B"), merged.map { it.id })
        assertEquals("resolved by the agent", merged.first().note)
    }

    @Test
    fun aNewCommentIsAppendedOnce() {
        val merged = mergeOntoDisk(
            onDisk = listOf(comment("A")),
            believed = listOf(comment("A")),
            updated = listOf(comment("A"), comment("B")),
        )
        assertEquals(listOf("A", "B"), merged.map { it.id })
    }

    @Test
    fun aRestoredCommentKeepsItsPlaceAndANewOneGoesBehindAnotherWritersComment() {
        val merged = mergeOntoDisk(
            onDisk = listOf(comment("C"), comment("from the agent")),
            believed = listOf(comment("C")),
            updated = listOf(comment("A"), comment("B"), comment("C"), comment("new")),
        )
        assertEquals(listOf("A", "B", "C", "from the agent", "new"), merged.map { it.id })
    }
}

class ReviewQueueLockTest {

    @Test
    fun aTransactionCanNestWithoutDeadlockingOrThrowing() {
        val dir = java.nio.file.Files.createTempDirectory("review-lock")
        // A FileLock belongs to the process, so a second one on the same file throws even on the
        // thread already holding it. Nesting has to be allowed: the deck's persist runs inside
        // selections that take the lock themselves.
        val reached = ReviewQueueFile.withLock(dir) {
            ReviewQueueFile.withLock(dir) { "inner ran" }
        }
        assertEquals("inner ran", reached)
    }

    @Test
    fun claimsSurviveARoundTripAndAnUnreadableFileReadsAsEmpty() {
        val dir = java.nio.file.Files.createTempDirectory("review-claims")
        val file = dir.resolve(ReviewClaims.FILE_NAME)
        ReviewClaims.write(file, listOf(ReviewClaim("rc-2"), ReviewClaim("rc-1")))
        assertEquals(setOf("rc-1", "rc-2"), ReviewClaims.readIds(file) {})

        java.nio.file.Files.writeString(file, "{ not json")
        // Losing a claim costs a repeat, not a comment, so this one recovers rather than throws.
        assertEquals(emptySet<String>(), ReviewClaims.readIds(file) {})
    }

    @Test
    fun aBoundedWaitHonoursOneDeadlineForBothHalvesOfTheLock() {
        val dir = java.nio.file.Files.createTempDirectory("review-queue-deadline")
        val held = java.util.concurrent.CyclicBarrier(2)
        val finish = java.util.concurrent.CyclicBarrier(2)
        val holder = Thread {
            ReviewQueueFile.withLock(dir) {
                held.await()
                finish.await()
            }
        }
        holder.start()
        held.await()

        // Two deadlines would make the wait at least twice this long, so the check below holds
        // however much a busy machine adds on top: up to a whole timeout more than the wait.
        val timeout = java.time.Duration.ofMillis(2_000)
        val startedAt = System.nanoTime()
        val failure = assertFailsWith<ReviewQueueFile.Busy> {
            ReviewQueueFile.withLock(dir, timeout) { }
        }
        val waitedMillis = (System.nanoTime() - startedAt) / 1_000_000L
        finish.await()
        holder.join()

        // The in-process wait and the file-lock wait used to carry a timeout each, so a caller
        // that asked for five seconds could block for ten and still be told it waited five.
        assertTrue(
            waitedMillis < 2 * timeout.toMillis(),
            "waited ${waitedMillis}ms for a ${timeout.toMillis()}ms deadline",
        )
        assertTrue(failure.message.orEmpty().isNotEmpty())
    }
}
