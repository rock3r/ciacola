package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.styling.PopupContainerStyle
import org.jetbrains.jewel.ui.theme.popupContainerStyle

/**
 * The warm-up notice over the stage: Jewel's popup frame, its place in the bottom-right corner, a
 * drag by its title that stays inside the area, and a double-click that puts it back.
 */
@OptIn(ExperimentalTestApi::class)
class WarmUpNoticeLayerTest {

    private fun warmingController() = PresentationWarmUpController().apply {
        schedule(listOf(WarmUpUnit(0, 0, 0, 0, 1, listOf(0f, 1f), key = "unit")))
        // Paused, so the preview draws nothing and the notice stays in its warming state.
        togglePause()
    }

    @Test
    fun theNoticeUsesJewelsPopupStyleSitsBottomRightAndMovesOnlyInsideTheArea() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = warmingController()
        var position by mutableStateOf(WarmUpNoticePosition.Default)
        val commits = mutableListOf<WarmUpNoticePosition>()
        var style: PopupContainerStyle? = null
        setContent {
            CiacolaJewelTheme(isDark = true) {
                style = JewelTheme.popupContainerStyle
                val config = remember {
                    DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
                }
                val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                val warmUp = remember { PresentationWarmUp(controller) { rememberDocumentStoryboard(session = session, config = config) } }
                Box(Modifier.size(900.dp, 600.dp)) {
                    PresentationWarmUpNoticeLayer(
                        warmUp = warmUp,
                        position = { position },
                        onPositionChange = { position = it },
                        onPositionCommit = {
                            position = it
                            commits += it
                        },
                        onPresentNow = {},
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        waitForIdle()
        val margin = 12.dp
        val notice = onNodeWithTag("ciacola-warmup-notice")

        // In its default place: the bottom-right corner, at the margin it always had.
        val start = notice.getBoundsInRoot()
        assertEquals(900.dp - margin, start.right, "the notice sits at the right margin")
        assertEquals(600.dp - margin, start.bottom, "the notice sits at the bottom margin")

        // Its frame is Jewel's popup frame: the inside border on top, the popup background inside.
        val popup = checkNotNull(style)
        val image = notice.captureToImage().toAwtImage()
        val top = Color(image.getRGB(image.width / 2, 0))
        val inside = Color(image.getRGB(image.width / 2, image.height - 4))
        assertColorNear(popup.colors.border, top, "the top edge is Jewel's popup border colour")
        assertColorNear(popup.colors.background, inside, "the frame is filled with Jewel's popup background")

        // A drag by the title far past the top-left corner stops at the margin.
        onNodeWithTag("ciacola-warmup-drag-handle").performMouseInput {
            moveTo(center)
            press()
            repeat(30) { moveBy(Offset(-100f, -100f)) }
            release()
        }
        waitForIdle()
        assertEquals(WarmUpNoticePosition(0f, 0f), position, "the drag is clamped to the top-left corner")
        assertEquals(listOf(WarmUpNoticePosition(0f, 0f)), commits, "the end of the drag is committed once")
        val moved = notice.getBoundsInRoot()
        assertEquals(margin, moved.left)
        assertEquals(margin, moved.top)
        assertTrue(controller.userPaused, "a drag does not resume or pause the warm-up")
        assertEquals(WarmUpPhase.Warming, controller.phase, "a drag does not restart the warm-up")

        // A double-click on the title puts it back in the bottom-right corner.
        onNodeWithTag("ciacola-warmup-drag-handle").performMouseInput { doubleClick() }
        waitForIdle()
        assertEquals(WarmUpNoticePosition.Default, position)
        assertEquals(WarmUpNoticePosition.Default, commits.last(), "the reset is committed, so it is saved")
        assertEquals(start, notice.getBoundsInRoot(), "the notice is back in its default place")
    }

    @Test
    fun aNoticeLargerThanTheAreaStaysInsideTheMargins() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = warmingController()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val config = remember {
                    DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
                }
                val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                val warmUp = remember {
                    PresentationWarmUp(controller) { rememberDocumentStoryboard(session = session, config = config) }
                }
                // Shorter and narrower than the notice plus its margins.
                Box(Modifier.size(250.dp, 200.dp)) {
                    PresentationWarmUpNoticeLayer(
                        warmUp = warmUp,
                        position = { WarmUpNoticePosition.Default },
                        onPositionChange = {},
                        onPositionCommit = {},
                        onPresentNow = {},
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        waitForIdle()
        val margin = 12.dp
        val bounds = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        assertTrue(bounds.left >= margin && bounds.top >= margin, "the notice starts inside the margins ($bounds)")
        assertTrue(
            bounds.right <= 250.dp - margin && bounds.bottom <= 200.dp - margin,
            "the notice ends inside the margins ($bounds)",
        )
    }

    private fun assertColorNear(expected: Color, actual: Color, message: String) {
        val close = listOf(
            expected.red to actual.red,
            expected.green to actual.green,
            expected.blue to actual.blue,
        ).all { (a, b) -> kotlin.math.abs(a - b) < 0.02f }
        assertTrue(close, "$message: expected $expected, got $actual")
    }
}
