package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.ScenePreview
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** An open deck picks up an image file that changes on disk, down to its Overview thumbnails. */
@OptIn(ExperimentalTestApi::class)
class ActiveDeckAssetReloadTest {
    private val root: File = Files.createTempDirectory("active-deck-assets").toFile()
    private val image = File(root, "live.assets/back.svg").also { it.parentFile.mkdirs() }

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun paint(color: String) = image.writeText(
        """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 9"><rect width="16" height="9" fill="$color"/></svg>""",
    )

    private fun ComposeUiTest.thumbnailAfterChecks(): String {
        // The checks run away from the test clock, on a thread of their own.
        repeat(8) {
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
            Thread.sleep(50)
        }
        waitForIdle()
        val pixels = onNodeWithTag("thumbnail").captureToImage().toPixelMap()
        val c = pixels[pixels.width / 2, pixels.height / 2]
        return if (c.red > 0.8f && c.blue < 0.2f) "red" else if (c.blue > 0.8f && c.red < 0.2f) "blue" else "$c"
    }

    @Test
    fun `an open thumbnail follows its image file except while reloads are held`() = runComposeUiTest {
        paint("red")
        val slide = SlideSpec(id = "s", title = "S", background = Fill.Image(ImageFillSpec("back.svg")))
        val store = DeckDocumentStore(DeckDocument(id = "live", title = "Live", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val source = DeckSource.File(root.toPath().resolve("live.deck.json"), image.parentFile.toPath())
        val overview = buildPerThumbnailOverviewStoryboard(store.document, DocumentRenderConfig(assetsRootDir = root.path))
        var mayReload = false
        setContent {
            ActiveDeckAssetReloadEffect(store, source, root.path) { mayReload }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 270.dp).testTag("thumbnail")) {
                    ScenePreview(storyboard = overview, index = Storyboard.Index(0, 0))
                }
            }
        }
        assertEquals("red", thumbnailAfterChecks())
        paint("blue")
        assertEquals("red", thumbnailAfterChecks(), "while held")
        mayReload = true
        assertEquals("blue", thumbnailAfterChecks(), "once allowed")
    }
}
