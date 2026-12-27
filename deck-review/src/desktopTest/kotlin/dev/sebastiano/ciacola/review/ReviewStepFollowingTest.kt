package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule

/** Comments stay with their Build Step and their animation when the steps of the slide change. */
class ReviewStepFollowingTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-steps-")
    private val review = openStore()
    private val deck = DeckDocumentStore(deckWith(steps = 3), initialLoad = DeckLoadState.Loaded, validator = { emptyList() })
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

    /** Every step is empty, so their content does not tell them apart. */
    private fun deckWith(steps: Int) = DeckDocument(
        id = "talk",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(steps) { BeatSpec() },
                nodes = listOf(
                    box("a", Build.Enter(beat = 1, effect = "dissolve"), Build.Emphasis(beat = 2, effect = "pulse")),
                    box("b", Build.Enter(beat = 1, effect = "dissolve")),
                ),
            ),
        ),
    )

    private fun comment(id: String, step: Int, animation: ReviewAnimationRef? = null) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = step,
        sceneCount = 1,
        frameCount = deck.document.slides.single().beats.size,
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Shape", label = animation?.displayLabel ?: "Box"),
        note = "note $id",
        createdAt = "2026-12-24T00:00:00Z",
        slideId = "s",
        animation = animation,
    )

    private fun write(vararg comments: SlideReviewComment) = runBlocking {
        for (comment in comments) review.submitComment(comment, dispatchImmediate = false)
        review.awaitIdle()
    }

    private fun edit(transform: (DeckDocument) -> DeckDocument) {
        assertTrue(deck.edit("Edit", transform))
        settle()
    }

    private fun undo() = deck.undo().also { settle() }
    private fun redo() = deck.redo().also { settle() }
    private fun settle() = runBlocking { review.awaitIdle() }

    /** The 0-based step of each comment, in the order they were written. */
    private fun steps() = review.comments.map { it.frameIndex }
    private fun only(id: String) = review.comments.single { it.id == id }

    @Test
    fun aStepAddedBeforeTheCommentMovesItAndTheAgentGetsTheNewNumber() {
        write(comment("rc-1", step = 2))
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }

        assertEquals(listOf(3), steps())
        assertContains(review.formatAgentMessage(review.comments.toList()), "Beat 4/4 (beatIndex=3)")
        val reopened = openStore()
        runBlocking { reopened.awaitIdle() }
        assertEquals(review.comments.toList(), reopened.comments.toList(), "the review file has the new step")

        undo()
        assertEquals(listOf(2), steps())
        assertContains(review.formatAgentMessage(review.comments.toList()), "Beat 3/3 (beatIndex=2)")
        redo()
        assertEquals(listOf(3), steps())
    }

    @Test
    fun aStepAddedAfterTheCommentOnlyChangesTheCount() {
        write(comment("rc-1", step = 1))
        edit { DeckStructureEdits.insertBeat(it, "s", 2, DeckSpecimenRegistry.Empty) }

        assertEquals(listOf(1), steps())
        assertContains(review.formatAgentMessage(review.comments.toList()), "Beat 2/4 (beatIndex=1)")
    }

    @Test
    fun aCommentOnADeletedStepGoesToTheStepBeforeAndUndoBringsItBack() {
        write(comment("rc-0", step = 0), comment("rc-1", step = 1), comment("rc-2", step = 2))
        edit { DeckStructureEdits.deleteBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        assertEquals(listOf(0, 0, 1), steps())

        undo()
        assertEquals(listOf(0, 1, 2), steps(), "each comment is back on its own step")
        redo()
        assertEquals(listOf(0, 0, 1), steps())
    }

    @Test
    fun aCommentWrittenOnAnAddedStepComesBackWithTheStep() {
        edit { DeckStructureEdits.insertBeat(it, "s", 2, DeckSpecimenRegistry.Empty) }
        write(comment("rc-added", step = 2), comment("rc-last", step = 3))

        undo()
        assertEquals(listOf(1, 2), steps())
        redo()
        assertEquals(listOf(2, 3), steps())
    }

    @Test
    fun aSplitStepKeepsItsCommentAndAnAnimationKeepsItsOwn() {
        fun build(nodeId: String, index: Int, beat: Int) =
            ReviewAnimationRef(slideId = "s", nodeId = nodeId, buildIndex = index, beat = beat)
        write(
            comment("rc-step", step = 1),
            comment("rc-last", step = 2),
            comment("rc-b", step = 1, animation = build("b", 0, 1)),
            comment("rc-pulse", step = 2, animation = build("a", 1, 2)),
            comment("rc-header", step = 2, animation = ReviewAnimationRef(ReviewAnimationKind.BuildStep, slideId = "s", beat = 2)),
        )
        val written = review.comments.toList()
        edit { BuildStartEdits.setStart(it, "s", "b", 0, BuildStart.OnClick, DeckSpecimenRegistry.Empty) }

        assertEquals(listOf(1, 3, 2, 3, 3), steps())
        assertEquals(listOf(null, null, 2, 3, 3), review.comments.map { it.animation?.beat })
        assertEquals("Build Step 4", only("rc-header").target.label)
        assertContains(review.formatAgentMessage(listOf(only("rc-header"))), """slides[id="s"].beats[3]""")

        undo()
        assertEquals(written, review.comments.toList())
    }

    @Test
    fun anAnimationCommentFollowsItsBuildWhenAnotherOneIsDeleted() {
        write(comment("rc-pulse", step = 2, animation = ReviewAnimationRef(slideId = "s", nodeId = "a", buildIndex = 1, beat = 2)))
        val written = review.comments.toList()
        edit { DeckStructureEdits.deleteBuild(it, "s", "a", 0) }

        assertContains(review.formatAgentMessage(review.comments.toList()), """nodes[id="a"].builds[0]""")
        undo()
        assertEquals(written, review.comments.toList())
    }

    /** A second move starts where the one before it ends, so its path changes when that one goes or trades places with it. */
    @Test
    fun aCommentOnAMoveFollowsItWhenTheMovesChangePlacesOrOneIsDeleted() {
        fun move(x: Double, y: Double, path: String) = Build.Change(
            beat = 1,
            set = JsonObject(mapOf("frame" to JsonObject(mapOf("x" to JsonPrimitive(x), "y" to JsonPrimitive(y))))),
            path = path,
        )
        edit {
            val right = DeckStructureEdits.addBuildWithIndex(it, "s", "b", move(100.0, 0.0, "M 0 0 L 100 0")).first
            DeckStructureEdits.addBuildWithIndex(right, "s", "b", move(100.0, 100.0, "M 0 0 L 0 100")).first
        }
        fun ref(index: Int) = ReviewAnimationRef(slideId = "s", nodeId = "b", buildIndex = index, beat = 1)
        write(comment("rc-right", step = 1, animation = ref(1)), comment("rc-down", step = 1, animation = ref(2)))
        val written = review.comments.toList()

        edit { DeckStructureEdits.moveBuild(it, "s", "b", 1, 2) }
        assertEquals(listOf<Int?>(2, 1), review.comments.map { it.animation?.buildIndex })
        assertEquals("b · animation 2", only("rc-down").target.label)
        assertContains(review.formatAgentMessage(listOf(only("rc-down"))), """nodes[id="b"].builds[1]""")
        undo()
        assertEquals(written, review.comments.toList())

        edit { DeckStructureEdits.deleteBuild(it, "s", "b", 1) }
        assertEquals(listOf<Int?>(null, 1), review.comments.map { it.animation?.buildIndex })
        undo()
        assertEquals(written, review.comments.toList())
    }

    @Test
    fun aCommentHasTheNewTitleOfItsSlideAndUndoGivesTheOldOne() {
        edit { DeckSlideEdits.setTitle(it, "s", "Old") }
        write(
            comment("rc-1", step = 0).copy(sceneTitle = "Old", sceneHeader = "Old"),
            comment("rc-other", step = 0).copy(sceneTitle = "Old", slideId = "other"),
        )
        val written = review.comments.toList()

        edit { DeckSlideEdits.setTitle(it, "s", "New") }
        assertEquals(listOf("New", "Old"), review.comments.map { it.sceneTitle }, "only on the slide that was renamed")
        assertEquals("New", only("rc-1").sceneHeader)
        undo()
        assertEquals(written, review.comments.toList())
        redo()
        assertEquals("New", only("rc-1").sceneTitle)
    }

    @Test
    fun aCancelledGestureMovesNothing() {
        write(comment("rc-1", step = 2))
        val gesture = checkNotNull(deck.begin("Insert"))
        gesture.update { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        settle()
        assertEquals(listOf(2), steps(), "a preview is not a change yet")
        gesture.cancel()
        settle()
        assertEquals(listOf(2), steps())
    }

    @Test
    fun appliedAndDiscardedCommentsMoveToo() {
        write(comment("rc-applied", step = 2), comment("rc-discarded", step = 2))
        runBlocking {
            review.markCommentAppliedAsync("rc-applied")
            review.deleteCommentAsync("rc-discarded")
        }
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        assertEquals(listOf("rc-applied" to 3), review.comments.map { it.id to it.frameIndex })
        assertEquals(ReviewCommentStatus.Applied, only("rc-applied").status)

        assertTrue(runBlocking { review.restoreComment("rc-discarded") })
        assertEquals(listOf("rc-applied" to 3, "rc-discarded" to 3), review.comments.map { it.id to it.frameIndex })
        assertTrue(review.trashedComments.isEmpty())
    }

    @Test
    fun aChangeOutsideStudioMovesNothingUnlessItBringsAnEarlierVersionBack() {
        write(comment("rc-1", step = 2))
        val written = review.comments.toList()
        deck.applyExternalChange(deckWith(steps = 5))
        settle()
        assertEquals(written, review.comments.toList(), "nobody knows which step is which")
        undo()
        assertEquals(written, review.comments.toList())

        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        assertEquals(listOf(3), steps())
        // The author drops Studio's version for the one in the file, which has the same content as before.
        deck.applyExternalChange(deckWith(steps = 3))
        settle()
        assertEquals(written, review.comments.toList())
    }

    @Test
    fun aMoveThatCouldNotBeSavedIsMadeWithTheNextAction() {
        write(comment("rc-1", step = 2))
        val folder = review.storyboardDir.toFile()
        check(folder.setWritable(false)) { "could not make the test folder read-only" }
        try {
            edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
            assertEquals(ReviewNoticeKind.Failed, review.activityNotice?.kind)
            assertEquals(listOf(2), steps(), "the list shows what the file has")
        } finally {
            folder.setWritable(true)
        }
        write(comment("rc-2", step = 1))
        assertEquals(listOf(3, 1), steps(), "only the comment from before the edit moves")
    }
}
