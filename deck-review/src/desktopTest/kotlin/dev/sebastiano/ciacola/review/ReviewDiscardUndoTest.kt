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
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** Undo of a discarded comment brings it back as it was: the same number, and with the agent that had it. */
@OptIn(ExperimentalPathApi::class)
class ReviewDiscardUndoTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("review-discard-undo")
    }

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.deleteRecursively()
    }

    private suspend fun openStore(vararg ids: String): ReviewCommentStore {
        val store = ReviewCommentStore(
            storyboardDir = root,
            workspaceRoot = root,
            envProvider = { null },
            systemPropertyProvider = { null },
            useWatchService = false,
            configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
        )
        reviewStores.track(store)
        for (id in ids) assertNotNull(store.submitComment(comment(id), dispatchImmediate = false))
        return store
    }

    private fun ReviewCommentStore.assertOrder(vararg ids: String) {
        assertEquals(ids.toList(), comments.map { it.id }, "in the list")
        val saved = json.decodeFromString<List<SlideReviewComment>>(Files.readString(commentsFile))
        assertEquals(ids.toList(), saved.map { it.id }, "in the file")
    }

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
    fun undoPutsACommentBackInItsPlace() = runBlocking {
        val store = openStore("a", "b", "c")
        for (id in listOf("a", "b", "c")) {
            store.deleteCommentAsync(id)
            assertEquals(id, store.restoreLastDeletedAsync()?.id)
            store.assertOrder("a", "b", "c")
        }
    }

    @Test
    fun severalCommentsComeBackInTheirPlacesInAnyOrder() = runBlocking {
        val store = openStore("a", "b", "c", "d")
        for (order in listOf(listOf("a", "b", "c"), listOf("c", "b", "a"), listOf("b", "a", "c"))) {
            for (id in listOf("b", "a", "c")) store.deleteCommentAsync(id)
            for (id in order) assertTrue(store.restoreComment(id))
            store.assertOrder("a", "b", "c", "d")
        }
    }

    @Test
    fun undoGivesACommentBackToTheAgentThatHadIt() = runBlocking {
        val store = openStore("taken", "waiting")
        val claim = ReviewClaim("taken", claimedAt = "2026-11-24T10:00:00Z")
        ReviewClaims.write(store.claimsFile, listOf(claim))
        store.reloadClaims()

        store.deleteCommentAsync("taken")
        store.deleteCommentAsync("waiting")
        assertTrue(store.claimedIds.isEmpty(), "nobody works on a discarded comment")
        assertTrue(ReviewClaims.read(store.claimsFile).isEmpty())

        assertNotNull(store.restoreLastDeletedAsync())
        assertNotNull(store.restoreLastDeletedAsync())
        assertEquals(listOf(claim), ReviewClaims.read(store.claimsFile), "with the time of the first claim")
        assertEquals(listOf("taken"), store.claimedIds.toList())
    }
}
