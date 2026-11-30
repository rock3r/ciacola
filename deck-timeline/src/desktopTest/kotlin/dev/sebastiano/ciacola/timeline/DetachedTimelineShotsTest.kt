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
import dev.sebastiano.ciacola.theme.DeckThemePreset
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/** Saves light and dark shots of the detached timeline window when `CIACOLA_SHOTS_DIR` is set (#203). */
@OptIn(ExperimentalTestApi::class)
class DetachedTimelineShotsTest {
    @Test
    fun `save detached timeline screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) runComposeUiTest {
            val window = DocumentTimelineWindow(
                controller = TimelineFixtures.controller(),
                currentPresetProvider = { if (dark) DeckThemePreset.StageDark else DeckThemePreset.KeynoteLight },
                initialDetachedVisible = true,
            )
            setContent { Box(Modifier.size(1_100.dp, 200.dp)) { window.Content() } }
            waitForIdle()
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, "detached-timeline-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
