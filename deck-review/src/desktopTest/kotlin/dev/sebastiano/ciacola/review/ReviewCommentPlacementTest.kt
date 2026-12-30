package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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

    private fun openStore(deck: String, env: Map<String, String> = emptyMap()) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = root.resolve(deck),
            workspaceRoot = root,
            envProvider = env::get,
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

    @Composable
    private fun ReviewedDeck(store: ReviewCommentStore, slideIds: List<String>, steps: Int = 1) {
        scope = rememberCoroutineScope()
        val board = remember(store, slideIds, steps) {
            Storyboard.build(title = "Placement") { slideIds.forEach { _ -> scene(frames = List(steps) { it }) {} } }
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

    private fun openComposer(initialNote: String? = null) {
        coordinator.pendingSelection = PendingReviewSelection(
            stageX = 100f,
            stageY = 100f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            sceneHeader = "",
            stageFormatSize = IntSize(1920, 1080),
            capturedBitmap = null,
            initialNote = initialNote,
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
    fun atTheStartOfATransitionReviewStaysOnTheSlideThatTheStageShows() = runComposeUiTest {
        val store = openStore("talk")
        runBlocking {
            store.submitComment(comment("rc-intro", slideId = "intro").copy(frameIndex = 1, frameCount = 2), dispatchImmediate = false)
            store.submitComment(comment("rc-end", slideId = "end").copy(frameCount = 2), dispatchImmediate = false)
        }
        setContent { ReviewedDeck(store, listOf("intro", "end"), steps = 2) }
        waitForIdle()

        // Where a click on the second slide, or on the transition before it, puts the playhead in the timeline.
        val leaveIntro = animatic.stateDescriptors.first { it.sceneIndex == 0 && it.isBoundaryEnd }.stateIndex
        lateinit var seek: Job
        runOnIdle { seek = scope.launch { animatic.seekToSegment(leaveIntro, 0f) } }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            seek.isCompleted
        }
        waitForIdle()
        assertEquals(Storyboard.Index(0, 1), animatic.presentedIndex, "the stage shows the last step of the first slide")
        assertEquals(Storyboard.Index(1, 0), animatic.targetIndex, "the playhead heads for the second slide")

        assertEquals(listOf("rc-intro"), commentsOnStage(), "the pins are those of the slide on stage")
        val slide = coordinator.currentSlideContextProvider()
        assertEquals(0 to 1, slide.sceneIndex to slide.frameIndex, "a new comment goes to the slide on stage")
        runOnIdle { coordinator.selectedPinCommentId = "rc-intro" }
        waitForIdle()
        assertEquals("rc-intro", coordinator.selectedPinCommentId, "the pin on stage opens")
    }

    @Test
    fun aCommentOnARemovedStepBelongsToTheLastStepOfItsSlide() = runComposeUiTest {
        val store = openStore("talk")
        runBlocking {
            // Written on the third step, before the slide was cut down to two.
            store.submitComment(comment("rc-1", slideId = "end").copy(frameIndex = 2, frameCount = 3), dispatchImmediate = false)
        }
        setContent { ReviewedDeck(store, listOf("intro", "end"), steps = 2) }
        waitForIdle()

        assertEquals(Storyboard.Index(1, 1), window.stageIndexOf(store.comments.single()))
        onNodeWithTag("ciacola-review-card-rc-1").performClick()
        waitUntil(timeoutMillis = 5_000) { animatic.targetIndex == Storyboard.Index(1, 1) }
        waitForIdle()
        assertEquals(listOf("rc-1"), commentsOnStage())
    }

    @Test
    fun theCardNamesTheStepItGoesToAfterAnAgentRemovedSteps() = runComposeUiTest {
        val store = openStore("talk")
        runBlocking {
            store.submitComment(comment("rc-1", slideId = "intro").copy(frameIndex = 2, frameCount = 3), dispatchImmediate = false)
        }
        var steps by mutableStateOf(3)
        setContent { ReviewedDeck(store, listOf("intro", "end"), steps) }
        waitForIdle()
        fun captions(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size
        assertEquals(1, captions("#1 · Build Step 3 · Text"))

        runOnIdle { steps = 2 }
        waitForIdle()

        assertEquals(1, captions("#1 · Build Step 2 · Text"), "the card goes to the second step, the last one there is")
        assertEquals(2, store.comments.single().frameIndex, "the saved comment stays as it is")
    }

    @Test
    fun theAgentGetsAStepThatTheSlideHas() = runComposeUiTest {
        val store = openStore("talk")
        var steps by mutableStateOf(3)
        setContent { ReviewedDeck(store, listOf("intro", "end"), steps) }
        waitForIdle()
        fun message(slideId: String) =
            store.formatAgentMessage(listOf(comment("rc-1", slideId).copy(frameIndex = 2, frameCount = 3)))
        assertContains(message("intro"), "(slideId=intro), Beat 3/3 (beatIndex=2)\n")

        runOnIdle { steps = 2 }
        waitForIdle()
        assertContains(message("intro"), "Beat 2/2 (beatIndex=1), was Beat 3/3 before the slide lost steps\n")
        assertContains(message("deleted"), "Beat 3/3 (beatIndex=2)\n")

        runOnIdle { steps = 4 }
        waitForIdle()
        assertContains(message("intro"), "Beat 3/4 (beatIndex=2)\n")
    }

    @Test
    fun theComposerErrorGoesAwayWhenTheAuthorTypesWhatWasMissing() = runComposeUiTest {
        // A push command, so that the composer shows Send. The test never sends anything to it.
        val command = root.resolve("fake-agentapi.sh").toFile().apply {
            writeText("#!/bin/sh\nexit 0\n")
            setExecutable(true)
        }
        val store = openStore("talk", env = mapOf("CIACOLA_AGENTAPI_BIN" to command.absolutePath))
        setContent { ReviewedDeck(store, listOf("intro")) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag("ciacola-review-send-button").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag("ciacola-review-note-input").performTextInput("placeholder")
        waitForIdle()
        onNodeWithTag("ciacola-review-send-button").performClick()
        waitForIdle()
        val error = hasText("Enter the agent's conversation ID", substring = true)
        assertEquals(1, onAllNodes(error).fetchSemanticsNodes().size, "Send asks for the missing ID")

        onNodeWithTag("ciacola-review-conv-id-input").performTextInput("conv-1")
        waitForIdle()

        assertEquals(0, onAllNodes(error).fetchSemanticsNodes().size, "the ID is there now")
    }

    @Test
    fun queueDoesNotSaveADetectedConversation() = runComposeUiTest {
        val store = openStore("talk", env = mapOf("CIACOLA_CONVERSATION_ID" to "conv-detected"))
        setContent { ReviewedDeck(store, listOf("intro")) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput("placeholder")
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }

        assertEquals("conv-detected", store.effectiveConversationId())
        assertEquals("", store.config.conversationId, "a saved one would get the comments of every later session")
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
    fun otherLineBreaksInACommentAreSavedAsLineFeeds() = runComposeUiTest {
        val store = openStore("talk")
        setContent { ReviewedDeck(store, listOf("intro", "end")) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput("one\r\ntwo\rthree")
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }

        assertEquals("one\ntwo\nthree", store.comments.single().note)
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

    @Test
    fun aDiscardedCommentCanComeBackAfterAnotherDeckWasOpen() = runComposeUiTest {
        val undo = hasText("Undo")
        val first = openStore("first")
        runBlocking {
            for (id in listOf("rc-1", "rc-2")) first.submitComment(comment(id, slideId = "intro"), dispatchImmediate = false)
        }
        var store by mutableStateOf(first)
        setContent { ReviewedDeck(store, listOf("intro", "end")) }
        waitForIdle()
        first.deleteComment("rc-1")
        waitUntil(timeoutMillis = 10_000) { onAllNodes(undo).fetchSemanticsNodes().isNotEmpty() }

        // Studio opens a new store for each deck it switches to, also for one that was open before.
        runOnIdle { store = openStore("second") }
        waitForIdle()
        first.close()
        assertEquals(0, onAllNodes(undo).fetchSemanticsNodes().size, "nothing was discarded in the second deck")

        val reopened = openStore("first")
        runBlocking { reopened.awaitReady() }
        runOnIdle { store = reopened }
        waitForIdle()
        assertEquals(1, onAllNodes(undo).fetchSemanticsNodes().size, "the first deck still offers Undo")
        onNode(undo).performClick()
        waitUntil(timeoutMillis = 10_000) { reopened.comments.size == 2 }
        assertEquals(listOf("rc-1", "rc-2"), reopened.comments.map { it.id }, "back in its place")
    }

    @Test
    fun theAgentGetsTheCurrentNumberOfASlide() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro", "end"))
        setContent { ReviewedDeck(store, slideIds) }
        waitForIdle()

        runOnIdle { slideIds = listOf("new", "intro", "end") }
        waitForIdle()

        fun messageFor(slideId: String?) = store.formatAgentMessage(listOf(comment("rc-1", slideId)))
        assertContains(messageFor("intro"), "Slide: Slide 2/3 (slideId=intro)")
        assertContains(messageFor("deleted"), "Slide: not shown in the deck any more, was Slide 1/2 (slideId=deleted)")
        assertContains(messageFor(null), "Slide: Slide 1/2, Beat 1/1")
    }

    @Test
    fun aNoteThatCouldNotBeSavedComesBackAfterTheNextOne() = runComposeUiTest {
        val store = openStore("talk")
        val folder = Files.createDirectories(store.storyboardDir).toFile()
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread {
            ReviewQueueFile.withLock(store.storyboardDir) {
                held.countDown()
                release.await()
            }
        }
        try {
            held.await()
            setContent { ReviewedDeck(store, listOf("intro", "end")) }
            waitForIdle()
            runOnIdle { openComposer() }
            waitForIdle()
            onNodeWithTag("ciacola-review-note-input").performTextInput("first")
            onNodeWithTag("ciacola-review-queue-button").performClick()
            waitForIdle()

            // The author starts another note while the first one still waits for the review file.
            runOnIdle { openComposer() }
            waitForIdle()
            onNodeWithTag("ciacola-review-note-input").performTextInput("second")
            waitForIdle()
            check(folder.setWritable(false)) { "could not make the test folder read-only" }
        } finally {
            release.countDown()
            holder.join()
        }
        try {
            waitUntil(conditionDescription = "failed notice is posted", timeoutMillis = 10_000) {
                store.activityNotice?.kind == ReviewNoticeKind.Failed
            }
            // The notice comes just before the note is given back.
            waitUntil(conditionDescription = "failed note is returned to drafts", timeoutMillis = 10_000) {
                coordinator.composerDrafts.returned[store.storyboardDir]?.contains("first") == true ||
                    coordinator.composerDraftText == "first"
            }
            waitForIdle()
            assertEquals("second", coordinator.composerDraftText, "the open composer keeps its own text")
        } finally {
            folder.setWritable(true)
        }

        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }
        waitForIdle()

        assertEquals("second", store.comments.single().note)
        assertEquals("first", coordinator.composerDraftText, "the note that was not saved is still there")
    }

    @Test
    fun aFindingOpenedInTheComposerDoesNotReplaceAnUnsentDraft() = runComposeUiTest {
        val store = openStore("talk")
        setContent { ReviewedDeck(store, listOf("intro", "end")) }
        waitForIdle()
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput("my note")
        waitForIdle()
        runOnIdle { coordinator.dismissActivePopups() }
        waitForIdle()

        // What an Alt-click on "Send to Review" does.
        runOnIdle { openComposer(initialNote = "the finding") }
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 1 }
        waitForIdle()

        assertEquals("the finding", store.comments.single().note)
        assertEquals("my note", coordinator.composerDraftText)
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 10_000) { store.comments.size == 2 }
        waitForIdle()

        assertEquals(setOf("the finding", "my note"), store.comments.map { it.note }.toSet())
        assertEquals("", coordinator.composerDraftText, "each note comes back once")
    }

    @Test
    fun aNoteThatComesBackDoesNotReplaceAnUnsentDraft() {
        val open = root.resolve("open")
        val other = root.resolve("other")
        coordinator.showComposerDraftOf(other)
        coordinator.composerDraftText = "draft of the other deck"
        coordinator.showComposerDraftOf(open)
        coordinator.composerDraftText = "draft"

        coordinator.restoreComposerDraft(open, "returned")
        coordinator.restoreComposerDraft(other, "returned to the other deck")

        assertEquals("draft", coordinator.composerDraftText)
        coordinator.clearComposerDraft()
        coordinator.showReturnedNote()
        assertEquals("returned", coordinator.composerDraftText)
        coordinator.showComposerDraftOf(other)
        assertEquals("draft of the other deck", coordinator.composerDraftText)
    }

    /** A deck whose stage goes away when [stageMount] changes, as a rebuild of the slides can do. */
    @Composable
    private fun RebuiltDeck(
        store: ReviewCommentStore,
        slideIds: List<String>,
        stageMount: Int = 0,
        overviewOpen: Boolean = false,
    ) {
        val board = remember(slideIds) {
            Storyboard.build(title = "Rebuilt", decorator = coordinator.stageDecorator + countingDecorator) {
                slideIds.forEach { _ -> scene(frames = listOf(0)) {} }
            }
        }
        animatic = rememberAnimatic(storyboard = { board })
        window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
        CompositionLocalProvider(LocalOverviewOpen provides overviewOpen) {
            Box(Modifier.size(960.dp, 540.dp)) {
                window.decorator.decorateInTheme(isDark = true) {
                    key(stageMount) { Easel(animatic) }
                }
            }
        }
    }

    private var stagesGone = 0
    private val countingDecorator = ContentDecorator { content ->
        DisposableEffect(Unit) { onDispose { stagesGone++ } }
        content()
    }

    private fun ComposeUiTest.writeNote(text: String) {
        runOnIdle { openComposer() }
        waitForIdle()
        onNodeWithTag("ciacola-review-note-input").performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.assertComposerHolds(text: String) {
        assertNotNull(coordinator.pendingSelection, "the composer is open")
        onNodeWithTag("ciacola-review-note-input").assertTextContains(text)
    }

    private fun ComposeUiTest.assertComposerClosed(message: String) {
        assertNull(coordinator.pendingSelection, message)
        assertEquals(0, onAllNodesWithTag("ciacola-review-composer-popup").fetchSemanticsNodes().size, message)
    }

    @Test
    fun aComposerClosedAfterAReloadStaysClosed() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro"))
        setContent { RebuiltDeck(store, slideIds) }
        waitForIdle()
        writeNote("placeholder")

        runOnIdle { slideIds = listOf("intro", "end") }
        waitForIdle()
        assertComposerHolds("placeholder")
        runOnIdle { coordinator.dismissActivePopups() }
        waitForIdle()

        assertEquals(0, stagesGone, "this rebuild keeps the stage")
        assertComposerClosed("the reload must not open it again")
        assertEquals("placeholder", coordinator.composerDraftText, "the note is kept as a draft")
    }

    @Test
    fun aComposerStaysOpenOverTwoReloadsAndThenCloses() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro"))
        setContent { RebuiltDeck(store, slideIds) }
        waitForIdle()
        writeNote("placeholder")

        runOnIdle { slideIds = listOf("intro", "end") }
        waitForIdle()
        assertComposerHolds("placeholder")
        runOnIdle { slideIds = listOf("new", "intro", "end") }
        waitForIdle()
        assertComposerHolds("placeholder")

        runOnIdle { coordinator.dismissActivePopups() }
        waitForIdle()
        assertComposerClosed("neither reload may open it again")
    }

    @Test
    fun aComposerComesBackWhenAReloadTakesTheStageAway() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro"))
        var stageMount by mutableStateOf(0)
        setContent { RebuiltDeck(store, slideIds, stageMount) }
        waitForIdle()
        writeNote("placeholder")

        runOnIdle {
            slideIds = listOf("intro", "end")
            stageMount++
        }
        waitForIdle()
        assertEquals(1, stagesGone, "this rebuild replaces the stage")
        assertComposerHolds("placeholder")

        runOnIdle { coordinator.dismissActivePopups() }
        waitForIdle()
        assertComposerClosed("the author closed it")
    }

    @Test
    fun aComposerComesBackWhenTheStageGoesAwaySomeTimeAfterAReload() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro"))
        var stageMount by mutableStateOf(0)
        setContent { RebuiltDeck(store, slideIds, stageMount) }
        waitForIdle()
        writeNote("placeholder")

        runOnIdle { slideIds = listOf("intro", "end") }
        waitForIdle()
        assertEquals(0, stagesGone)
        runOnIdle { stageMount++ }
        waitForIdle()

        assertEquals(1, stagesGone)
        assertComposerHolds("placeholder")
    }

    @Test
    fun theOverviewClosesAComposerThatWasOpenDuringAReload() = runComposeUiTest {
        val store = openStore("talk")
        var slideIds by mutableStateOf(listOf("intro"))
        var overviewOpen by mutableStateOf(false)
        setContent { RebuiltDeck(store, slideIds, overviewOpen = overviewOpen) }
        waitForIdle()
        writeNote("placeholder")
        runOnIdle { slideIds = listOf("intro", "end") }
        waitForIdle()
        assertComposerHolds("placeholder")

        runOnIdle { overviewOpen = true }
        waitForIdle()

        assertComposerClosed("it must not open over the Overview")
        assertEquals("placeholder", coordinator.composerDraftText)
        assertFalse(coordinator.stageHasFocus, "the stage under the Overview does not take the keyboard")
    }
}
