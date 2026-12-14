package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.studio.DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
import dev.sebastiano.ciacola.studio.MAX_STUDIO_INSPECTOR_WIDTH_DP
import dev.sebastiano.ciacola.studio.effectiveInspectorWidthFor
import dev.sebastiano.ciacola.studio.isInspectorCollapsedForWidth
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.StudioMotion
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Where the warm-up notice sits next to Speaker Notes (#508), and how it changes from the full
 * panel to the "Presentation ready" row.
 *
 * The layout copies the Studio shell: the stage on the left with the timeline bar under it, and the
 * inspector, with Speaker Notes at its bottom, on the right. The notice layer covers all of it, and
 * gets the stage bounds the way the shell does.
 */
@OptIn(ExperimentalTestApi::class)
class WarmUpNoticeStageAreaTest {

    private val unit = WarmUpUnit(0, 0, 0, 0, 1, listOf(0f, 1f), key = "unit")

    private fun warmingController() = PresentationWarmUpController().apply {
        schedule(listOf(unit))
        // Paused, so the preview draws nothing and only the test moves the warm-up on.
        togglePause()
        readyNoticeMillis = 600_000L
    }

    private fun DpRect.overlaps(other: DpRect): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    @Test
    fun theDefaultPlaceNeverCoversSpeakerNotesAtAnyWindowSize() {
        val sizes = listOf(
            DpSize(900.dp, 600.dp),
            DpSize(1100.dp, 720.dp),
            DpSize(1360.dp, 900.dp),
            DpSize(1920.dp, 1200.dp),
        )
        for (size in sizes) {
            for (inspectorWidth in listOf(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)) {
                checkNoticeBesideSpeakerNotes(size, inspectorWidth)
            }
        }
    }

    private fun checkNoticeBesideSpeakerNotes(size: DpSize, requestedInspectorWidth: Float) = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = warmingController()
        var position by mutableStateOf(WarmUpNoticePosition.Default)
        val inspectorShown = !isInspectorCollapsedForWidth(size.width.value, null)
        val inspectorWidth = effectiveInspectorWidthFor(requestedInspectorWidth, size.width.value).dp
        setContent {
            StudioLikeLayout(store, controller, size, if (inspectorShown) inspectorWidth else 0.dp, { position }) { position = it }
        }
        waitForIdle()
        val label = "${size.width} x ${size.height}, inspector $requestedInspectorWidth"
        val notice = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        val stage = onNodeWithTag("stage").getBoundsInRoot()
        if (inspectorShown) {
            val notes = onNodeWithTag("speaker-notes").getBoundsInRoot()
            assertTrue(!notice.overlaps(notes), "[$label] the notice ($notice) does not cover Speaker Notes ($notes)")
            val inspector = onNodeWithTag("inspector").getBoundsInRoot()
            assertTrue(!notice.overlaps(inspector), "[$label] the notice ($notice) does not cover the inspector ($inspector)")
        }
        // In its default place: the bottom-right corner of the stage, at the margin.
        assertNear(stage.right - WARM_UP_NOTICE_MARGIN, notice.right, "[$label] at the stage's right margin")
        assertNear(stage.bottom - WARM_UP_NOTICE_MARGIN, notice.bottom, "[$label] at the stage's bottom margin")

        // A drag far past the bottom-right corner stops at the stage, not over the inspector.
        onNodeWithTag("ciacola-warmup-drag-handle").performMouseInput {
            moveTo(center)
            press()
            repeat(30) { moveBy(Offset(100f, 100f)) }
            release()
        }
        waitForIdle()
        val dragged = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        if (inspectorShown) {
            val notes = onNodeWithTag("speaker-notes").getBoundsInRoot()
            assertTrue(!dragged.overlaps(notes), "[$label] a drag does not take the notice ($dragged) over Speaker Notes")
        }
        assertTrue(dragged.right <= stage.right, "[$label] a drag keeps the notice ($dragged) on the stage ($stage)")
    }

    @Test
    fun theChangeToReadyAnimatesTheSizeAndKeepsTheTopLeftCorner() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = warmingController()
        setContent {
            StudioLikeLayout(store, controller, DpSize(1360.dp, 900.dp), 388.dp, { WarmUpNoticePosition.Default }) {}
        }
        waitForIdle()
        val working = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()

        mainClock.autoAdvance = false
        runOnIdle { controller.completeUnit(unit, activeNanos = 0L) }
        assertEquals(WarmUpPhase.Ready, controller.phase)
        // A few frames in: the notice is part-way between the panel and the row.
        repeat(6) { mainClock.advanceTimeByFrame() }
        val partWay = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        mainClock.advanceTimeBy(1_000L)
        val ready = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()

        assertTrue(ready.height < working.height - 40.dp, "the notice ends as the short row ($working -> $ready)")
        assertTrue(
            partWay.height < working.height - 1.dp && partWay.height > ready.height + 1.dp,
            "the notice is part-way through the change, not swapped in one frame " +
                "(${working.height} -> ${partWay.height} -> ${ready.height})",
        )
        assertNear(working.left, partWay.left, "the left edge stays in place during the change")
        assertNear(working.top, partWay.top, "the top edge stays in place during the change")
        assertNear(working.left, ready.left, "the left edge stays in place")
        assertNear(working.top, ready.top, "the top edge stays in place")
    }

    @Test
    fun withReduceMotionTheChangeToReadyTakesOneFrame() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = warmingController()
        setContent {
            CompositionLocalProvider(LocalStudioMotion provides StudioMotion.Reduced) {
                StudioLikeLayout(store, controller, DpSize(1360.dp, 900.dp), 388.dp, { WarmUpNoticePosition.Default }) {}
            }
        }
        waitForIdle()
        val working = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        mainClock.autoAdvance = false
        runOnIdle { controller.completeUnit(unit, activeNanos = 0L) }
        // One frame runs the effect that shows the row, the next one draws it at its final size.
        repeat(3) { mainClock.advanceTimeByFrame() }
        val soon = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        mainClock.advanceTimeBy(1_000L)
        val ready = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        assertTrue(ready.height < working.height - 40.dp, "the notice ends as the short row ($working -> $ready)")
        assertEquals(ready, soon, "with Reduce motion the notice changes at once")
        assertNear(working.top, ready.top, "the top edge stays in place")
    }

    @Test
    fun theAreaIsTheStageAndReachesBelowItOnlyWhenTheStageIsTooShort() {
        val layer = IntSize(1000, 700)
        val stage = IntRect(IntOffset(0, 0), IntSize(600, 500))
        assertEquals(stage, WarmUpNoticePlacement.areaIn(layer, stage, noticeHeight = 300, marginPx = 12))
        assertEquals(
            IntRect(0, 0, 600, 700),
            WarmUpNoticePlacement.areaIn(layer, stage, noticeHeight = 490, marginPx = 12),
            "too short: down to the bottom of the layer, never to the right of the stage",
        )
        assertEquals(IntRect(IntOffset.Zero, layer), WarmUpNoticePlacement.areaIn(layer, null, 300, 12))
        assertEquals(
            IntRect(0, 0, 1000, 700),
            WarmUpNoticePlacement.areaIn(layer, IntRect(2000, 0, 2100, 10), 300, 12),
            "a stage outside the layer is ignored",
        )
    }

    @Test
    fun theAnchorKeepsTheLargestSizeButNeverMoreThanTheRoomThereIs() {
        val panel = IntSize(280, 300)
        val row = IntSize(280, 40)
        val room = IntSize(900, 600)
        assertEquals(panel, WarmUpNoticePlacement.anchorSize(IntSize.Zero, panel, room))
        assertEquals(panel, WarmUpNoticePlacement.anchorSize(panel, row, room), "the row is placed by the panel's size")
        assertEquals(IntSize(280, 200), WarmUpNoticePlacement.anchorSize(panel, row, IntSize(900, 200)), "capped")
    }

    @androidx.compose.runtime.Composable
    private fun StudioLikeLayout(
        store: dev.sebastiano.ciacola.document.DeckDocumentStore,
        controller: PresentationWarmUpController,
        size: DpSize,
        inspectorWidth: androidx.compose.ui.unit.Dp,
        position: () -> WarmUpNoticePosition,
        onPosition: (WarmUpNoticePosition) -> Unit,
    ) {
        CiacolaJewelTheme(isDark = true) {
            val config = remember {
                DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
            }
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val warmUp = remember {
                PresentationWarmUp(controller) { rememberDocumentStoryboard(session = session, config = config) }
            }
            var stageBounds by remember { mutableStateOf<Rect?>(null) }
            Box(Modifier.size(size)) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f)
                                .onGloballyPositioned { stageBounds = it.boundsInWindow() }
                                .testTag("stage"),
                        )
                        Box(Modifier.fillMaxWidth().height(72.dp).testTag("timeline"))
                    }
                    if (inspectorWidth > 0.dp) {
                        Column(Modifier.width(inspectorWidth).fillMaxHeight().testTag("inspector")) {
                            Box(Modifier.fillMaxWidth().weight(0.7f))
                            Box(Modifier.fillMaxWidth().weight(0.3f).testTag("speaker-notes"))
                        }
                    }
                }
                PresentationWarmUpNoticeLayer(
                    warmUp = warmUp,
                    position = position,
                    onPositionChange = onPosition,
                    onPositionCommit = onPosition,
                    onPresentNow = {},
                    modifier = Modifier.matchParentSize(),
                    stageBoundsInWindow = { stageBounds },
                )
            }
        }
    }

    private fun assertNear(expected: androidx.compose.ui.unit.Dp, actual: androidx.compose.ui.unit.Dp, message: String) {
        assertTrue(abs(expected.value - actual.value) <= 1f, "$message: expected $expected, got $actual")
    }
}
