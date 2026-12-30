package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import org.junit.Rule

/**
 * The deck changes while a comment is being written. The composer stays open for a click in another window,
 * so the timeline in its own window can add and delete Build Steps and animations under it.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewComposerDeckEditsTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-composer-edits-")
    private val coordinator = ReviewStageCoordinator()
    private val review = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve("talk"),
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )
    private val deck = DeckDocumentStore(
        DeckDocument(
            id = "talk",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "a",
                            frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Emphasis(beat = 2, effect = "pulse")),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "next",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(id = "a", frame = FrameSpec(200.0, 0.0, 80.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect)),
                    ),
                ),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
        validator = { emptyList() },
    ).also { it.onDocumentCommitted = review::followDeckChange }
    private lateinit var scope: CoroutineScope

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    private val buildStep = ReviewAnimationRef(kind = ReviewAnimationKind.BuildStep, slideId = "s", beat = 2)
    private val secondAnimation = ReviewAnimationRef(slideId = "s", nodeId = "a", buildIndex = 1, beat = 2, elementLabel = "Box")

    /** "Ask Agent…" in the timeline about [animation], and a note. */
    private fun ComposeUiTest.startComment(animation: ReviewAnimationRef) {
        setContent {
            scope = rememberCoroutineScope()
            // As in Studio, an edit of the deck gives the stage a new storyboard.
            val document = deck.document
            val board = remember(document) {
                Storyboard.build(title = "Edits", decorator = coordinator.stageDecorator) {
                    document.slides.forEach { slide -> scene(frames = slide.beats.indices.toList()) {} }
                }
            }
            val animatic = rememberAnimatic(storyboard = { board })
            val window = rememberSlideReviewWindow(
                animatic = animatic,
                store = review,
                stageCoordinator = coordinator,
                slideIdProvider = { document.slides.getOrNull(it)?.id },
            )
            Box(Modifier.size(960.dp, 540.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Easel(animatic) }
            }
        }
        waitForIdle()
        runOnIdle {
            coordinator.openComposerForAnimation(
                scope = scope,
                request = ReviewAnimationRequest(animation, sceneIndex = 0, frameIndex = animation.beat),
                stageShowsStart = false,
            )
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag("ciacola-review-note-input").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("ciacola-review-note-input").performTextInput("placeholder")
        waitForIdle()
    }

    private fun ComposeUiTest.edit(transform: (DeckDocument) -> DeckDocument) {
        runOnIdle { assertTrue(deck.edit("Edit", transform)) }
        waitForIdle()
    }

    private fun ComposeUiTest.queue(): SlideReviewComment {
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { review.comments.size == 1 }
        return review.comments.single().also { assertEquals("placeholder", it.note) }
    }

    @Test
    fun aStepAddedWhileTheAuthorTypesMovesTheComment() = runComposeUiTest {
        startComment(buildStep)
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }

        val saved = queue()
        assertEquals(3, saved.frameIndex, "the comment is on the step it was written for")
        assertEquals(4, saved.frameCount)
        assertEquals("slides[id=\"s\"].beats[3]", saved.animation?.deckPath)
        assertEquals("Build Step 4", saved.target.label)
    }

    @Test
    fun anAnimationDeletedWhileTheAuthorTypesDoesNotMoveTheCommentToAnotherOne() = runComposeUiTest {
        startComment(secondAnimation)
        edit { DeckStructureEdits.deleteBuild(it, "s", "a", 0) }

        val saved = queue()
        assertEquals("slides[id=\"s\"].nodes[id=\"a\"].builds[0]", saved.animation?.deckPath)
        assertEquals("Box · animation 1", saved.target.label)
    }

    @Test
    fun anElementRenamedOnTheNextSlideWhileTheAuthorTypesKeepsTheCommentOnItsMagicMove() = runComposeUiTest {
        startComment(
            ReviewAnimationRef(
                kind = ReviewAnimationKind.Transition,
                slideId = "s",
                nodeId = "a",
                beat = 2,
                elementLabel = "Box",
                toSlideId = "next",
                nodeSlideId = "next",
            ),
        )
        edit { NodeKeyEdits.renameNode(it, "next", "a", "hero") }

        val saved = queue()
        assertEquals("s" to listOf("hero"), saved.slideId to saved.allNodeIds)
        assertEquals("hero", saved.animation?.nodeId)
    }

    @Test
    fun aStepAddedAndUndoneLeavesTheCommentWhereItWas() = runComposeUiTest {
        startComment(buildStep)
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        runOnIdle { deck.undo() }
        waitForIdle()

        val saved = queue()
        assertEquals(2 to 3, saved.frameIndex to saved.frameCount)
        assertEquals(buildStep, saved.animation)
    }

    @Test
    fun aSavedCommentMovesOnlyOnce() = runComposeUiTest {
        startComment(buildStep)
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        queue()
        edit { DeckStructureEdits.insertBeat(it, "s", 1, DeckSpecimenRegistry.Empty) }
        waitUntil(timeoutMillis = 10_000) { review.comments.single().frameIndex != 3 }

        assertEquals(4 to 5, review.comments.single().let { it.frameIndex to it.frameCount })
    }
}
