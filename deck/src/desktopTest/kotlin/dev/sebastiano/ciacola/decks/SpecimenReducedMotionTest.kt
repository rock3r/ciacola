package dev.sebastiano.ciacola.decks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertIs

/** A specimen that builds up its content, with reduced motion. Still exports use reduced motion too. */
@OptIn(ExperimentalTestApi::class)
class SpecimenReducedMotionTest {

    @Test
    fun theGeminiLoadingSpecimenShowsItsPrompts() = runDesktopComposeUiTest(width = 1920, height = 1080) {
        val json = """
            {
              "format": 1, "id": "loading", "title": "Loading",
              "themes": {"dark": {"preset": "stageDark"}}, "defaultTheme": "dark",
              "slides": [{"id": "one", "nodes": [
                {"id": "specimen", "frame": {"x": 237, "y": 65, "w": 548, "h": 950}, "specimen": {"ref": "jewel.geminiLoadingChoreography"}}
              ]}]
            }
        """.trimIndent()
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json, specimens = AllDocumentDecks.allSpecimens)).document
        val storyboard = buildDocumentStoryboard(
            RenderSession.forStill(document),
            DocumentRenderConfig(baseDensity = 1f, specimens = AllDocumentDecks.allSpecimens, reducedMotion = true),
        )
        setContent {
            CiacolaJewelTheme(isDark = false) {
                DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                    val animatic = rememberAnimatic(initialIndex = Storyboard.Index(0, 0), storyboard = { storyboard })
                    Box(Modifier.size(1920.dp, 1080.dp)) { Easel(animatic = animatic, mode = SceneMode.Preview) }
                }
            }
        }
        waitForIdle()

        // At the start of the loop grey bars are in place of the prompts.
        onNodeWithText("How do I test an Android app?", useUnmergedTree = true).assertExists()
    }
}
