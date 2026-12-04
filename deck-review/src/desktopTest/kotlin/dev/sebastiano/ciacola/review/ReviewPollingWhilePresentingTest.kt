package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@OptIn(ExperimentalTestApi::class)
class ReviewPollingWhilePresentingTest {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun comment(id: String, note: String = "Check contrast"): SlideReviewComment = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide 1",
        sceneHeader = "Slide 1",
        themePreset = "StageDark",
        stageX = 160f,
        stageY = 120f,
        target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
        note = note,
        status = ReviewCommentStatus.Queued,
        createdAt = "2026-11-27T00:00:00Z",
    )

    private fun writeCommentsExternally(file: Path, comments: List<SlideReviewComment>, mtimeBumpMs: Long) {
        Files.createDirectories(file.parent)
        file.writeText(json.encodeToString(comments))
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + mtimeBumpMs))
    }

    private fun writeClaimsExternally(file: Path, ids: List<String>, mtimeBumpMs: Long) {
        Files.createDirectories(file.parent)
        ReviewClaims.write(file, ids.map { ReviewClaim(id = it) })
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + mtimeBumpMs))
    }

    @Test
    fun diskAndClaimsWatcherPausesDuringFullscreenAndRefreshesImmediatelyOnExit() = runComposeUiTest {
        mainClock.autoAdvance = false
        val tempDir = Files.createTempDirectory("ciacola-review-poll-fullscreen-")
        val storyboardDir = tempDir.resolve(".storyboard")
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        try {
            runBlocking { store.awaitReady() }
            var fullscreen by mutableStateOf(false)

            setContent {
                val coordinator = rememberReviewStageCoordinator()
                val deck = remember {
                    Storyboard.build(title = "ReviewPolling") {
                        scene(frames = listOf(0)) { Text("Slide 1") }
                    }
                }
                val animatic = rememberAnimatic(storyboard = { deck })
                val window = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                )
                CompositionLocalProvider(LocalPresentingFullscreen provides fullscreen) {
                    window.decorator.decorateInTheme(isDark = true) {
                        Box(Modifier.fillMaxSize()) { Easel(animatic) }
                    }
                }
            }
            mainClock.advanceTimeByFrame()

            // Baseline: normal editing observes WatchService events off the UI thread and loads new comments.
            // The store updates its lists from its IO dispatcher. Iterating a live SnapshotStateList while
            // another thread applies a change throws ConcurrentModificationException, so take an immutable
            // copy with toList() before iterating.
            writeCommentsExternally(store.commentsFile, listOf(comment("rc-1")), mtimeBumpMs = 2_000L)
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                store.comments.toList().map { it.id } == listOf("rc-1")
            }

            // Enter fullscreen presenting: watcher pauses.
            runOnIdle { fullscreen = true }
            mainClock.advanceTimeByFrame()

            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-1"), comment("rc-2", "Added while presenting")),
                mtimeBumpMs = 4_000L,
            )
            writeClaimsExternally(store.claimsFile, listOf("rc-1"), mtimeBumpMs = 4_000L)

            // Wait past the 60ms watcher debounce on IO to prove no reload occurs while paused.
            runBlocking(Dispatchers.IO) { delay(200) }
            mainClock.advanceTimeByFrame()
            assertEquals(listOf("rc-1"), store.comments.toList().map { it.id }, "Comments must not reload while fullscreen presenting")
            assertTrue(store.claimedIds.isEmpty(), "Claims must not reload while fullscreen presenting")

            // Exit fullscreen presenting: immediate refresh catches up.
            runOnIdle { fullscreen = false }
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                store.comments.toList().map { it.id } == listOf("rc-1", "rc-2") &&
                    store.claimedIds.toList() == listOf("rc-1")
            }

            // Ongoing WatchService updates resume normally after exiting presenting.
            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-1"), comment("rc-2"), comment("rc-3")),
                mtimeBumpMs = 6_000L,
            )
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                store.comments.toList().map { it.id } == listOf("rc-1", "rc-2", "rc-3")
            }
        } finally {
            store.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun diskWatcherPausesForWindowedPresentLocalAndCoordinatorAudienceProvider() = runComposeUiTest {
        mainClock.autoAdvance = false
        val tempDir = Files.createTempDirectory("ciacola-review-poll-audience-")
        val storyboardDir = tempDir.resolve(".storyboard")
        val store = ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = tempDir,
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        try {
            runBlocking { store.awaitReady() }
            var audienceLocal by mutableStateOf(false)
            var presenterOpen by mutableStateOf(false)
            lateinit var coordinator: ReviewStageCoordinator

            setContent {
                coordinator = rememberReviewStageCoordinator().apply {
                    isAudiencePresentingProvider = { presenterOpen }
                }
                val deck = remember {
                    Storyboard.build(title = "ReviewPollingAudience") {
                        scene(frames = listOf(0)) { Text("Slide 1") }
                    }
                }
                val animatic = rememberAnimatic(storyboard = { deck })
                val window = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = store,
                    stageCoordinator = coordinator,
                )
                CompositionLocalProvider(LocalAudiencePresenting provides audienceLocal) {
                    window.decorator.decorateInTheme(isDark = true) {
                        Box(Modifier.fillMaxSize()) { Easel(animatic) }
                    }
                }
            }
            mainClock.advanceTimeByFrame()

            // 1. Windowed Present mode (LocalAudiencePresenting = true) pauses watching.
            runOnIdle { audienceLocal = true }
            mainClock.advanceTimeByFrame()
            writeCommentsExternally(store.commentsFile, listOf(comment("rc-windowed")), mtimeBumpMs = 2_000L)
            runBlocking(Dispatchers.IO) { delay(200) }
            mainClock.advanceTimeByFrame()
            assertTrue(store.comments.isEmpty(), "Watcher must stay paused while LocalAudiencePresenting is true")

            runOnIdle { audienceLocal = false }
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                store.comments.toList().map { it.id } == listOf("rc-windowed")
            }

            // 2. Presenter View open (coordinator.isAudiencePresentingProvider = true) also pauses watching.
            runOnIdle { presenterOpen = true }
            mainClock.advanceTimeByFrame()
            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-windowed"), comment("rc-presenter")),
                mtimeBumpMs = 4_000L,
            )
            writeClaimsExternally(store.claimsFile, listOf("rc-presenter"), mtimeBumpMs = 4_000L)
            runBlocking(Dispatchers.IO) { delay(200) }
            mainClock.advanceTimeByFrame()
            assertEquals(listOf("rc-windowed"), store.comments.toList().map { it.id }, "Watcher must stay paused while Presenter View is open")
            assertTrue(store.claimedIds.isEmpty())

            // Closing Presenter View triggers an immediate refresh.
            runOnIdle { presenterOpen = false }
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                store.comments.toList().map { it.id } == listOf("rc-windowed", "rc-presenter") &&
                    store.claimedIds.toList() == listOf("rc-presenter")
            }
        } finally {
            store.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}
