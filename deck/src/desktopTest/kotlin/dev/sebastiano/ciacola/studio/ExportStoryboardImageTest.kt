package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.buildPdfExportStoryboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.deleteRecursively
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The storyboard that Studio exports to a PDF or an image, from [buildPdfExportStoryboard]. The command line
 * builds its own one, so its tests do not cover this one.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class ExportStoryboardImageTest {

    /** A box that builds in on the second step, a skipped slide, and a return slide that lists too many steps. */
    private val document = DeckDocument(
        id = "export-storyboard",
        stage = StageSize(width = 320, height = 180),
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#101820")),
            "light" to DeckThemeSpec(preset = "keynoteLight", colors = mapOf("canvas" to "#E0D0C0")),
        ),
        slides = listOf(
            SlideSpec(
                id = "hub",
                beats = List(2) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 100.0, y = 40.0, w = 120.0, h = 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#C02020")),
                        builds = listOf(Build.Enter(beat = 1, effect = "appear")),
                    ),
                ),
            ),
            SlideSpec(id = "skipped", skipped = true),
            SlideSpec(id = "back", reprise = "hub", beats = List(3) { BeatSpec() }),
        ),
    )

    private fun storyboard(themeName: String) =
        buildPdfExportStoryboard(document, DocumentRenderConfig(themeName = themeName, reducedMotion = true))

    @Test
    fun `the export has every step that plays and no skipped slide`() {
        val expected = listOf(Storyboard.Index(0, 0), Storyboard.Index(0, 1), Storyboard.Index(1, 0))
        assertEquals(expected, storyboard("dark").indices.toList())
    }

    @Test
    fun `an exported image shows its own step in the theme on stage`() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("export-storyboard")
        try {
            val exporter = StoryboardImageExporter()
            for ((theme, canvas) in listOf("dark" to 0x101820, "light" to 0xE0D0C0)) {
                val storyboard = storyboard(theme)
                val middles = listOf(
                    Storyboard.Index(0, 0) to canvas,
                    Storyboard.Index(0, 1) to BOX_COLOR,
                    Storyboard.Index(1, 0) to BOX_COLOR,
                )
                for ((frame, middle) in middles) {
                    val file = dir.resolve("$theme-${frame.sceneIndex}-${frame.frameIndex}.png")
                    exporter.exportAsImage(storyboard, frame, file)
                    assertNull(exporter.status, "the export of $frame succeeds")
                    val image = assertNotNull(ImageIO.read(file.toFile()))
                    assertEquals(320 to 180, image.width to image.height)
                    assertColor(canvas, image.getRGB(10, 10), "the background of $frame in $theme")
                    assertColor(middle, image.getRGB(160, 90), "the middle of $frame in $theme")
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertColor(expected: Int, actual: Int, what: String) {
        val isSame = listOf(16, 8, 0).all { shift -> abs(((expected shr shift) and 0xFF) - ((actual shr shift) and 0xFF)) <= 2 }
        assertTrue(isSame, "$what is ${(actual and 0xFFFFFF).toString(16)}, not ${expected.toString(16)}")
    }

    private companion object {
        const val BOX_COLOR = 0xC02020
    }
}
