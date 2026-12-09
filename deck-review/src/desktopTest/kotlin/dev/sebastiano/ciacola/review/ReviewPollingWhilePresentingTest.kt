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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Presenting pauses the review store's disk watching, and leaving it refreshes at once. The store runs
 * on a virtual-time test dispatcher in polling mode, so "nothing reloaded while paused" is checked after
 * many poll intervals have passed in virtual time, with no real waiting and no in-flight reload racing
 * the next write (#391). The watcher's own WatchService pause path is covered by ReviewStoreWatcherE2ETest.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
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

    private class VirtualIo {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = StandardTestDispatcher(scheduler)

        /** Runs the store's and watcher's IO work due within [ms] of virtual time. */
        fun advance(ms: Long = 0) {
            scheduler.advanceTimeBy(ms)
            scheduler.runCurrent()
        }
    }

    private fun storeOn(io: VirtualIo, tempDir: Path): ReviewCommentStore = ReviewCommentStore(
        storyboardDir = tempDir.resolve(".storyboard"),
        workspaceRoot = tempDir,
        envProvider = { null },
        systemPropertyProvider = { null },
        ioDispatcher = io.dispatcher,
        watcherFallbackPollIntervalMs = POLL_MS,
        useWatchService = false,
    ).also {
        io.advance()
        runBlocking { it.awaitReady() }
    }

    /** Long enough for many polls: a watcher that was not paused would have reloaded by now. */
    private fun VirtualIo.advancePastSeveralPolls() = advance(POLL_MS * 10)

    @Test
    fun diskAndClaimsWatcherPausesDuringFullscreenAndRefreshesImmediatelyOnExit() = runComposeUiTest {
        mainClock.autoAdvance = false
        val tempDir = Files.createTempDirectory("ciacola-review-poll-fullscreen-")
        val io = VirtualIo()
        val store = storeOn(io, tempDir)
        try {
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
            io.advance()

            // Baseline: normal editing picks up comments written to disk.
            writeCommentsExternally(store.commentsFile, listOf(comment("rc-1")), mtimeBumpMs = 2_000L)
            io.advancePastSeveralPolls()
            assertEquals(listOf("rc-1"), store.comments.toList().map { it.id })

            // Enter fullscreen presenting: watching pauses.
            runOnIdle { fullscreen = true }
            mainClock.advanceTimeByFrame()
            io.advance()

            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-1"), comment("rc-2", "Added while presenting")),
                mtimeBumpMs = 4_000L,
            )
            writeClaimsExternally(store.claimsFile, listOf("rc-1"), mtimeBumpMs = 4_000L)
            io.advancePastSeveralPolls()
            assertEquals(listOf("rc-1"), store.comments.toList().map { it.id }, "Comments must not reload while fullscreen presenting")
            assertTrue(store.claimedIds.isEmpty(), "Claims must not reload while fullscreen presenting")

            // Exit fullscreen presenting: an immediate refresh catches up, before any poll is due.
            runOnIdle { fullscreen = false }
            mainClock.advanceTimeByFrame()
            io.advance()
            assertEquals(listOf("rc-1", "rc-2"), store.comments.toList().map { it.id })
            assertEquals(listOf("rc-1"), store.claimedIds.toList())

            // Watching resumes normally after presenting.
            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-1"), comment("rc-2"), comment("rc-3")),
                mtimeBumpMs = 6_000L,
            )
            io.advancePastSeveralPolls()
            assertEquals(listOf("rc-1", "rc-2", "rc-3"), store.comments.toList().map { it.id })
        } finally {
            store.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun diskWatcherPausesForWindowedPresentLocalAndCoordinatorAudienceProvider() = runComposeUiTest {
        mainClock.autoAdvance = false
        val tempDir = Files.createTempDirectory("ciacola-review-poll-audience-")
        val io = VirtualIo()
        val store = storeOn(io, tempDir)
        try {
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
            io.advance()

            // 1. Windowed Present mode (LocalAudiencePresenting = true) pauses watching.
            runOnIdle { audienceLocal = true }
            mainClock.advanceTimeByFrame()
            io.advance()
            writeCommentsExternally(store.commentsFile, listOf(comment("rc-windowed")), mtimeBumpMs = 2_000L)
            io.advancePastSeveralPolls()
            assertTrue(store.comments.isEmpty(), "Watcher must stay paused while LocalAudiencePresenting is true")

            runOnIdle { audienceLocal = false }
            mainClock.advanceTimeByFrame()
            io.advance()
            assertEquals(listOf("rc-windowed"), store.comments.toList().map { it.id })

            // 2. The host reporting the stage in front of an audience (coordinator.isAudiencePresentingProvider) also pauses watching.
            runOnIdle { presenterOpen = true }
            mainClock.advanceTimeByFrame()
            io.advance()
            writeCommentsExternally(
                store.commentsFile,
                listOf(comment("rc-windowed"), comment("rc-presenter")),
                mtimeBumpMs = 4_000L,
            )
            writeClaimsExternally(store.claimsFile, listOf("rc-presenter"), mtimeBumpMs = 4_000L)
            io.advancePastSeveralPolls()
            assertEquals(listOf("rc-windowed"), store.comments.toList().map { it.id }, "Watcher must stay paused while the stage is in front of an audience")
            assertTrue(store.claimedIds.isEmpty())

            // Leaving the audience view triggers an immediate refresh.
            runOnIdle { presenterOpen = false }
            mainClock.advanceTimeByFrame()
            io.advance()
            assertEquals(listOf("rc-windowed", "rc-presenter"), store.comments.toList().map { it.id })
            assertEquals(listOf("rc-presenter"), store.claimedIds.toList())
        } finally {
            store.close()
            tempDir.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val POLL_MS = 100L
    }
}
