package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.studio.loadPersistedWarmUpNoticePosition
import dev.sebastiano.ciacola.studio.persistWarmUpNoticePosition
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** The warm-up notice position: pixels from fractions and back, clamping, and saving across restarts. */
class WarmUpNoticePlacementTest {

    private val area = IntSize(1000, 600)
    private val notice = IntSize(280, 300)
    private val margin = 12

    @Test
    fun theDefaultPositionIsTheBottomRightCornerAtTheMargin() {
        val offset = WarmUpNoticePlacement.offsetOf(WarmUpNoticePosition.Default, area, notice, margin)
        assertEquals(IntOffset(1000 - 280 - 12, 600 - 300 - 12), offset)
    }

    @Test
    fun theTopLeftPositionIsTheTopLeftCornerAtTheMargin() {
        assertEquals(IntOffset(12, 12), WarmUpNoticePlacement.offsetOf(WarmUpNoticePosition(0f, 0f), area, notice, margin))
    }

    @Test
    fun aDragPastAnyEdgeIsClampedInsideTheArea() {
        val farTopLeft = WarmUpNoticePlacement.positionAt(Offset(-5_000f, -5_000f), area, notice, margin)
        assertEquals(WarmUpNoticePosition(0f, 0f), farTopLeft)
        val farBottomRight = WarmUpNoticePlacement.positionAt(Offset(5_000f, 5_000f), area, notice, margin)
        assertEquals(WarmUpNoticePosition.Default, farBottomRight)
        val farLeftMiddle = WarmUpNoticePlacement.positionAt(Offset(-5_000f, 12f + 138f), area, notice, margin)
        assertEquals(WarmUpNoticePosition(0f, 0.5f), farLeftMiddle)
    }

    @Test
    fun aPositionRoundTripsThroughPixels() {
        val position = WarmUpNoticePosition(0.25f, 0.75f)
        val offset = WarmUpNoticePlacement.offsetOf(position, area, notice, margin)
        val back = WarmUpNoticePlacement.positionAt(Offset(offset.x.toFloat(), offset.y.toFloat()), area, notice, margin)
        assertEquals(position.x, back.x, 0.01f)
        assertEquals(position.y, back.y, 0.01f)
    }

    @Test
    fun aResizedAreaKeepsTheNoticeFullyInside() {
        for (position in listOf(WarmUpNoticePosition(0f, 0f), WarmUpNoticePosition(0.4f, 0.6f), WarmUpNoticePosition.Default)) {
            for (size in listOf(IntSize(1600, 1000), IntSize(700, 420), IntSize(320, 340))) {
                val offset = WarmUpNoticePlacement.offsetOf(position, size, notice, margin)
                assertEquals(true, offset.x >= margin && offset.x + notice.width <= size.width - margin, "x of $position in $size")
                assertEquals(true, offset.y >= margin && offset.y + notice.height <= size.height - margin, "y of $position in $size")
            }
        }
    }

    @Test
    fun anAxisWithNoFreeSpaceKeepsItsFraction() {
        val tight = IntSize(280 + 24, 600)
        val moved = WarmUpNoticePlacement.positionAt(Offset(0f, 12f), tight, notice, margin, WarmUpNoticePosition(0.3f, 1f))
        assertEquals(WarmUpNoticePosition(0.3f, 0f), moved)
    }

    @Test
    fun clampedPositionsStayInRangeAndNonFiniteValuesFallBackToTheDefault() {
        assertEquals(WarmUpNoticePosition(0f, 1f), WarmUpNoticePosition(-3f, 9f).clamped())
        assertEquals(WarmUpNoticePosition.Default, WarmUpNoticePosition(Float.NaN, Float.POSITIVE_INFINITY).clamped())
    }

    @Test
    fun thePositionIsSavedAndRestoredAcrossRestarts() {
        val root = Files.createTempDirectory("warmup-notice-position")
        try {
            assertEquals(WarmUpNoticePosition.Default, loadPersistedWarmUpNoticePosition(root), "no session file yet")
            persistWarmUpNoticePosition(root, WarmUpNoticePosition(0f, 0.25f))
            assertEquals(WarmUpNoticePosition(0f, 0.25f), loadPersistedWarmUpNoticePosition(root))
            // A reset saves the default again.
            persistWarmUpNoticePosition(root, WarmUpNoticePosition.Default)
            assertEquals(WarmUpNoticePosition.Default, loadPersistedWarmUpNoticePosition(root))
            // Out-of-range values never come back from the file.
            persistWarmUpNoticePosition(root, WarmUpNoticePosition(4f, -1f))
            assertEquals(WarmUpNoticePosition(1f, 0f), loadPersistedWarmUpNoticePosition(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
