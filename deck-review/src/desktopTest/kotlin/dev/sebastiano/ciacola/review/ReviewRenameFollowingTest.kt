package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** Comments stay with their element when it gets another id. */
class ReviewRenameFollowingTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-rename-")
    private val review = openStore()

    /** Slides `s` and `other` both have an element `a`, with a Magic Move between them; `again` is a reprise of `s`. */
    private val written = DeckDocument(
        id = "talk",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(2) { BeatSpec() },
                nodes = listOf(box("a", Build.Enter(beat = 1, effect = "dissolve"), Build.Emphasis(beat = 1, effect = "pulse")), box("b")),
                transition = TransitionSpec(type = TransitionType.MagicMove, elements = mapOf("a" to MagicMoveElementSpec(durationMs = 900))),
            ),
            SlideSpec(id = "other", nodes = listOf(box("a"))),
            SlideSpec(id = "again", reprise = "s"),
        ),
    )
    private val deck = DeckDocumentStore(written, initialLoad = DeckLoadState.Loaded, validator = { emptyList() })
        .also { it.onDocumentCommitted = review::followDeckChange }

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    private fun openStore() = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve("talk"),
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun hit(nodeId: String) = ReviewTargetHit(kind = "Element", label = nodeId, nodeId = nodeId)

    private fun comment(
        id: String,
        nodeId: String,
        vararg others: String,
        slideId: String = "s",
        animation: ReviewAnimationRef? = null,
    ) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = animation?.beat ?: 0,
        sceneCount = 3,
        frameCount = 2,
        stageX = 100f,
        stageY = 100f,
        target = hit(nodeId).let { if (animation == null) it else it.copy(label = animation.displayLabel) },
        additionalTargets = others.map(::hit),
        animation = animation,
        note = "note $id",
        createdAt = "2026-12-24T00:00:00Z",
        slideId = slideId,
        nodeId = nodeId,
    )

    private fun write(vararg comments: SlideReviewComment) = runBlocking {
        for (comment in comments) review.submitComment(comment, dispatchImmediate = false)
        review.awaitIdle()
    }

    private fun rename(from: String, to: String, slideId: String = "s") {
        assertTrue(deck.edit("Rename element id") { NodeKeyEdits.renameNode(it, slideId, from, to) })
        settle()
    }

    private fun undo() = deck.undo().also { settle() }
    private fun redo() = deck.redo().also { settle() }
    private fun settle() = runBlocking { review.awaitIdle() }
    private fun ids() = review.comments.associate { it.id to it.allNodeIds }

    @Test
    fun everyIdInACommentFollowsARenameThroughUndoAndRedo() {
        write(comment("rc-main", "a", "b"), comment("rc-more", "b", "a"))
        val before = review.comments.toList()
        rename("a", "hero")

        assertEquals(mapOf("rc-main" to listOf("hero", "b"), "rc-more" to listOf("b", "hero")), ids())
        assertEquals("hero", review.comments.first().target.nodeId)
        assertEquals("hero", review.comments.first().target.label, "an element without a name is called by its id")
        val message = review.formatAgentMessage(review.comments.toList())
        assertContains(message, "nodeId=hero")
        assertFalse("nodeId=a)" in message, "the agent gets no id that is gone")
        val renamed = review.comments.toList()
        val reopened = openStore()
        runBlocking { reopened.awaitIdle() }
        assertEquals(renamed, reopened.comments.toList(), "the review file has the new id")

        undo()
        assertEquals(before, review.comments.toList())
        redo()
        assertEquals(renamed, review.comments.toList())
    }

    @Test
    fun aCommentOnAnAnimationKeepsItsBuildWhenItsElementIsRenamed() {
        val animation = ReviewAnimationRef(slideId = "s", nodeId = "a", buildIndex = 1, beat = 1)
        write(comment("rc-1", "a", animation = animation))
        rename("a", "hero")

        val moved = review.comments.single()
        assertEquals(animation.copy(nodeId = "hero"), moved.animation)
        assertEquals("hero · animation 2", moved.target.label)
        assertContains(review.formatAgentMessage(listOf(moved)), """nodes[id="hero"].builds[1]""")
    }

    /** As "Ask Agent…" on a bar of the Magic Move from `s` to `other`. [nodeSlideId] is null for an element that leaves. */
    private fun magicMove(nodeSlideId: String?) = ReviewAnimationRef(
        kind = ReviewAnimationKind.Transition,
        slideId = "s",
        nodeId = "a",
        beat = 1,
        elementLabel = "Box",
        toSlideId = "other",
        nodeSlideId = nodeSlideId,
    )

    @Test
    fun aCommentOnAMagicMoveFollowsTheRenameOfTheElementOnTheNextSlide() {
        write(comment("rc-move", "a", animation = magicMove(nodeSlideId = "other")))
        val before = review.comments.toList()
        rename("a", "hero", slideId = "other")

        assertEquals(mapOf("rc-move" to listOf("hero")), ids())
        val moved = review.comments.single()
        assertEquals(magicMove(nodeSlideId = "other").copy(nodeId = "hero"), moved.animation)
        assertEquals("s" to 1, moved.slideId to moved.frameIndex, "the comment stays on the slide that the transition leaves")
        assertContains(review.formatAgentMessage(listOf(moved)), "slideId=s, nodeId=hero, toSlideId=other, nodeSlideId=other")

        undo()
        assertEquals(before, review.comments.toList())
        redo()
        assertEquals(listOf(moved), review.comments.toList())
    }

    @Test
    fun aRenameOnTheSlideThatAMagicMoveLeavesChangesOnlyTheCommentOnTheElementThatLeaves() {
        write(
            comment("rc-arrives", "a", animation = magicMove(nodeSlideId = "other")),
            comment("rc-leaves", "a", animation = magicMove(nodeSlideId = null)),
        )
        rename("a", "hero")
        assertEquals(mapOf("rc-arrives" to listOf("a"), "rc-leaves" to listOf("hero")), ids())
        assertEquals(listOf<String?>("a", "hero"), review.comments.map { it.animation?.nodeId })
        undo()
        assertEquals(mapOf("rc-arrives" to listOf("a"), "rc-leaves" to listOf("a")), ids())

        rename("a", "hero", slideId = "other")
        assertEquals(mapOf("rc-arrives" to listOf("hero"), "rc-leaves" to listOf("a")), ids())
    }

    @Test
    fun aCommentOnAMagicMoveFollowsStepsOfOneSlideAndIdsOfTheOther() {
        write(comment("rc-move", "a", animation = magicMove(nodeSlideId = "other")))
        val before = review.comments.toList()
        rename("a", "hero", slideId = "other")
        assertTrue(deck.edit("Edit") { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) })
        settle()
        assertEquals(mapOf("rc-move" to listOf("hero")), ids())
        assertEquals(2 to 3, review.comments.single().let { it.frameIndex to it.frameCount })

        undo()
        assertEquals(mapOf("rc-move" to listOf("hero")), ids())
        assertEquals(1 to 2, review.comments.single().let { it.frameIndex to it.frameCount })
        undo()
        assertEquals(before, review.comments.toList())
    }

    @Test
    fun onlyTheSlidesThatShowTheElementChange() {
        write(comment("rc-other", "a", slideId = "other"), comment("rc-again", "a", slideId = "again"))
        rename("a", "hero")
        assertEquals(mapOf("rc-other" to listOf("a"), "rc-again" to listOf("hero")), ids())
        undo()
        assertEquals(mapOf("rc-other" to listOf("a"), "rc-again" to listOf("a")), ids())
    }

    @Test
    fun aDiscardedCommentComesBackOnTheRenamedElement() {
        write(comment("rc-1", "a"))
        runBlocking { review.deleteCommentAsync("rc-1") }
        rename("a", "hero")
        assertTrue(runBlocking { review.restoreComment("rc-1") })
        assertEquals(mapOf("rc-1" to listOf("hero")), ids())
    }

    @Test
    fun aCommentWrittenAfterTheRenameFollowsItsUndo() {
        rename("a", "hero")
        write(comment("rc-1", "hero"))
        undo()
        assertEquals(mapOf("rc-1" to listOf("a")), ids())
    }

    @Test
    fun undoLeavesTheCommentOfADeletedElementOnTheIdThatTheRenameTook() {
        write(comment("rc-a", "a"), comment("rc-gone", "gone"))
        rename("a", "gone")
        assertEquals(mapOf("rc-a" to listOf("gone"), "rc-gone" to listOf("gone")), ids())
        undo()
        assertEquals(mapOf("rc-a" to listOf("a"), "rc-gone" to listOf("gone")), ids())
    }

    @Test
    fun aRenameThatCouldNotBeSavedIsMadeWithTheNextAction() {
        write(comment("rc-1", "a"))
        val folder = review.storyboardDir.toFile()
        check(folder.setWritable(false)) { "could not make the test folder read-only" }
        try {
            rename("a", "hero")
            assertEquals(ReviewNoticeKind.Failed, review.activityNotice?.kind)
            assertEquals("hero", deck.document.slides.first().nodes.first().id, "the deck keeps the new id")
            assertEquals(mapOf("rc-1" to listOf("a")), ids(), "the list shows what the file has")
        } finally {
            folder.setWritable(true)
        }
        write(comment("rc-2", "b"))
        assertEquals(mapOf("rc-1" to listOf("hero"), "rc-2" to listOf("b")), ids())
    }
}
