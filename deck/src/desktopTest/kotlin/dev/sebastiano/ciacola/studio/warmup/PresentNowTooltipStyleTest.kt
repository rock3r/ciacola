@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.ExperimentalFoundationApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import org.jetbrains.jewel.intui.standalone.styling.dark
import org.jetbrains.jewel.intui.standalone.styling.light
import org.jetbrains.jewel.ui.component.styling.TooltipStyle

/** The note on Present now uses the theme's tooltip style, with no show delay. */
class PresentNowTooltipStyleTest {

    @Test
    fun theStyleDropsOnlyTheShowDelay() {
        for (base in listOf(TooltipStyle.dark(), TooltipStyle.light())) {
            assertTrue(base.metrics.showDelay > Duration.ZERO, "Jewel's default tooltip waits before it shows")
            val style = immediateTooltipStyle(base)
            assertEquals(Duration.ZERO, style.metrics.showDelay)
            assertEquals(base.colors, style.colors)
            assertEquals(base.autoHideBehavior, style.autoHideBehavior)
            with(style.metrics) {
                assertEquals(base.metrics.contentPadding, contentPadding)
                assertEquals(base.metrics.cornerSize, cornerSize)
                assertEquals(base.metrics.borderWidth, borderWidth)
                assertEquals(base.metrics.shadowSize, shadowSize)
                assertEquals(base.metrics.placement, placement)
                assertEquals(base.metrics.regularDisappearDelay, regularDisappearDelay)
                assertEquals(base.metrics.fullDisappearDelay, fullDisappearDelay)
            }
        }
    }
}
