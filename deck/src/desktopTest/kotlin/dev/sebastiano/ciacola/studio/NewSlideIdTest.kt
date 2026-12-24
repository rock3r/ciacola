package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** A new slide starts without the review comments and hidden problems of a slide that was deleted. */
class NewSlideIdTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root = Files.createTempDirectory("ciacola-new-slide-")
    private val reviews by lazy {
        reviewStores.track(
            ReviewCommentStore(
                storyboardDir = root.resolve("review"),
                workspaceRoot = root,
                envProvider = { null },
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = root.resolve("review-config.json"),
            ),
        )
    }
    private val hidden = InsightsIgnoreStore.forDeckFile(root.resolve("talk.deck.json"))
    private val workspace by lazy {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store, ignoreStore = hidden),
        ).also { it.reviewStore = reviews }
    }

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    private fun commentOn(slideId: String) = runBlocking {
        reviews.submitComment(
            SlideReviewComment(
                id = "on-$slideId",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                stageX = 0f,
                stageY = 0f,
                target = ReviewTargetHit(kind = "Slide", label = "Slide"),
                note = "note",
                createdAt = "2026-12-24T00:00:00Z",
                slideId = slideId,
            ),
            dispatchImmediate = false,
        )
    }

    private fun hideProblemOn(slideId: String) =
        assertTrue(hidden.addIgnore(InsightsIgnoreEntry(rule = "SOME_RULE", scope = InsightsIgnoreScope.Slide, slideId = slideId)))

    /** The ids of two slides made with [create], the first one deleted after [mark]. */
    private fun recreated(mark: (String) -> Unit, create: () -> String?): Pair<String, String> {
        val first = assertNotNull(create())
        mark(first)
        assertTrue(workspace.deleteSlide(first))
        return first to assertNotNull(create())
    }

    @Test
    fun anInsertedSlideDoesNotTakeTheIdOfADeletedSlideWithComments() {
        assertEquals("slide-1" to "slide-2", recreated(::commentOn) { workspace.insertSlide() })
    }

    @Test
    fun aDuplicateDoesNotTakeTheIdOfADeletedCopyWithComments() {
        val source = workspace.store.document.slides.first { !it.skipped }.id
        assertEquals("$source-copy" to "$source-copy-2", recreated(::commentOn) { workspace.duplicateSlide(source) })
    }

    @Test
    fun aNewSlideDoesNotTakeTheIdOfADeletedSlideWithHiddenProblems() {
        assertEquals("slide-1" to "slide-2", recreated(::hideProblemOn) { workspace.insertSlide() })
    }

    @Test
    fun undoingADeletionBringsTheSlideBackWithItsIdAndComments() {
        val id = assertNotNull(workspace.insertSlide())
        commentOn(id)
        assertTrue(workspace.deleteSlide(id))
        workspace.undo()
        assertTrue(workspace.store.document.slides.any { it.id == id })
        assertEquals(listOf<String?>(id), reviews.comments.map { it.slideId })
    }
}
