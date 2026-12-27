package dev.sebastiano.ciacola.inspector.visual

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** The slide fills its still in a deck of any shape, so that a critique does not judge an empty strip. */
class SlideStillShapeTest {

    @Test
    fun `the slide fills its still`() {
        for ((width, height) in listOf(1440 to 1080, 1080 to 1920, 1000 to 777, 1920 to 1080)) {
            val document = DeckDocument(
                id = "shape",
                stage = StageSize(width = width, height = height),
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#FF0000"))),
            )
            val coordinator = SlideStillCaptureCoordinator(
                store = VisualCaptureStore(Files.createTempDirectory("still-shape")),
                rendererFactory = ComposeSlideStillRendererFactory(DeckSpecimenRegistry.Empty, assetsRootDir = null, fontsDir = null),
            )
            val request = VisualCaptureRequest(themeNames = listOf("dark"))
            val still = runBlocking { coordinator.capture(document, request) }.allStills.single()
            val image = ImageIO.read(still.pngPath.toFile())
            val corners = listOf(0 to 0, image.width - 1 to 0, 0 to image.height - 1, image.width - 1 to image.height - 1)
            assertEquals(List(4) { "ffff0000" }, corners.map { (x, y) -> "%08x".format(image.getRGB(x, y)) }, "$width x $height")
            assertEquals(emptyList(), coordinator.plan(document, request).toCapture, "the still is up to date")
        }
    }
}
