package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/** Saves light and dark shots of the timeline toolbar and ruler when `CIACOLA_SHOTS_DIR` is set (#204). */
@OptIn(ExperimentalTestApi::class)
class TimelineReadoutShotsTest {
    @Test
    fun `save timeline readout screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) runComposeUiTest {
            val controller = TimelineFixtures.controller()
            controller.seekToMs(2_950, allowCrossSlide = true)
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_100.dp, 220.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
                }
            }
            waitForIdle()
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "timeline-readout-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
