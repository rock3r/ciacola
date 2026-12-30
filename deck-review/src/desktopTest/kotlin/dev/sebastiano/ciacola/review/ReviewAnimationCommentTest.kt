package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import org.junit.Rule

/** Comments asked from a timeline animation: model, composer, stage pin, feed and agent message. */
class ReviewAnimationCommentTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val buildRef = ReviewAnimationRef(
        kind = ReviewAnimationKind.Build,
        slideId = "s03",
        nodeId = "s03:heading",
        buildIndex = 1,
        buildId = "heading-in",
        beat = 2,
        elementLabel = "Heading",
        summary = "enter fadeMove · delay 120 ms · duration 400 ms · easing easeOut",
    )

    private fun comment(animation: ReviewAnimationRef?, bounds: StageRectDto? = null) = SlideReviewComment(
        id = "rc-anim-1",
        sceneIndex = 2,
        frameIndex = 2,
        sceneCount = 10,
        frameCount = 4,
        stageX = 960f,
        stageY = 540f,
        selectionBounds = bounds,
        target = ReviewTargetHit(kind = "Animation", label = animation?.displayLabel ?: "Heading", nodeId = "s03:heading"),
        note = "Make it slower",
        createdAt = "2026-12-07T10:00:00Z",
        slideId = "s03",
        nodeId = "s03:heading",
        animation = animation,
    )

    @Test
    fun anOldStoredCommentWithoutAnAnimationStillLoads() {
        val tempRoot = Files.createTempDirectory("review-anim-old")
        val storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard"))
        // A comment written before comments could point at an animation: no "animation" key.
        Files.writeString(
            storyboardDir.resolve("review-comments.json"),
            """
            [
              {
                "id": "rc-old-1", "sceneIndex": 1, "frameIndex": 0, "sceneCount": 5, "frameCount": 2,
                "stageX": 100.0, "stageY": 200.0,
                "target": { "kind": "Text", "label": "Title", "nodeId": "s02:title" },
                "note": "Bigger", "status": "queued", "createdAt": "2026-11-01T10:00:00Z",
                "slideId": "s02", "nodeId": "s02:title"
              }
            ]
            """.trimIndent(),
        )
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = storyboardDir, workspaceRoot = tempRoot))
        runBlocking { store.awaitReady() }

        val loaded = store.comments.single()
        assertEquals("rc-old-1", loaded.id)
        assertNull(loaded.animation)
        assertTrue(loaded.hasStagePin, "an old stage comment keeps its pin")
    }

    @Test
    fun anAnimationReferenceRoundTrips() {
        val original = comment(buildRef)
        val decoded = json.decodeFromString<SlideReviewComment>(json.encodeToString(original))
        assertEquals(original, decoded)
        assertEquals(buildRef, decoded.animation)
    }

    @Test
    fun theDeckPathNamesTheExactEntry() {
        assertEquals("""slides[id="s03"].nodes[id="s03:heading"].builds[1]""", buildRef.deckPath)
        assertEquals("Heading · animation 2", buildRef.displayLabel)
    }

    @Test
    fun theAgentMessageNamesTheAnimation() {
        val tempRoot = Files.createTempDirectory("review-anim-msg")
        val storyboardDir = Files.createDirectories(tempRoot.resolve(".storyboard"))
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = storyboardDir, workspaceRoot = tempRoot))

        val withBounds = comment(buildRef, StageRectDto(100f, 100f, 500f, 200f))
        val message = store.formatAgentMessage(listOf(withBounds))
        assertTrue("Animation location in the deck file: `slides[id=\"s03\"].nodes[id=\"s03:heading\"].builds[1]`" in message, message)
        assertTrue("slideId=s03, nodeId=s03:heading, buildIndex=1 (0-based), buildId=heading-in, starts on beatIndex=2 (0-based)" in message, message)
        assertTrue("Animation as the timeline showed it: enter fadeMove · delay 120 ms · duration 400 ms · easing easeOut" in message, message)
        assertTrue("Stage position" in message, "an element on stage keeps its position")

        // Not on stage when asked: no stage position, and no pin.
        val offStage = comment(buildRef, bounds = null)
        assertFalse(offStage.hasStagePin)
        assertFalse("Stage position" in store.formatAgentMessage(listOf(offStage)))

        // A stage comment's message has no animation lines.
        assertFalse("Animation location" in store.formatAgentMessage(listOf(comment(animation = null, StageRectDto(0f, 0f, 10f, 10f)))))
    }

    @Test
    fun theFeedSaysWhichAnimation() {
        assertEquals("#3 · Build Step 3 · Animation: Heading · animation 2", reviewFeedTargetCaption(comment(buildRef), 3))
        val step = ReviewAnimationRef(kind = ReviewAnimationKind.BuildStep, slideId = "s03", beat = 2)
        assertEquals("#1 · Build Step 3", reviewFeedTargetCaption(comment(step), 1))
    }

    private fun coordinator() = ReviewStageCoordinator().apply {
        stageFormatSize = IntSize(1920, 1080)
        semanticsHitsSource = { emptyList() }
        fallbackNodeBoundsResolver = { id -> if (id == "s03:heading") Rect(100f, 100f, 500f, 200f) else null }
        currentSlideContextProvider = { SlideCaptureContext(sceneIndex = 2, frameIndex = 2, sceneCount = 10, frameCount = 4) }
        frameCountProvider = { 4 }
    }

    private val request = ReviewAnimationRequest(
        animation = buildRef,
        sceneIndex = 2,
        frameIndex = 2,
        anchorBoundsInRoot = Rect(400f, 700f, 520f, 724f),
        anchorWindowToken = "window",
    )

    @Test
    fun theComposerOpensAboutTheAnimationWithTheElementOutlinedWhenTheStageShowsIt() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForAnimation(this, request, stageShowsStart = true)) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertEquals(buildRef, pending.animation)
        assertEquals(2, pending.sceneIndex)
        assertEquals(2, pending.frameIndex)
        assertEquals("s03:heading", pending.target.nodeId)
        assertEquals("Animation", pending.target.kind)
        assertEquals(StageRectDto(100f, 100f, 500f, 200f), pending.selectionBounds)
        assertEquals(300f, pending.stageX)
        assertEquals(request.anchorBoundsInRoot, pending.anchorBoundsInRoot)
        assertEquals(ReviewComposerEntryPoint.TimelineAskAgent, coordinator.composerEntryPoint)
    }

    @Test
    fun withTheStageElsewhereTheComposerTakesNoScreenshotAndMakesNoPin() {
        val coordinator = coordinator()
        runBlocking { assertTrue(coordinator.openComposerForAnimation(this, request, stageShowsStart = false)) }

        val pending = assertNotNull(coordinator.pendingSelection)
        assertNull(pending.capturedBitmap, "never a screenshot of another moment")
        assertNull(pending.selectionBounds)
        assertNull(pending.target.bounds)
        assertEquals("s03:heading", pending.target.nodeId)
    }

    @Test
    fun itOpensWhileATextFieldHasTheKeyboard() {
        val coordinator = coordinator().apply { isExternalTextInputActiveProvider = { true } }
        runBlocking { assertTrue(coordinator.openComposerForAnimation(this, request, stageShowsStart = true)) }
        assertEquals(buildRef, assertNotNull(coordinator.pendingSelection).animation)
    }

    @Test
    fun anOpenComposerKeepsItsDraft() {
        val coordinator = coordinator()
        runBlocking { coordinator.openComposerForElement(this, "s03:heading") }
        val open = coordinator.pendingSelection
        runBlocking { assertFalse(coordinator.openComposerForAnimation(this, request, stageShowsStart = true)) }
        assertTrue(open === coordinator.pendingSelection)
    }

    @Test
    fun theComposerAnchorsToTheTimelineItemOnlyInTheSameWindow() {
        val window = Any()
        val pending = PendingReviewSelection(
            stageX = 0f,
            stageY = 0f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Animation", label = "x"),
            sceneHeader = "",
            stageFormatSize = IntSize(1920, 1080),
            capturedBitmap = null,
            anchorBoundsInRoot = Rect(577f, 1384f, 598f, 1480f),
            anchorWindowToken = window,
        )
        val windowSize = Size(1934f, 1500f)
        val anchor = timelineAnchorInRoot(pending, window, windowSize)
        assertEquals(Rect(577f, 1384f, 598f, 1480f), anchor)
        assertNull(timelineAnchorInRoot(pending, Any(), windowSize))
        assertNull(timelineAnchorInRoot(pending.copy(anchorBoundsInRoot = null), window, windowSize))
        assertNull(timelineAnchorInRoot(pending, window, Size(800f, 600f)))

        // The timeline sits below the overlay, which covers only the stage area: the composer still
        // lands right next to the bar, in window terms.
        val outer = Rect(16f, 88f, 1918f, 1153f)
        val popup = Size(336f, 290f)
        val offset = timelinePopupOffsetInOverlay(anchor!!, outer, popup, windowSize, gapPx = 8f, marginPx = 8f)
        val topLeftInRoot = offset + outer.topLeft
        val popupInRoot = Rect(topLeftInRoot, popup)
        assertTrue(popupInRoot.bottom <= anchor.top && anchor.top - popupInRoot.bottom <= 16f, "$popupInRoot")
        assertTrue(popupInRoot.left <= anchor.right && popupInRoot.right >= anchor.left, "$popupInRoot")
    }
}
