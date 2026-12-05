package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.slf4j.LoggerFactory

class ReviewPopupAnchorLogTest {
    private val logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Review") as Logger
    private val appender = ListAppender<ILoggingEvent>()

    private val pending = PendingReviewSelection(
        sceneIndex = 67,
        frameIndex = 2,
        stageX = 1500f,
        stageY = 900f,
        selectionBounds = null,
        target = ReviewTargetHit(kind = "Text", label = "secret label", textSnippet = "secret snippet", nodeId = "s68:body"),
        sceneHeader = "secret header",
        stageFormatSize = IntSize(1920, 1080),
        capturedBitmap = null,
        initialNote = "secret note",
    )

    private var previousLevel: Level? = null

    @BeforeTest
    fun attach() {
        appender.start()
        logger.addAppender(appender)
        // The app logs at INFO (CiacolaLogging.DEFAULT_LEVEL); the test classpath's root is WARN.
        previousLevel = logger.level
        logger.level = Level.INFO
    }

    @AfterTest
    fun detach() {
        logger.level = previousLevel
        logger.detachAppender(appender)
        appender.stop()
    }

    @Test
    fun `missing stage bounds write one warning with the numbers and no text`() {
        ReviewPopupAnchorLog.report(
            entryPoint = ReviewComposerEntryPoint.AskAgent,
            pending = pending,
            outerBoundsInRoot = Rect(0f, 40f, 1280f, 800f),
            stageBoundsInRoot = null,
            popupSizePx = Size(336f, 290f),
            anchorPx = Offset(48f, 48f),
            marginPx = 8f,
            windowDensity = 1f,
        )

        assertEquals(1, appender.list.size)
        val event = appender.list.single()
        assertEquals(Level.WARN, event.level)
        val line = event.formattedMessage
        assertTrue(line.startsWith("Review composer anchor fell back to (48, 48)"), line)
        assertTrue("entry=stage menu Ask Agent" in line, line)
        assertTrue("slide=#68, build=3, node=s68:body" in line, line)
        assertTrue("outerBoundsInRoot=[0.0, 40.0, 1280.0, 800.0]" in line, line)
        assertTrue("stageBoundsInRoot=null" in line, line)
        assertTrue("popupSizePx=336.0x290.0" in line, line)
        assertTrue("anchorPx=(48.0, 48.0)" in line, line)
        assertTrue("windowDensity=1.0" in line, line)
        assertFalse("secret" in line, line)
    }

    @Test
    fun `an anchor pinned to the margin writes its own warning`() {
        ReviewPopupAnchorLog.report(
            entryPoint = ReviewComposerEntryPoint.ReviewClick,
            pending = pending,
            outerBoundsInRoot = Rect(0f, 0f, 300f, 200f),
            stageBoundsInRoot = Rect(0f, 0f, 300f, 200f),
            popupSizePx = Size(336f, 290f),
            anchorPx = Offset(8f, 8f),
            marginPx = 8f,
            windowDensity = 2f,
        )

        val line = appender.list.single().formattedMessage
        assertTrue(line.startsWith("Review composer anchor was pinned to the top-left margin"), line)
        assertTrue("entry=Review-mode click" in line, line)
    }

    @Test
    fun `the pin popup writes the same warning with no text`() {
        val comment = SlideReviewComment(
            id = "rc-secret",
            sceneIndex = 4,
            frameIndex = 0,
            sceneCount = 9,
            frameCount = 1,
            sceneHeader = "secret header",
            stageX = 100f,
            stageY = 100f,
            target = ReviewTargetHit(kind = "Text", label = "secret label", nodeId = "s5:title"),
            note = "secret note",
            createdAt = "2026-12-05T08:00:00Z",
        )
        ReviewPopupAnchorLog.reportPin(
            comment = comment,
            outerBoundsInRoot = null,
            stageBoundsInRoot = null,
            popupSizePx = Size(336f, 220f),
            anchorPx = Offset(48f, 48f),
            marginPx = 8f,
            windowDensity = 2f,
        )

        val event = appender.list.single()
        assertEquals(Level.WARN, event.level)
        val line = event.formattedMessage
        assertTrue(line.startsWith("Review pin popup anchor fell back to (48, 48)"), line)
        assertTrue("slide=#5, build=1, node=s5:title" in line, line)
        assertFalse("secret" in line, line)
        assertFalse("rc-" in line, line)
    }

    @Test
    fun `opening a popup writes one info line with the anchor and the densities`() {
        ReviewPopupAnchorLog.opened(
            kind = ReviewPopupKind.Pin,
            sceneIndex = 4,
            frameIndex = 1,
            anchorPx = Offset(640.5f, 320f),
            windowDensity = 1f,
            popupDensity = 1f,
            slideDensity = 2f,
        )

        val event = appender.list.single()
        assertEquals(Level.INFO, event.level)
        assertEquals(
            "Review pin popup opened. slide=#5, build=2, anchorPx=(640.5, 320.0), windowDensity=1.0, " +
                "popupDensity=1.0, slideDensity=2.0",
            event.formattedMessage,
        )
    }

    @Test
    fun `a normally placed anchor writes nothing`() {
        val outer = Rect(0f, 0f, 1280f, 800f)
        val stage = Rect(100f, 100f, 1180f, 707f)
        assertNull(ReviewPopupAnchorLog.fallbackFor(outer, stage, Offset(900f, 500f), 8f))

        ReviewPopupAnchorLog.report(
            entryPoint = ReviewComposerEntryPoint.ReviewClick,
            pending = pending,
            outerBoundsInRoot = outer,
            stageBoundsInRoot = stage,
            popupSizePx = Size(336f, 290f),
            anchorPx = Offset(900f, 500f),
            marginPx = 8f,
            windowDensity = 1f,
        )

        assertTrue(appender.list.isEmpty())
    }
}
