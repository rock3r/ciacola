package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * The contrast check draws the slide into a 16:9 picture. The pixels behind a text must be the right ones on a
 * stage of any shape.
 */
class StageShapeContrastTest {

    /** A gradient, so that the check needs the picture and not only the colours in the deck. */
    private val light = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#F4F4F4"), GradientStop(1.0, "#FAFAFA"))))

    private fun lowContrast(stage: StageSize, color: String, frame: FrameSpec): List<DocumentLintIssue> = runBlocking {
        val document = DeckDocument(
            id = "stage-shape-contrast",
            stage = stage,
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    background = light,
                    nodes = listOf(
                        NodeSpec(
                            id = "label",
                            frame = frame,
                            text = TextPayload(value = RichTextValue.Plain("Label"), color = color, size = 60.0),
                        ),
                    ),
                ),
            ),
        )
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues.filter { it.code == "LOW_CONTRAST" } }
    }

    private val shapes = listOf(StageSize(1920, 1080), StageSize(1080, 1920), StageSize(1080, 1080), StageSize(1440, 1080), StageSize(2560, 1080))

    @Test
    fun `dark text on a light slide is readable on a stage of any shape`() {
        for (stage in shapes) {
            assertEquals(emptyList(), lowContrast(stage, "#101010", FrameSpec(x = 60.0, y = 80.0, w = 600.0, h = 120.0)), "$stage")
        }
    }

    @Test
    fun `light text on a light slide is reported at its place on a stage of any shape`() {
        for (stage in shapes) {
            val x = stage.width / 2.0
            val y = stage.height / 2.0
            val issue = lowContrast(stage, "#FFFFFF", FrameSpec(x = x, y = y, w = 400.0, h = 120.0)).singleOrNull()
            assertTrue(issue != null, "white text on $stage has an issue")
            assertEquals(x.toFloat(), issue.stageBounds.left, 24f, "left on $stage")
            assertTrue(issue.stageBounds.top in y.toFloat() - 24f..y.toFloat() + 120f, "top on $stage: ${issue.stageBounds}")
        }
    }
}
