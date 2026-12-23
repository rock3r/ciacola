package dev.sebastiano.ciacola.review

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** A comment that cannot be written to disk is reported as not saved, so the composer keeps its text. */
@OptIn(ExperimentalPathApi::class)
class ReviewCommentSaveFailureTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private lateinit var root: Path
    private lateinit var storyboardDir: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("review-save-failure")
        storyboardDir = Files.createDirectories(root.resolve("storyboard"))
    }

    @AfterTest
    fun tearDown() {
        storyboardDir.toFile().setWritable(true)
        reviewStores.closeAll()
        root.deleteRecursively()
    }

    private fun openStore() = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = storyboardDir,
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        ),
    )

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

    @Test
    fun aCommentThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        assertNotNull(store.submitComment(comment("rc-saved"), dispatchImmediate = false))

        // The lock file exists and still opens, but the queue needs a temporary file in this folder.
        check(storyboardDir.toFile().setWritable(false)) { "could not make the test folder read-only" }
        val saved = store.submitComment(comment("rc-lost"), dispatchImmediate = false)

        assertNull(saved, "a failed write must not be reported as a saved comment")
        assertEquals(listOf("rc-saved"), store.comments.map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }

    @Test
    fun aScreenshotThatCannotBeWrittenIsReportedAsNotSaved() = runBlocking {
        val store = openStore()
        // A file where the captures folder should be: creating the folder fails.
        Files.writeString(store.capturesDir, "")

        val saved = store.submitComment(comment("rc-lost"), dispatchImmediate = false, pngBytes = byteArrayOf(1))

        assertNull(saved)
        assertEquals(emptyList(), store.comments.map { it.id })
        assertEquals(ReviewNoticeKind.Failed, store.activityNotice?.kind)
    }
}
