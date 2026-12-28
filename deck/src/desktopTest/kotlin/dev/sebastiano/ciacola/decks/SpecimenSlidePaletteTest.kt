package dev.sebastiano.ciacola.decks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

/** The text of a specimen on a slide with a light palette, in a deck with the dark theme. */
class SpecimenSlidePaletteTest {

    @Test
    fun theBreathingWordHasTheInkOfTheSlidePalette() = assertDrawsInInk(TypographySpecimenIds.AXIS_BREATH)

    @Test
    fun theDottedLeaderRowHasTheInkOfTheSlidePalette() = assertDrawsInInk(FOUNDATION_DOTTED_LEADER_ROW_REF)

    private fun assertDrawsInInk(ref: String) {
        val inkPixels = inkPixelsOf(ref)
        assertTrue(inkPixels > 100, "$ref must draw its text in the ink of the slide, but has $inkPixels such pixels")
    }

    /** How many pixels of the slide are red, the ink of its palette. No theme colour is close to it. */
    private fun inkPixelsOf(ref: String): Int {
        val json = """
            {
              "format": 1, "id": "palette", "title": "Palette",
              "themes": {"dark": {"preset": "stageDark"}}, "defaultTheme": "dark",
              "palettes": {"paper": {"canvas": "#FFFFFF", "ink": "#FF0000"}},
              "slides": [{"id": "one", "palette": "paper", "nodes": [
                {"id": "specimen", "frame": {"x": 160, "y": 380, "w": 1600, "h": 320}, "specimen": {"ref": "$ref"}}
              ]}]
            }
        """.trimIndent()
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json, specimens = AllDocumentDecks.allSpecimens)).document
        val storyboard = buildDocumentStoryboard(
            RenderSession.forStill(document),
            DocumentRenderConfig(specimens = AllDocumentDecks.allSpecimens),
        )
        return OffscreenSceneThread.invokeAndWait {
            // The scene runs on the AWT event thread, with Compose's layout-rect callbacks.
            val scene = ImageComposeScene(width = 1920, height = 1080, density = Density(2f)) {
                val animatic = rememberAnimatic(initialIndex = Storyboard.Index(0, 0), storyboard = { storyboard })
                Box(Modifier.fillMaxSize()) { Easel(animatic = animatic, mode = SceneMode.Preview) }
            }
            try {
                scene.render(0L).close()
                scene.render(16_000_000L).use { image ->
                    Bitmap.makeFromImage(image).use { bitmap ->
                        (0 until bitmap.height).sumOf { y -> (0 until bitmap.width).count { x -> isRed(bitmap.getColor(x, y)) } }
                    }
                }
            } finally {
                scene.close()
            }
        }
    }

    private fun isRed(argb: Int): Boolean =
        (argb shr 16 and 0xFF) > 200 && (argb shr 8 and 0xFF) < 60 && (argb and 0xFF) < 60
}
