package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The slide in a font sheet is in the middle of its frame when the stage is not 16:9. */
@OptIn(ExperimentalTestApi::class)
class FontSheetSlidePreviewShapeTest {
    @Test
    fun `a portrait slide is in the middle of the frame`() = runComposeUiTest {
        val document = DeckDocument(
            id = "portrait",
            stage = StageSize(1080, 1920),
            slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#FF0000"))),
        )
        val config = DocumentRenderConfig(specimens = DeckSpecimenRegistry.Empty)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.testTag("frame")) {
                    FontSheetSlidePreview(document, config, beat = 0, modifier = Modifier.width(320.dp))
                }
            }
        }
        waitForIdle()

        val pixels = onNodeWithTag("frame").captureToImage().toPixelMap()
        val row = pixels.height / 2
        val drawn = (0 until pixels.width).filter { pixels[it, row] == Color.Red }
        assertTrue(drawn.isNotEmpty(), "the slide is drawn")
        assertEquals(pixels.width / 2f, (drawn.first() + drawn.last()) / 2f, 2f, "the middle of the slide")
    }
}
