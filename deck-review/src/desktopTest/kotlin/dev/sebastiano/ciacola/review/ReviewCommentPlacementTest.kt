package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** Comments and drafts stay with the slide and the deck they were written for. */
@OptIn(ExperimentalTestApi::class)
class ReviewCommentPlacementTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-placement-")
    private val coordinator = ReviewStageCoordinator()
    private lateinit var animatic: Animatic
    private lateinit var window: SlideReviewWindow
    private lateinit var scope: CoroutineScope

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    private fun openStore(deck: String) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve(deck),
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

    @Composable
    private fun ReviewedDeck(store: ReviewCommentStore, slideIds: List<String>) {
        scope = rememberCoroutineScope()
        val board = remember(store, slideIds) {
            Storyboard.build(title = "Placement") { slideIds.forEach { _ -> scene(frames = listOf(0)) {} } }
        }
        animatic = rememberAnimatic(storyboard = { board })
        window = rememberSlideReviewWindow(
            animatic = animatic,
            store = store,
            stageCoordinator = coordinator,
            slideIdProvider = { slideIds.getOrNull(it) },
        )
        Row {
            Box(Modifier.size(520.dp, 540.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Easel(animatic) }
            }
            Box(Modifier.size(480.dp, 540.dp)) { window.Content() }
        }
    }

    private fun comment(id: String, slideId: String?) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 2,
        frameCount = 1,
        stageX = 100f,
        stageY = 100f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "note $id",
        createdAt = "2026-12-23T00:00:00Z",
        slideId = slideId,
    )

    private fun openComposer() {
        coordinator.pendingSelection = PendingReviewSelection(
            stageX = 100f,
            stageY = 100f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            sceneHeader = "",
            stageFormatSize = IntSize(1920, 1080),
            capturedBitmap = null,
        )
    }

    private fun commentsOnStage() = coordinator.currentSlideCommentsProvider().map { it.id }

    @Test
    fun aCommentFollowsItsSlideWhenAnotherIsAddedBeforeIt() = runComposeUiTest {
        val store = openStore("talk")
        runBlocking {
            store.submitComment(comment("rc-1", slideId = "intro"), dispatchImmediate = false)
            store.submitComment(comment("rc-gone", slideId = "deleted"), dispatchImmediate = false)
            store.submitComment(comment("rc-no-id", slideId = null), dispatchImmediate = false)
        }
        var slideIds by mutableStateOf(listOf("intro", "end"))
        setContent { ReviewedDeck(store, slideIds) }
        waitForIdle()

        runOnIdle { slideIds = listOf("new", "intro", "end") }
        waitForIdle()
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, 0)) } }
        waitUntil(timeoutMillis = 5_000) { animatic.targetIndex == Storyboard.Index(0, 0) }
        waitForIdle()

        assertEquals(listOf("rc-no-id"), commentsOnStage(), "the new first slide has no comment of its own")
        assertEquals(2, window.slideNumberOf(store.comments.first { it.id == "rc-1" }))
        assertNull(window.stageIndexOf(store.comments.first { it.id == "rc-gone" }), "its slide is not in the deck")

        onNodeWithTag("ciacola-review-card-rc-1").performClick()
        waitUntil(timeoutMillis = 5_000) { animatic.targetIndex == Storyboard.Index(1, 0) }
        waitForIdle()
        assertEquals(listOf("rc-1"), commentsOnStage())
    }

    @Test
    fun aCommentBelongsToTheSlideItsComposerOpenedOn() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro", "end"))
        setContent { ReviewedDeck(store, slideIds) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput("placeholder")

        // An agent adds a slide in front while the author is still typing.
        runOnIdle { slideIds = listOf("new", "intro", "end") }
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }

        assertEquals("intro", store.comments.single().slideId)
    }

    @Test
    fun anUnsentCommentStaysWithItsDeck() = runComposeUiTest {
        val first = openStore("first")
        val second = openStore("second")
        var store by mutableStateOf(first)
        setContent { ReviewedDeck(store, listOf("intro", "end")) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput("placeholder")
        waitForIdle()

        // What Studio does when it switches deck.
        runOnIdle {
            coordinator.dismissActivePopups()
            store = second
        }
        waitForIdle()
        assertNull(coordinator.pendingSelection, "the composer of the first deck must not open again")
        assertEquals("", coordinator.composerDraftText)

        runOnIdle { store = first }
        waitForIdle()
        assertEquals("placeholder", coordinator.composerDraftText, "the note is still there for its own deck")
    }
}
