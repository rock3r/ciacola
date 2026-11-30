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

/** Saves light and dark shots of a loop row and the loop sub-comp when `CIACOLA_SHOTS_DIR` is set (#186). */
@OptIn(ExperimentalTestApi::class)
class LoopSubCompShotsTest {
    @Test
    fun `save loop sub-comp screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) for (inLoop in listOf(false, true)) runComposeUiTest {
            val controller = TimelineFixtures.controller()
            val loopId = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
            if (inLoop) controller.enterLoopSubComp(loopId)
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_100.dp, 220.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
                }
            }
            waitForIdle()
            val name = "loop-${if (inLoop) "subcomp" else "row"}-${if (dark) "dark" else "light"}-$suffix.png"
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, name))
        }
    }
}
