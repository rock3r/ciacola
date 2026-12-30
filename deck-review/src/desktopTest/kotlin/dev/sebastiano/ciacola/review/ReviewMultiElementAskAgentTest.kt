package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.Rule

/** "Ask Agent…" about several selected elements opens one composer about all of them. */
class ReviewMultiElementAskAgentTest {

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val bounds = mapOf(
        "s1:title" to Rect(100f, 100f, 500f, 200f),
        "s1:subtitle" to Rect(100f, 300f, 700f, 360f),
        "s1:footer" to Rect(1200f, 900f, 1500f, 960f),
    )

    private fun coordinator() = ReviewStageCoordinator().apply {
        stageFormatSize = IntSize(1920, 1080)
        semanticsHitsSource = { emptyList() }
        fallbackNodeBoundsResolver = { id -> bounds[id] }
    }

    @Test
    fun severalIdsOpenOneComposerAboutAllOfThem() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElements(this, listOf("s1:title", "s1:subtitle", "s1:footer"))) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals("s1:title", pending.target.nodeId, "the primary element stays the comment's target")
        assertEquals(listOf("s1:subtitle", "s1:footer"), pending.additionalTargets.map { it.nodeId })
        assertEquals(StageRectDto(100f, 100f, 1500f, 960f), pending.selectionBounds, "the union of the elements")
        assertEquals(800f, pending.stageX)
        assertEquals(530f, pending.stageY)
        assertEquals(
            listOf(StageRectDto.fromRect(bounds.getValue("s1:title")), StageRectDto.fromRect(bounds.getValue("s1:subtitle")), StageRectDto.fromRect(bounds.getValue("s1:footer"))),
            highlightRectsFor(pending),
            "one outline per element, not the union",
        )
        assertEquals(ReviewComposerEntryPoint.AskAgent, coordinator.composerEntryPoint)
    }

    @Test
    fun oneIdBehavesLikeTheSingleElementComposer() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElements(this, listOf("s1:title", "s1:title"))) }
        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals("s1:title", pending.target.nodeId)
        assertTrue(pending.additionalTargets.isEmpty())
        assertEquals(listOf(StageRectDto.fromRect(bounds.getValue("s1:title"))), highlightRectsFor(pending))
    }

    @Test
    fun noIdsAskAboutTheSlide() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElements(this, emptyList())) }
        val pending = assertNotNull(coordinator.pendingSelection)
        assertNull(pending.target.nodeId)
        assertEquals("Stage", pending.target.kind)
    }

    @Test
    fun anElementWithoutBoundsKeepsItsIdButStaysOutOfTheUnion() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElements(this, listOf("s1:title", "s1:hidden"))) }
        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals(listOf("s1:title", "s1:hidden"), pending.allTargets.map { it.nodeId })
        assertNull(pending.additionalTargets.single().bounds)
        assertEquals(StageRectDto.fromRect(bounds.getValue("s1:title")), pending.selectionBounds)
    }

    @Test
    fun anOpenComposerKeepsItsDraftAndPresentingNeverOpensIt() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForElements(this, listOf("s1:title", "s1:subtitle"))) }
        val open = coordinator.pendingSelection
        runBlocking { assertFalse(coordinator.openComposerForElements(this, listOf("s1:footer", "s1:title"))) }
        assertTrue(open === coordinator.pendingSelection)

        val presenting = coordinator().apply { isAudiencePresentingProvider = { true } }
        runBlocking { assertFalse(presenting.openComposerForElements(this, listOf("s1:title", "s1:subtitle"))) }
        assertNull(presenting.pendingSelection)
    }

    @Test
    fun itOpensWhileATextFieldHasTheKeyboard() {
        val coordinator = coordinator().apply { isExternalTextInputActiveProvider = { true } }
        runBlocking { assertTrue(coordinator.openComposerForElements(this, listOf("s1:title", "s1:subtitle"))) }
        assertEquals(listOf("s1:title", "s1:subtitle"), assertNotNull(coordinator.pendingSelection).allTargets.map { it.nodeId })
    }

    @Test
    fun theComposerCaptionNamesTheElements() {
        val coordinator = coordinator()
        runBlocking { coordinator.openComposerForElements(this, listOf("s1:title", "s1:subtitle", "s1:footer")) }
        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals("3 elements", composerTargetKind(pending))
        assertEquals("s1:title, s1:subtitle, +1", composerQuotePreview(pending))

        val single = pending.copy(additionalTargets = emptyList(), target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Hello"))
        assertEquals("Text", composerTargetKind(single))
        assertEquals("Hello", composerQuotePreview(single))
    }

    @Test
    fun theFeedCaptionNamesTheElements() {
        val comment = multiComment()
        assertEquals("#4 · Build Step 2 · 3 elements: Title, Subtitle, +1", reviewFeedTargetCaption(comment, 4))
        assertEquals(
            "#4 · Build Step 2 · Text · “Hello”",
            reviewFeedTargetCaption(comment.copy(additionalTargets = emptyList()), 4),
        )
    }

    @Test
    fun theAgentMessageListsEveryElementWithItsIdAndDeckPath() {
        val tempRoot = Files.createTempDirectory("review-multi-msg")
        try {
            val store = reviewStores.track(
                ReviewCommentStore(
                    storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard")),
                    workspaceRoot = tempRoot,
                    defaultDeckId = "my-talk",
                    useWatchService = false,
                ),
            )
            val prompt = store.formatAgentMessage(listOf(multiComment()))
            assertTrue("(nodeId=s1:title)" in prompt, prompt)
            assertTrue("this comment is about all 3 elements below" in prompt, prompt)
            for (id in listOf("s1:title", "s1:subtitle", "s1:footer")) {
                assertTrue("(nodeId=$id) at `slides[id=\"s1\"].nodes[id=\"$id\"]`" in prompt, "$id missing:\n$prompt")
            }
            assertTrue("Bounds: [100, 300 -> 700, 360]" in prompt, prompt)

            val single = store.formatAgentMessage(listOf(multiComment().copy(additionalTargets = emptyList())))
            assertFalse("Selected elements" in single, single)
        } finally {
            reviewStores.closeAll()
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun theScreenshotOutlinesEveryElement() {
        val stage = Bitmap().apply { allocN32Pixels(1920, 1080) }
        val png = assertNotNull(
            encodeAnnotatedStagePng(
                stageBitmap = stage.asComposeImageBitmap(),
                stageWidth = 1920f,
                stageHeight = 1080f,
                stageX = 800f,
                stageY = 530f,
                highlightRect = StageRectDto(100f, 100f, 1500f, 960f),
                highlightRects = listOf(StageRectDto(100f, 100f, 500f, 200f), StageRectDto(1200f, 900f, 1500f, 960f)),
            ),
        )
        val decoded = Bitmap.makeFromImage(Image.makeFromEncoded(png))
        // On each element's outline (4 px outside its edge), and not on the union's outline.
        val background = 0xFF0B0D12.toInt()
        assertTrue(decoded.getColor(300, 96) != background, "the first element is outlined")
        assertTrue(decoded.getColor(1350, 964) != background, "the second element is outlined")
        assertEquals(background, decoded.getColor(800, 964), "no union outline between the elements")
    }

    private fun multiComment() = SlideReviewComment(
        id = "rc-multi",
        sceneIndex = 0,
        frameIndex = 1,
        sceneCount = 3,
        frameCount = 2,
        stageX = 800f,
        stageY = 530f,
        selectionBounds = StageRectDto(100f, 100f, 1500f, 960f),
        target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Hello", nodeId = "s1:title"),
        additionalTargets = listOf(
            ReviewTargetHit(kind = "Text", label = "Subtitle", bounds = StageRectDto(100f, 300f, 700f, 360f), nodeId = "s1:subtitle"),
            ReviewTargetHit(kind = "Shape", label = "Footer", nodeId = "s1:footer"),
        ),
        note = "Align these",
        status = ReviewCommentStatus.Queued,
        createdAt = "2026-12-07T10:00:00Z",
        slideId = "s1",
        nodeId = "s1:title",
    )

    @Test
    fun aMultiElementCommentRoundTripsAndOldJsonStillLoads() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val comment = multiComment()
        val decoded = json.decodeFromString<SlideReviewComment>(json.encodeToString(SlideReviewComment.serializer(), comment))
        assertEquals(comment, decoded)
        assertEquals(listOf("s1:title", "s1:subtitle", "s1:footer"), decoded.allNodeIds)

        val legacy = json.decodeFromString<SlideReviewComment>(
            """
            {
              "id": "rc-old", "sceneIndex": 0, "frameIndex": 0, "sceneCount": 1, "frameCount": 1,
              "stageX": 1.0, "stageY": 2.0,
              "target": { "kind": "Text", "label": "Title", "nodeId": "s1:title" },
              "note": "Old note", "createdAt": "2026-11-01T00:00:00Z", "nodeId": "s1:title"
            }
            """.trimIndent(),
        )
        assertTrue(legacy.additionalTargets.isEmpty())
        assertFalse(legacy.isMultiElement)
        assertEquals(listOf("s1:title"), legacy.allNodeIds)
        assertEquals(listOf(legacy.target), legacy.allTargets)

        // A reader that knows only one target (no `additionalTargets` field) still reads the primary.
        val oldReaderJson = Json { ignoreUnknownKeys = true }
        val asOldReader = oldReaderJson.decodeFromString<OneTargetComment>(json.encodeToString(SlideReviewComment.serializer(), comment))
        assertEquals("s1:title", asOldReader.nodeId)
        assertEquals("s1:title", asOldReader.target.nodeId)
    }

    @kotlinx.serialization.Serializable
    private data class OneTargetComment(val id: String, val target: ReviewTargetHit, val nodeId: String? = null)
}
