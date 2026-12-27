package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.review.ReviewAnimationRef
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** A new element starts without the review comments and hidden problems of an element that was deleted. */
@OptIn(ExperimentalTestApi::class)
class NewElementIdTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root = Files.createTempDirectory("ciacola-new-element-")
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

    @AfterTest
    fun tearDown() {
        DocumentElementArrangeOps.clearNodeClipboardForTests()
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    /** A workspace that shows a slide `s1` with one box per id in [boxes]. With [returnSlide], `s3` returns to it. */
    private fun ComposeUiTest.elementsOf(vararg boxes: String, returnSlide: Boolean = false): DocumentElementInspectorController {
        val document = DeckDocument(
            format = 1,
            id = "new-element-ids",
            slides = listOfNotNull(
                SlideSpec(id = "s1", nodes = boxes.map { NodeSpec(id = it, frame = FrameSpec(x = 100.0, y = 100.0, w = 80.0, h = 80.0), shape = ShapePayload(geometry = ShapeGeometry.Rect)) }),
                SlideSpec(id = "s2"),
                SlideSpec(id = "s3", reprise = "s1").takeIf { returnSlide },
            ),
        )
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store, ignoreStore = hidden),
        ).also { it.reviewStore = reviews }
        workspace.elementController.selectLocation("s1", 0)
        setContent { StudioWorkspaceSyncEffects(workspace, activeSlideId = "s1", activeBeatIndex = 0) }
        waitForIdle()
        return workspace.elementController
    }

    private fun commentOn(nodeId: String, vararg others: String, animated: String? = null, slideId: String = "s1") = runBlocking {
        reviews.submitComment(
            SlideReviewComment(
                id = "on-$nodeId",
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                stageX = 0f,
                stageY = 0f,
                target = ReviewTargetHit(kind = "Element", label = nodeId, nodeId = nodeId),
                additionalTargets = others.map { ReviewTargetHit(kind = "Element", label = it, nodeId = it) },
                animation = animated?.let { ReviewAnimationRef(slideId = slideId, nodeId = it, buildIndex = 0) },
                note = "note",
                createdAt = "2026-12-24T00:00:00Z",
                slideId = slideId,
                nodeId = nodeId,
            ),
            dispatchImmediate = false,
        )
    }

    private fun DocumentElementInspectorController.ids() = store.document.slides.first().nodes.map { it.id }

    private fun DocumentElementInspectorController.insertShape() = DocumentElementArrangeOps.insertNode(this, InsertElementKind.Shape)

    private fun DocumentElementInspectorController.delete(id: String) =
        assertTrue(DocumentElementArrangeOps.deleteSelectedNodes(this, setOf(id)))

    private fun DocumentElementInspectorController.paste(): List<String> {
        val before = ids()
        assertTrue(DocumentElementArrangeOps.pasteNodes(this))
        return ids() - before.toSet()
    }

    @Test
    fun anInsertedElementTakesNoIdThatACommentNames() = runComposeUiTest {
        val elements = elementsOf("shape-1", "shape-2", "shape-3")
        commentOn("shape-1", "shape-2", animated = "shape-3")
        commentOn("shape-4", slideId = "s2")
        listOf("shape-1", "shape-2", "shape-3").forEach { elements.delete(it) }
        assertEquals("shape-4", elements.insertShape())
    }

    @Test
    fun anInsertedElementDoesNotTakeAnIdThatACommentOnAReturnSlideNames() = runComposeUiTest {
        val elements = elementsOf("shape-1", returnSlide = true)
        commentOn("shape-1", slideId = "s3")
        elements.delete("shape-1")
        assertEquals("shape-2", elements.insertShape())
    }

    @Test
    fun anInsertedElementDoesNotTakeTheIdOfADeletedElementWithADiscardedComment() = runComposeUiTest {
        val elements = elementsOf("shape-1")
        commentOn("shape-1")
        runBlocking { reviews.deleteCommentAsync("on-shape-1") }
        assertEquals(listOf<String?>("shape-1"), reviews.trashedComments.map { it.nodeId })
        elements.delete("shape-1")
        assertEquals("shape-2", elements.insertShape())
    }

    @Test
    fun anInsertedElementDoesNotTakeTheIdOfADeletedElementWithHiddenProblems() = runComposeUiTest {
        val elements = elementsOf("shape-1")
        assertTrue(hidden.addIgnore(InsightsIgnoreEntry(rule = "SOME_RULE", scope = InsightsIgnoreScope.Element, slideId = "s1", nodeId = "shape-1")))
        elements.delete("shape-1")
        assertEquals("shape-2", elements.insertShape())
    }

    @Test
    fun aDuplicateDoesNotTakeTheIdOfADeletedCopyWithComments() = runComposeUiTest {
        val elements = elementsOf("title", "title-copy")
        commentOn("title-copy")
        elements.delete("title-copy")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(elements, setOf("title")))
        assertEquals(listOf("title", "title-copy-2"), elements.ids())
    }

    @Test
    fun aPastedCopyDoesNotTakeTheIdOfItsDeletedSourceWithComments() = runComposeUiTest {
        val elements = elementsOf("title-copy")
        commentOn("title-copy")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(elements, setOf("title-copy")))
        elements.delete("title-copy")
        assertEquals(listOf("title-copy-2"), elements.paste())
    }

    @Test
    fun onlyTheFirstPasteOfACutElementKeepsItsComments() = runComposeUiTest {
        val elements = elementsOf("title-copy")
        commentOn("title-copy")
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(elements, setOf("title-copy")))
        assertEquals(listOf("title-copy"), elements.paste())
        elements.delete("title-copy")
        assertEquals(listOf("title-copy-2"), elements.paste())
    }

    @Test
    fun elementsCutTogetherAllGetTheirOwnIdsBack() = runComposeUiTest {
        val elements = elementsOf("title", "title-copy")
        commentOn("title-copy")
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(elements, setOf("title", "title-copy")))
        assertEquals(listOf("title", "title-copy"), elements.paste())
    }

    @Test
    fun aCutElementWithCommentsGetsItsIdBackOnlyOnce() = runComposeUiTest {
        val elements = elementsOf("title")
        commentOn("title")
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(elements, setOf("title")))
        assertEquals(listOf("title"), elements.paste())
        assertEquals(listOf("title-copy"), elements.paste())
    }
}
