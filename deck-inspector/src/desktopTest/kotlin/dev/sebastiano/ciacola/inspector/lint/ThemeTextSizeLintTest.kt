package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** Text without a size of its own is checked at the size that the theme draws it at: 2 units per sp. */
class ThemeTextSizeLintTest {

    private fun text(id: String, y: Double, style: String, color: String = "#FFFFFF", size: Double? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 900.0),
        text = TextPayload(value = RichTextValue.Plain("One line"), style = style, color = color, size = size),
    )

    private fun code(id: String, x: Double, h: Double, fit: String? = null, line: String = "val a = 1") = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 100.0, w = 800.0, h = h),
        code = CodePayload(value = List(10) { line }.joinToString("\n"), fit = fit),
    )

    /** The nodes that the check [code] flags. */
    private fun flagged(code: String, vararg nodes: NodeSpec, typography: Map<String, TextStyleOverride> = emptyMap()): List<String?> = runBlocking {
        val document = DeckDocument(
            id = "theme-text-size",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = typography)),
            slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#111111"), nodes = nodes.toList())),
        )
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues.filter { it.code == code }.map { it.nodeId } }
    }

    @Test
    fun `body text counts as large text for contrast`() {
        // #6B6B6B on #111111 is about 3.5:1: enough for large text (24 sp), not for smaller text. Body is 30 sp.
        assertEquals(emptyList(), flagged("LOW_CONTRAST", text("body", y = 200.0, style = "body", color = "#6B6B6B")))
    }

    @Test
    fun `a caption is not smaller than the stage minimum`() {
        // The minimum is 14 sp, and a caption is 15 sp.
        assertEquals(emptyList(), flagged("TINY_STAGE_TEXT", text("caption", y = 200.0, style = "caption")))
    }

    @Test
    fun `the height of text follows the size it is drawn at`() {
        // A body line is 80 units high, so it leaves the 1080 stage. A line of 28 units stays inside.
        val issues = flagged(
            "STAGE_OUT_OF_BOUNDS",
            text("body", y = 1030.0, style = "body"),
            text("small", y = 1030.0, style = "body", size = 28.0),
        )
        assertEquals(listOf<String?>("body"), issues)
    }

    @Test
    fun `the height of code follows the size it is drawn at`() {
        // Ten lines are 720 units high, or 520 in compact code, plus the padding of the card.
        val issues = flagged(
            "CODE_NATURAL_SIZE_EXCEEDS_BOX",
            code("code", x = 100.0, h = 700.0),
            code("compact", x = 1000.0, h = 700.0, fit = "compact"),
        )
        assertEquals(listOf<String?>("code"), issues)
    }

    @Test
    fun `code that shrinks to the width of its frame fits`() {
        // 28 columns are about 940 units wide at full size. At 78% they fit in 800.
        val line = "val answer = listOf(1, 2, 3)"
        assertEquals(
            listOf<String?>("fixed"),
            flagged(
                "CODE_NATURAL_SIZE_EXCEEDS_BOX",
                code("fixed", x = 100.0, h = 900.0, line = line),
                code("shrinks", x = 1000.0, h = 900.0, fit = "shrinkToWidth", line = line),
            ),
        )
    }

    private fun codeLine(columns: Int, w: Double, padding: Double? = null) = NodeSpec(
        id = "line",
        frame = FrameSpec(x = 100.0, y = 100.0, w = w, h = 400.0),
        code = CodePayload(value = "val answer = " + "1".repeat(columns - 13), surface = padding?.let { SurfaceSpec(padding = PaddingSpec(it)) }),
    )

    @Test
    fun `code that the padding of its card pushes out of the frame is found`() {
        // 20 columns are about 650 units wide, and the default card has 72 units of padding on each side.
        assertEquals(listOf<String?>("line"), flagged("CODE_NATURAL_SIZE_EXCEEDS_BOX", codeLine(columns = 20, w = 760.0)))
    }

    @Test
    fun `code that fits its frame with a little room is not flagged`() {
        // 40 columns are about 1300 units wide, plus 48 of padding.
        assertEquals(emptyList(), flagged("CODE_NATURAL_SIZE_EXCEEDS_BOX", codeLine(columns = 40, w = 1375.0, padding = 24.0)))
    }

    @Test
    fun `the line endings of code do not change its size`() {
        fun size(lineEnd: String): Pair<Double, Double> {
            val node = NodeSpec(id = "code", code = CodePayload(value = listOf("val a = 1", "val b = 2").joinToString(lineEnd)))
            return DocumentDeckLintLayout.estimateCodeNaturalSize(node, DeckThemeSpec(preset = "stageDark"))
        }
        assertEquals(size("\n"), size("\r\n"), "Windows")
        assertEquals(size("\n"), size("\r"), "old Mac")
    }

    @Test
    fun `a size that the theme sets does not keep the line height of the preset`() {
        val typography = mapOf("body" to TextStyleOverride(size = 28.0), "code" to TextStyleOverride(size = 20.0))
        assertEquals(emptyList(), flagged("STAGE_OUT_OF_BOUNDS", text("body", y = 1030.0, style = "body"), typography = typography))
        assertEquals(emptyList(), flagged("CODE_NATURAL_SIZE_EXCEEDS_BOX", code("code", x = 100.0, h = 440.0), typography = typography))
    }
}
