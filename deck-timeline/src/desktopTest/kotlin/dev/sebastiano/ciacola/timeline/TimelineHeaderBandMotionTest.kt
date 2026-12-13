package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalStudioReducedMotion
import dev.sebastiano.ciacola.ui.ProvideStudioMotion
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The "add transition" `+` on an empty seam grows with StudioMotion.Affordance, and appears at
 * once with Reduce motion on (#507). Frame by frame, with the test clock stopped.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineHeaderBandMotionTest {

    private val band = "ciacola-timeline-header-band"
    private val seam = "ciacola-header-transition-s001-s002"

    /** The band a few frames after the pointer reaches the seam, and once the motion has settled. */
    private fun ComposeUiTest.hoverFrames(reducedMotion: Boolean, isDark: Boolean): Pair<PixelMap, PixelMap> {
        val controller = TimelineFixtures.controller()
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalStudioReducedMotion provides reducedMotion) {
                ProvideStudioMotion {
                    CiacolaJewelTheme(isDark = isDark) {
                        Box(Modifier.size(1_000.dp, 64.dp)) {
                            TimelineHeaderBand(controller = controller, surface = TimelineSurface.Docked, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(500)
        onNodeWithTag(seam, useUnmergedTree = true).performMouseInput { moveTo(center) }
        repeat(3) { mainClock.advanceTimeByFrame() }
        val early = onNodeWithTag(band, useUnmergedTree = true).captureToImage().toPixelMap()
        mainClock.advanceTimeBy(700)
        val settled = onNodeWithTag(band, useUnmergedTree = true).captureToImage().toPixelMap()
        return early to settled
    }

    private fun same(a: PixelMap, b: PixelMap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        for (y in 0 until a.height) for (x in 0 until a.width) if (a[x, y] != b[x, y]) return false
        return true
    }

    @Test
    fun `with Reduce motion on the add transition button is fully open on the first frames`() {
        for (isDark in listOf(true, false)) {
            runDesktopComposeUiTest(width = 1_000, height = 120) {
                val (early, settled) = hoverFrames(reducedMotion = true, isDark = isDark)
                assertTrue(same(early, settled), "isDark=$isDark: the `+` must not animate with Reduce motion on")
            }
        }
    }

    @Test
    fun `with Reduce motion off the add transition button grows over several frames`() {
        for (isDark in listOf(true, false)) {
            runDesktopComposeUiTest(width = 1_000, height = 120) {
                val (early, settled) = hoverFrames(reducedMotion = false, isDark = isDark)
                assertFalse(same(early, settled), "isDark=$isDark: the `+` springs open with Reduce motion off")
            }
        }
    }
}
