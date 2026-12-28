package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.review.ReviewClaims
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class DeckReviewCliTest {

    private val json = Json { encodeDefaults = true }

    private fun comment(
        id: String,
        note: String = "note for $id",
        status: ReviewCommentStatus = ReviewCommentStatus.Queued,
        slideId: String? = "title",
        nodeId: String? = "title:role",
        snippet: String = "Senior Android Engineer",
    ) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 17,
        frameCount = 1,
        sceneTitle = "Title",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = snippet, textSnippet = snippet),
        note = note,
        status = status,
        createdAt = "2026-11-24T10:00:00Z",
        slideId = slideId,
        nodeId = nodeId,
    )

    private fun writeComments(dir: Path, vararg comments: SlideReviewComment): Path {
        Files.createDirectories(dir)
        val file = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        Files.writeString(file, json.encodeToString(comments.toList()))
        return file
    }

    @Test
    fun queuedAndFailedCommentsAreStillWaitingOnAnAgentButAppliedAndApplyingAreNot() {
        val all = listOf(
            comment("a"),
            comment("b", status = ReviewCommentStatus.Applying),
            comment("c", status = ReviewCommentStatus.Applied),
            comment("d", status = ReviewCommentStatus.Failed),
            comment("e"),
        )

        // 'd' failed to deliver: the author still wants it done, and the UI still shows it open.
        assertEquals(listOf("a", "d", "e"), DeckReviewCli.pendingComments(all, emptySet()).map { it.id })
        assertEquals(listOf("d", "e"), DeckReviewCli.pendingComments(all, setOf("a")).map { it.id })
        assertTrue(DeckReviewCli.pendingComments(all, setOf("a", "d", "e")).isEmpty())
    }

    @Test
    fun aCommentWhoseLivePushFailedIsHandedOverOnceNotOnEveryCall() {
        val dir = Files.createTempDirectory("review-cli")
        // Exactly the shape Send leaves behind with no backend installed.
        val commentsFile = writeComments(
            dir,
            comment("rc-failed", note = "delete this", status = ReviewCommentStatus.Failed),
        )
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)

        val first = mutableListOf<String>()
        var now = 0L
        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runWait(commentsFile, takenFile, 5_000L, 1_000L, first::add, { false }, { now }, { now += it }),
        )
        assertTrue(first.single().contains("delete this"))

        val second = mutableListOf<String>()
        now = 0L
        assertEquals(
            DeckReviewCli.EXIT_TIMEOUT,
            DeckReviewCli.runWait(commentsFile, takenFile, 5_000L, 1_000L, second::add, { false }, { now }, { now += it }),
        )
        assertTrue(second.isEmpty())
    }

    @Test
    fun aQueueThatDoesNotExistYetIsSimplyEmpty() {
        val dir = Files.createTempDirectory("review-cli")
        val missing = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        // An agent may start waiting before the author has written anything. A file that exists
        // but holds nothing is a different matter: see aTruncatedQueueIsNotMistakenForAnEmptyOne.
        assertTrue(DeckReviewCli.readComments(missing).isEmpty())
    }

    @Test
    fun aCorruptQueueIsReportedRatherThanPassedOffAsEmpty() {
        val dir = Files.createTempDirectory("review-cli")
        val file = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        Files.writeString(file, "[{\"id\": \"half")

        // Reading it as "no comments" turns a corrupt file into a wait that never returns, an
        // export that prints [], and a resolve that blames the agent for an id the file holds.
        val failure = assertFailsWith<ReviewQueueFile.Unreadable> { DeckReviewCli.readComments(file) }
        assertTrue(failure.message.orEmpty().contains(file.toAbsolutePath().toString()), failure.message)
    }

    @Test
    fun requeueingAlsoHandsBackTheClaimSoTheCommentIsNotStrandedForEver() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        var now = 0L

        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runWait(commentsFile, takenFile, 1_000L, 10L, {}, { false }, { now }, { now += it }),
        )
        assertEquals(setOf("rc-1"), DeckReviewCli.readTaken(takenFile))

        // An agent that cannot act on a note puts it back. Keeping the claim would leave the
        // comment waiting in the UI while every future wait skips it as already taken.
        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-1",
            resolution = "needs a decision from the author",
            status = ReviewCommentStatus.Queued,
            takenFile = takenFile,
            out = {},
        )
        assertTrue(DeckReviewCli.readTaken(takenFile).isEmpty())

        val second = mutableListOf<String>()
        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runWait(commentsFile, takenFile, 1_000L, 10L, second::add, { false }, { now }, { now += it }),
        )
        assertTrue(second.single().contains("rc-1"))
    }

    @Test
    fun resolvingDoesNotEraseACommentQueuedWhileItWasWorking() {
        // The previous version of this test joined the writer before resolving, so it proved
        // nothing about interleaving. Here the writer runs *while* the resolve is in its
        // transaction: it blocks on the lock until the resolve commits, and both survive.
        repeat(25) {
            val dir = Files.createTempDirectory("review-cli-race")
            val commentsFile = writeComments(dir, comment("rc-1"))
            val bothRunning = java.util.concurrent.CyclicBarrier(2)

            val queuesMeanwhile = Thread {
                bothRunning.await()
                ReviewQueueFile.withLock(dir) {
                    val now = DeckReviewCli.readComments(commentsFile)
                    ReviewQueueFile.writeAtomically(
                        commentsFile,
                        DeckReviewCli.encodeComments(now + comment("rc-2")),
                    )
                }
            }
            queuesMeanwhile.start()
            bothRunning.await()
            DeckReviewCli.runResolve(commentsFile, "rc-1", "done", out = {})
            queuesMeanwhile.join()

            val after = DeckReviewCli.readComments(commentsFile)
            assertEquals(setOf("rc-1", "rc-2"), after.map { it.id }.toSet(), "lost a comment on run $it")
            assertEquals(ReviewCommentStatus.Applied, after.single { c -> c.id == "rc-1" }.status)
        }
    }

    @Test
    fun aBatchTheConsumerNeverReceivedIsNotLeftClaimed() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        var now = 0L

        // PrintStream records a broken pipe instead of throwing, so without checking, a batch
        // that went nowhere still counts as delivered and is skipped for ever after.
        val exit = DeckReviewCli.runWait(
            commentsFile, takenFile, 1_000L, 10L, {}, { true }, { now }, { now += it },
        )

        assertEquals(DeckReviewCli.EXIT_IO, exit)
        assertTrue(DeckReviewCli.readTaken(takenFile).isEmpty(), "a batch nobody got must stay unclaimed")
    }

    @Test
    fun aTruncatedQueueIsNotMistakenForAnEmptyOne() {
        val dir = Files.createTempDirectory("review-cli")
        val file = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        Files.writeString(file, "")
        // An empty queue is "[]". Zero bytes is a write that did not finish.
        assertFailsWith<ReviewQueueFile.Unreadable> { DeckReviewCli.readComments(file) }
    }

    @Test
    fun anAgentThatCouldNotActKeepsTheClaimSoTheWaitDoesNotLoop() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        var now = 0L

        DeckReviewCli.runWait(commentsFile, takenFile, 1_000L, 10L, {}, { false }, { now }, { now += it })
        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-1",
            resolution = "could not work out what was meant",
            status = ReviewCommentStatus.Failed,
            takenFile = takenFile,
            out = {},
        )

        // Releasing on `failed` would have the next wait hand the agent back the very comment it
        // just said it could not do, for ever. Only an explicit requeue releases.
        assertEquals(setOf("rc-1"), DeckReviewCli.readTaken(takenFile))
        val second = mutableListOf<String>()
        assertEquals(
            DeckReviewCli.EXIT_TIMEOUT,
            DeckReviewCli.runWait(commentsFile, takenFile, 50L, 10L, second::add, { false }, { now }, { now += it }),
        )
        assertTrue(second.isEmpty())
    }

    @Test
    fun claimsCarryTheTimeTheyWereTakenAndOlderFilesStillLoad() {
        val dir = Files.createTempDirectory("review-cli")
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        DeckReviewCli.claim(takenFile, listOf("rc-1"), java.time.Instant.parse("2026-11-24T10:00:00Z"))
        assertEquals("2026-11-24T10:00:00Z", ReviewClaims.read(takenFile) {}.single().claimedAt)

        // The shape written before claims carried a time still reads, so an existing sidecar does
        // not silently un-claim everything on upgrade.
        Files.writeString(takenFile, """{"takenIds":["rc-9"]}""")
        assertEquals(setOf("rc-9"), DeckReviewCli.readTaken(takenFile))
    }

    @Test
    fun exportOnAnUnknownDeckLeavesNothingBehind() {
        val dir = Files.createTempDirectory("review-cli").resolve("decks").resolve("typo")
        val commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        val printed = mutableListOf<String>()

        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runExport(commentsFile, dir.resolve(DeckReviewCli.TAKEN_FILE_NAME), false, true, printed::add),
        )
        // A read-only command should not create a directory and a lock file to report emptiness.
        assertFalse(Files.exists(dir), "export created $dir")
    }

    @Test
    fun aQueueHandedBackBeforeItsStatusIsNeverQueuedAndClaimedAtOnce() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        DeckReviewCli.claim(takenFile, listOf("rc-1"))

        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-1",
            resolution = "putting it back",
            status = ReviewCommentStatus.Queued,
            takenFile = takenFile,
            out = {},
        )

        // Whatever happens, the pair must never settle on queued-and-claimed: that is stranded.
        val stillClaimed = "rc-1" in DeckReviewCli.readTaken(takenFile)
        val isQueued = DeckReviewCli.readComments(commentsFile).single().status == ReviewCommentStatus.Queued
        assertFalse(stillClaimed && isQueued)
    }

    @Test
    fun aNoteWrittenAcrossLinesStaysOneComment() {
        val formatted = DeckReviewCli.formatComment(
            comment("rc-1").copy(note = "remove the bar\nand tighten the frame"),
        )
        assertEquals(1, formatted.lines().size, formatted)
        assertTrue(formatted.contains("remove the bar and tighten the frame"), formatted)
    }

    @Test
    fun waitingDoesNotSleepPastItsOwnDeadline() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir)
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        var now = 0L
        val slept = mutableListOf<Long>()

        DeckReviewCli.runWait(commentsFile, takenFile, 100L, 1_000L, {}, { false }, { now }, { slept.add(it); now += it })

        // --timeout=100ms must not block for a whole poll interval.
        assertTrue(slept.all { it <= 100L }, "slept for $slept")
        assertEquals(100L, slept.sum())
    }

    @Test
    fun aDeckPathPicksTheSameQueueTheAppWritesTo() {
        // The usage text allows --deck=<id|path>; storyboardDirForDeck sanitizes whatever it gets
        // into one directory name, so a path would otherwise select a queue nothing writes to.
        assertEquals("as-ide-talk", reviewDeckIdFor("as-ide-talk"))
        // A path that does not exist falls back to the file's stem.
        assertEquals("as-ide-talk", reviewDeckIdFor("/Talks/as-ide-talk/as-ide-talk.deck.json"))

        // A real deck file declares its own id, and that is the one the app writes its queue
        // under, so the stem would have picked a directory nothing writes to.
        val dir = Files.createTempDirectory("review-deck-id")
        val deckFile = dir.resolve("conference-keynote.deck.json")
        Files.writeString(
            deckFile,
            """{"format":1,"id":"conf-2026","title":"Keynote 2026","slides":[{"id":"s1"}]}""",
        )
        assertEquals("conf-2026", reviewDeckIdFor(deckFile.toString()))
    }

    @Test
    fun waitReturnsAsSoonAsACommentIsQueuedAndRecordsItTaken() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir)
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        val printed = mutableListOf<String>()

        var now = 0L
        var ticks = 0
        val exit = DeckReviewCli.runWait(
            commentsFile = commentsFile,
            takenFile = takenFile,
            timeoutMillis = 10_000L,
            pollMillis = 1_000L,
            out = printed::add,
            nowMillis = { now },
            sleep = { elapsed ->
                now += elapsed
                ticks++
                // The author queues a comment on the third poll.
                if (ticks == 3) writeComments(dir, comment("rc-1", note = "make this bigger"))
            },
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        assertEquals(1, printed.size)
        assertTrue(printed.single().contains("rc-1"), printed.single())
        assertTrue(printed.single().contains("make this bigger"), printed.single())
        assertEquals(setOf("rc-1"), DeckReviewCli.readTaken(takenFile))
    }

    @Test
    fun waitExitsThreeOnTimeoutAndTakesNothing() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("done", status = ReviewCommentStatus.Applied))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        val printed = mutableListOf<String>()

        var now = 0L
        val exit = DeckReviewCli.runWait(
            commentsFile = commentsFile,
            takenFile = takenFile,
            timeoutMillis = 5_000L,
            pollMillis = 1_000L,
            out = printed::add,
            nowMillis = { now },
            sleep = { now += it },
        )

        assertEquals(DeckReviewCli.EXIT_TIMEOUT, exit)
        assertTrue(printed.isEmpty())
        assertTrue(DeckReviewCli.readTaken(takenFile).isEmpty())
        assertFalse(Files.exists(takenFile))
    }

    @Test
    fun aSecondWaitDoesNotReplayWhatTheFirstOneAlreadyTook() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)

        val first = mutableListOf<String>()
        var now = 0L
        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runWait(
                commentsFile, takenFile, 5_000L, 1_000L, first::add, { false }, { now }, { now += it },
            ),
        )
        assertTrue(first.single().contains("rc-1"))

        // Same queue, nothing new: the second call must block and then time out.
        val second = mutableListOf<String>()
        now = 0L
        assertEquals(
            DeckReviewCli.EXIT_TIMEOUT,
            DeckReviewCli.runWait(
                commentsFile, takenFile, 5_000L, 1_000L, second::add, { false }, { now }, { now += it },
            ),
        )
        assertTrue(second.isEmpty())

        // A genuinely new comment still comes through.
        writeComments(dir, comment("rc-1"), comment("rc-2"))
        val third = mutableListOf<String>()
        now = 0L
        assertEquals(
            DeckReviewCli.EXIT_OK,
            DeckReviewCli.runWait(
                commentsFile, takenFile, 5_000L, 1_000L, third::add, { false }, { now }, { now += it },
            ),
        )
        assertTrue(third.single().contains("rc-2"))
        assertFalse(third.single().contains("rc-1"))
        assertEquals(setOf("rc-1", "rc-2"), DeckReviewCli.readTaken(takenFile))
    }

    @Test
    fun exportPrintsPendingCommentsWithoutTakingThem() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"), comment("rc-2"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        val printed = mutableListOf<String>()

        val exit = DeckReviewCli.runExport(
            commentsFile = commentsFile,
            takenFile = takenFile,
            includeTaken = false,
            jsonOutput = false,
            out = printed::add,
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        assertTrue(printed.single().contains("rc-1"))
        assertTrue(printed.single().contains("rc-2"))
        // Export is a read: a later wait must still deliver them.
        assertTrue(DeckReviewCli.readTaken(takenFile).isEmpty())
    }

    @Test
    fun exportCanIncludeAlreadyTakenCommentsAndEmitJson() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"), comment("rc-2"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        DeckReviewCli.claim(takenFile, listOf("rc-1"))

        val pending = mutableListOf<String>()
        DeckReviewCli.runExport(commentsFile, takenFile, includeTaken = false, jsonOutput = false, out = pending::add)
        assertFalse(pending.single().contains("rc-1"))
        assertTrue(pending.single().contains("rc-2"))

        val everything = mutableListOf<String>()
        DeckReviewCli.runExport(commentsFile, takenFile, includeTaken = true, jsonOutput = true, out = everything::add)
        assertTrue(everything.single().contains("rc-1"))
        assertTrue(everything.single().contains("rc-2"))
        // --json must be parseable, not just printable.
        val parsed = Json { ignoreUnknownKeys = true }
            .decodeFromString<List<SlideReviewComment>>(everything.single())
        assertEquals(listOf("rc-1", "rc-2"), parsed.map { it.id })
    }

    @Test
    fun resolvingWritesTheVerdictBackAndClearsAStaleDeliveryError() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(
            dir,
            comment("rc-1", status = ReviewCommentStatus.Failed),
            comment("rc-2"),
        )
        val printed = mutableListOf<String>()

        val exit = DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-1",
            resolution = "removed the accent bar",
            out = printed::add,
        )

        assertEquals(DeckReviewCli.EXIT_OK, exit)
        val after = DeckReviewCli.readComments(commentsFile)
        val resolved = after.single { it.id == "rc-1" }
        assertEquals(ReviewCommentStatus.Applied, resolved.status)
        assertEquals("removed the accent bar", resolved.resolution)
        // The old failure is not the comment's state any more.
        assertEquals(null, resolved.deliveryError)
        // Everything else is left exactly as it was.
        assertEquals(ReviewCommentStatus.Queued, after.single { it.id == "rc-2" }.status)
        assertEquals(2, after.size)
        assertTrue(printed.single().contains("rc-1"), printed.single())
    }

    @Test
    fun resolvingAnUnknownIdReportsItInsteadOfRewritingTheQueue() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val before = Files.readString(commentsFile)
        val printed = mutableListOf<String>()

        val exit = DeckReviewCli.runResolve(commentsFile, "rc-nope", "done", out = printed::add)

        assertEquals(DeckReviewCli.EXIT_NOT_FOUND, exit)
        assertEquals(before, Files.readString(commentsFile))
        assertTrue(printed.single().contains("rc-nope"), printed.single())
    }

    @Test
    fun resolvingCanAlsoRecordAFailureWithoutDiscardingItsError() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))

        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-1",
            resolution = "could not find the node",
            status = ReviewCommentStatus.Failed,
            out = {},
        )

        val resolved = DeckReviewCli.readComments(commentsFile).single()
        assertEquals(ReviewCommentStatus.Failed, resolved.status)
        assertEquals("could not find the node", resolved.resolution)
    }

    @Test
    fun aResolvedCommentIsNoLongerPendingForAnAgent() {
        val dir = Files.createTempDirectory("review-cli")
        val commentsFile = writeComments(dir, comment("rc-1"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)

        DeckReviewCli.runResolve(commentsFile, "rc-1", "done", out = {})

        var now = 0L
        val printed = mutableListOf<String>()
        assertEquals(
            DeckReviewCli.EXIT_TIMEOUT,
            DeckReviewCli.runWait(commentsFile, takenFile, 3_000L, 1_000L, printed::add, { false }, { now }, { now += it }),
        )
        assertTrue(printed.isEmpty())
    }

    @Test
    fun aFormattedCommentCarriesEnoughToActOn() {
        val line = DeckReviewCli.formatComment(comment("rc-9", note = "wrong job title"))
        assertTrue(line.contains("rc-9"), line)
        assertTrue(line.contains("slide=title"), line)
        assertTrue(line.contains("node=title:role"), line)
        assertTrue(line.contains("Senior Android Engineer"), line)
        assertTrue(line.contains("wrong job title"), line)
        assertTrue("animation=" !in line, "a stage comment names no animation")
    }

    @Test
    fun aFormattedCommentCountsStepsFromZeroLikeTheOtherCommands() {
        for (step in listOf(0, 2)) {
            val line = DeckReviewCli.formatComment(comment("rc-13").copy(frameIndex = step))
            assertTrue(" beatIndex=$step " in line, line)
        }
    }

    @Test
    fun aCommentAboutSeveralElementsNamesEveryNode() {
        val line = DeckReviewCli.formatComment(
            comment("rc-11").copy(
                additionalTargets = listOf(
                    ReviewTargetHit(kind = "Text", label = "Name", nodeId = "title:name"),
                    ReviewTargetHit(kind = "Shape", label = "Bar", nodeId = "title:bar"),
                ),
            ),
        )
        assertTrue("node=title:role nodes=title:role,title:name,title:bar" in line, line)
        assertTrue("nodes=" !in DeckReviewCli.formatComment(comment("rc-12")), "one element names one node")
    }

    @Test
    fun aCommentAboutAnAnimationNamesItsEntryInTheDeckFile() {
        val animation = dev.sebastiano.ciacola.review.ReviewAnimationRef(
            slideId = "title",
            nodeId = "title:role",
            buildIndex = 0,
            beat = 1,
            summary = "enter dissolve · delay 0 ms · duration 300 ms · easing easeOut",
        )
        val line = DeckReviewCli.formatComment(comment("rc-10").copy(animation = animation))
        assertTrue(
            """animation=slides[id="title"].nodes[id="title:role"].builds[0] startsOnBeatIndex=1 (enter dissolve""" in line,
            line,
        )
    }

    @Test
    fun anAgentReportingItCouldNotActTakesTheClaimEvenWithoutAWait() {
        val dir = Files.createTempDirectory("review-cli-failed-claim")
        val commentsFile = writeComments(dir, comment("rc-pushed"))
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)

        // This agent was handed the comment by Send or by a copied prompt, so nothing claimed it.
        // Without a claim, Failed means "the push never arrived": the deck would offer Retry Send
        // and the next wait would hand the comment straight back out.
        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-pushed",
            resolution = "the slide has no such element",
            status = ReviewCommentStatus.Failed,
            takenFile = takenFile,
            out = {},
        )

        assertEquals(setOf("rc-pushed"), DeckReviewCli.readTaken(takenFile) {})
        assertEquals(
            ReviewCommentStatus.Failed,
            DeckReviewCli.readComments(commentsFile).single().status,
        )
    }

    @Test
    fun requeuingFromTheCliDropsAStalePushError() {
        val dir = Files.createTempDirectory("review-cli-requeue")
        val commentsFile = writeComments(
            dir,
            comment("rc-back", status = ReviewCommentStatus.Failed)
                .copy(deliveryError = "agentapi exited with 1"),
        )

        DeckReviewCli.runResolve(
            commentsFile = commentsFile,
            commentId = "rc-back",
            resolution = "",
            status = ReviewCommentStatus.Queued,
            out = {},
        )

        val after = DeckReviewCli.readComments(commentsFile).single()
        assertEquals(ReviewCommentStatus.Queued, after.status)
        // A comment waiting for an agent again must not still show the old delivery error.
        assertEquals(null, after.deliveryError)
    }

    @Test
    fun claimingAFailedCommentPutsItBackToQueuedSoTheDeckSaysWithAnAgent() {
        val dir = Files.createTempDirectory("review-wait-failed")
        val commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        val takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME)
        // A live push that could not be delivered. The comment is still open and is handed over
        // deliberately, but the status has to go, or the deck shows a comment an agent is working
        // on as needing the author's attention, with Release offering it to a second agent.
        Files.writeString(
            commentsFile,
            json.encodeToString(
                listOf(
                    comment("rc-undelivered").copy(
                        status = ReviewCommentStatus.Failed,
                        deliveryError = "agentapi exited with 1",
                    ),
                ),
            ),
        )

        val lines = mutableListOf<String>()
        val code = DeckReviewCli.runWait(
            commentsFile = commentsFile,
            takenFile = takenFile,
            timeoutMillis = 1_000L,
            out = { lines += it },
        )

        assertEquals(DeckReviewCli.EXIT_OK, code)
        assertTrue(lines.single().contains("rc-undelivered"), lines.toString())
        assertEquals(setOf("rc-undelivered"), DeckReviewCli.readTaken(takenFile) {})
        val onDisk = DeckReviewCli.readComments(commentsFile).single()
        assertEquals(ReviewCommentStatus.Queued, onDisk.status)
        assertEquals(null, onDisk.deliveryError)
    }

    @Test
    fun timeoutsAreParsedInEveryUnitTheUsageTextOffers() {
        assertEquals(30 * 60_000L, parseReviewTimeout("30m"))
        assertEquals(45_000L, parseReviewTimeout("45s"))
        assertEquals(2 * 3_600_000L, parseReviewTimeout("2h"))
        // Documented in the usage text and in this file's own KDoc, but "100ms" used to be read
        // as "100m" with the s stripped, which parses as nothing at all.
        assertEquals(100L, parseReviewTimeout("100ms"))
        assertEquals(250L, parseReviewTimeout("250"))
        // A deadline is now plus this: an overflowed product lands in the past, so a wait asked
        // for an absurdly long time would return at once.
        assertFailsWith<IllegalArgumentException> { parseReviewTimeout("9223372036854775807h") }
        assertFailsWith<IllegalStateException> { parseReviewTimeout("soon") }
    }

    @Test
    fun aDeckFileWithoutTheDeckSuffixIsAPathAndAStemFindsTheIdInsideTheFile() {
        // The other commands open any .json file, and the app then names the queue after its stem.
        for (ending in listOf(".json", ".DECK.JSON", ".ciacola")) {
            assertEquals("review-cli-no-such-talk", reviewDeckIdFor("review-cli-no-such-talk$ending"), ending)
        }

        // The other commands also accept the stem of a deck in the decks folder.
        val dir = Files.createTempDirectory("review-deck-stem")
        Files.writeString(
            dir.resolve("conference-keynote.deck.json"),
            """{"format":1,"id":"conf-2026","title":"Keynote 2026","slides":[{"id":"s1"}]}""",
        )
        val previous = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY)
        System.setProperty(DECKS_DIR_SYSTEM_PROPERTY, dir.toString())
        try {
            assertEquals("conf-2026", reviewDeckIdFor("conference-keynote"))
            assertEquals("conf-2026", reviewDeckIdFor("conf-2026"))
        } finally {
            if (previous == null) System.clearProperty(DECKS_DIR_SYSTEM_PROPERTY)
            else System.setProperty(DECKS_DIR_SYSTEM_PROPERTY, previous)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun theLongestTimeoutStillHandsOverACommentQueuedDuringTheWait() {
        val dir = Files.createTempDirectory("review-longest-wait")
        val commentsFile = dir.resolve(DeckReviewCli.COMMENTS_FILE_NAME)
        val lines = mutableListOf<String>()
        var sleeps = 0

        val code = DeckReviewCli.runWait(
            commentsFile = commentsFile,
            takenFile = dir.resolve(DeckReviewCli.TAKEN_FILE_NAME),
            timeoutMillis = parseReviewTimeout("${Long.MAX_VALUE}"),
            out = { lines += it },
            outputFailed = { false },
            sleep = {
                sleeps++
                check(sleeps < 5) { "the wait never looked at the queue again" }
                if (sleeps == 1) writeComments(dir, comment("rc-late"))
            },
        )

        assertEquals(DeckReviewCli.EXIT_OK, code)
        assertTrue(lines.single().contains("rc-late"), lines.toString())
    }
}
