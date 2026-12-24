package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.ScenePreview
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An Overview thumbnail draws the other slides its slide shows: zoom targets and a reprise's hub. */
@OptIn(ExperimentalTestApi::class)
class OverviewShownSlidesThumbnailTest {

    private val red = SlideSpec(id = "red", title = "Red", background = Fill.Solid(color = "#FF0000"))

    /** The share of red pixels in the Overview thumbnail of the first slide of [slides]. */
    private fun redShareOfFirstThumbnail(slides: List<SlideSpec>): Float {
        var share = 0f
        runComposeUiTest {
            val overview = buildPerThumbnailOverviewStoryboard(
                frozenDoc = DeckDocument(id = "shown-slides", title = "Shown slides", slides = slides),
                config = DocumentRenderConfig(),
            )
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(480.dp, 270.dp).testTag("thumbnail")) {
                        ScenePreview(storyboard = overview, index = Storyboard.Index(0, 0))
                    }
                }
            }
            waitForIdle()
            val pixels = onNodeWithTag("thumbnail").captureToImage().toPixelMap()
            var count = 0
            for (y in 0 until pixels.height) {
                for (x in 0 until pixels.width) {
                    val c = pixels[x, y]
                    if (c.red > 0.8f && c.green < 0.2f && c.blue < 0.2f) count++
                }
            }
            share = count.toFloat() / (pixels.width * pixels.height)
        }
        return share
    }

    @Test
    fun `a zoom node's thumbnail shows its target slide`() {
        val hub = SlideSpec(
            id = "hub",
            title = "Hub",
            nodes = listOf(
                // A quarter of the 1920 x 1080 stage.
                NodeSpec(id = "zoom", frame = FrameSpec(480.0, 270.0, 960.0, 540.0), zoom = ZoomPayload(target = "red")),
            ),
        )
        val share = redShareOfFirstThumbnail(listOf(hub, red))
        assertTrue(share in 0.2f..0.3f, "expected the red target over a quarter of the thumbnail, got $share")
    }

    @Test
    fun `a reprise's thumbnail shows its hub`() {
        val share = redShareOfFirstThumbnail(listOf(SlideSpec(id = "back", title = "Back", reprise = "red"), red))
        assertTrue(share > 0.9f, "expected the hub's red background over the thumbnail, got $share")
    }

    @Test
    fun `a reprise has one step in the Overview, as on stage`() {
        val steps = listOf(BeatSpec(), BeatSpec())
        val slides = listOf(red.copy(beats = steps), SlideSpec(id = "back", reprise = "red", beats = steps))
        val overview = buildPerThumbnailOverviewStoryboard(DeckDocument(id = "steps", slides = slides), DocumentRenderConfig())
        assertEquals(listOf(Storyboard.Index(0, 0), Storyboard.Index(0, 1), Storyboard.Index(1, 0)), overview.indices.toList())
    }
}
