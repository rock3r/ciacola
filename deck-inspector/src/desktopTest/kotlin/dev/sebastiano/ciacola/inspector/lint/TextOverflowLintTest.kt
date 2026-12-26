package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The deck lint reports a fixed-height text frame whose text does not fit, once per frame (#284). */
class TextOverflowLintTest {

    private val longCopy = "A long paragraph that wraps across many lines in a narrow frame, far more than one line can hold."

    private fun textNode(id: String, y: Double, h: Double?, value: String, layout: String? = null, autofit: Boolean? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 420.0, h = h),
        text = TextPayload(value = RichTextValue.Plain(value), size = 40.0, color = "#F5F5F5", layout = layout, autofit = autofit),
    )

    private val doc = DeckDocument(
        id = "text-overflow",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = Fill.Solid("#111111"),
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    textNode("tall", y = 80.0, h = 60.0, value = longCopy),
                    textNode("fits", y = 400.0, h = 80.0, value = "Short"),
                    textNode("box", y = 560.0, h = null, value = longCopy, layout = TextLayouts.BOX),
                    textNode("shrinks", y = 800.0, h = 60.0, value = longCopy, autofit = true),
                ),
            ),
        ),
    )

    @Test
    fun `text and code that do not fit are reported in each theme`() = runBlocking {
        val code = NodeSpec(
            id = "code",
            frame = FrameSpec(x = 700.0, y = 80.0, w = 80.0, h = 40.0),
            code = CodePayload(value = "fun main() = println(1)\nfun other() = println(2)", language = "kotlin"),
        )
        val slide = doc.slides.single()
        val twoThemes = doc.copy(
            themes = doc.themes + ("light" to DeckThemeSpec(preset = "keynoteLight")),
            slides = listOf(slide.copy(background = null, beats = listOf(BeatSpec()), nodes = listOf(slide.nodes.first(), code))),
        )
        DocumentDeckLintEngine().use { engine ->
            val issues = engine.lintFullDeck(twoThemes, themeNames = listOf("dark", "light")).issues
            for (rule in listOf(DocumentTextOverflowLint.CODE, "CODE_NATURAL_SIZE_EXCEEDS_BOX")) {
                assertEquals(listOf("dark", "light"), issues.filter { it.code == rule }.map { it.themeName }, rule)
            }
        }
    }

    @Test
    fun `a fixed-height frame with too much text gets one warning, and the others get none`() = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            val issues = engine.lintSingleSlide(doc, 0, includeStructuralInsights = false).issues
                .filter { it.code == DocumentTextOverflowLint.CODE }
            assertEquals(listOf("tall"), issues.map { it.nodeId }, "got: $issues")
            val issue = issues.single()
            assertEquals(LintSeverity.Warning, issue.severity)
            assertEquals(0, issue.beatIndex, "reported once, at the first build where it overflows")
            assertFalse(issue.detail.contains("paragraph"), "the issue never repeats the slide text")
            assertTrue(issue.stageBounds.width > 0f)
            assertTrue(plainLintSentence(issue, doc).contains("doesn’t fit inside its frame"))
        }
    }
}
