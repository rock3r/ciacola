package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Characters that neither the deck's fonts nor the computer have show as empty boxes, so the check says so. */
class MissingLettersLintTest {
    private fun text(value: String, font: String? = null) =
        NodeSpec(id = "title", frame = FrameSpec(100.0, 100.0, 800.0, 100.0), text = TextPayload(RichTextValue.Plain(value), font = font))

    private fun deck(vararg nodes: NodeSpec, skipped: Boolean = false) = DeckDocument(
        id = "talk",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        fonts = BundledFontCatalog.Inter,
        slides = listOf(SlideSpec(id = "s1", skipped = skipped, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
    )

    /** What the check says on a computer without any font. */
    private fun issues(deck: DeckDocument): List<DocumentIssue> = missingLetterIssues(deck, fontsDir = null) { false }

    @Test
    fun `it names the scripts that no font has`() {
        val issue = issues(deck(text("Hello 한국어 สวัสดี 한"))).single()
        assertEquals(NO_FONT_FOR_CHARACTERS, issue.code)
        assertEquals("s1/title", issue.address)
        assertTrue("no font for Hangul, Thai." in issue.message, issue.message)
    }

    @Test
    fun `characters of an installed font are fine`() {
        assertEquals(emptyList(), missingLetterIssues(deck(text("한국어")), fontsDir = null) { true })
    }

    @Test
    fun `characters of the deck's font are fine`() {
        assertEquals(emptyList(), issues(deck(text("Ελληνικά Русский → ✓", font = "Inter"))))
        assertEquals(emptyList(), issues(deck(text("Ελληνικά Русский"))), "text without a font uses Inter")
    }

    @Test
    fun `characters that draw nothing are fine`() {
        assertEquals(emptyList(), issues(deck(text("a\u200Db\uFE0F\u2003c\u2028d"))))
    }

    @Test
    fun `it looks in runs, code, tables and charts`() {
        val korean = "한국어"
        val nodes = listOf(
            NodeSpec(id = "runs", text = TextPayload(RichTextValue.Runs(listOf(TextRun("Hello "), TextRun(korean))))),
            NodeSpec(id = "code", code = CodePayload("val a = \"$korean\"")),
            NodeSpec(id = "table", table = TablePayload(rows = listOf(listOf("a", korean)))),
            NodeSpec(id = "chart", chart = ChartPayload(categories = listOf(korean))),
        )
        assertEquals(nodes.map { it.id }, issues(deck(*nodes.toTypedArray())).map { it.nodeId })
    }

    @Test
    fun `a text that a later step brings is reported on that step`() {
        val change = Build.Change(beat = 1, set = Json.parseToJsonElement("""{"text":{"value":"한국어"}}""").jsonObject)
        val issue = issues(deck(text("Hello").copy(builds = listOf(change)))).single()
        assertEquals(1, issue.beat)
    }

    @Test
    fun `a skipped slide is not checked`() {
        assertEquals(emptyList(), issues(deck(text("한국어"), skipped = true)))
    }

    /** No font has this character, because Unicode keeps it free for private use. */
    @Test
    fun `the deck check asks the real fonts of the computer`() {
        val report = runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(deck(text("Hello \uDBFF\uDFFD"))) } }
        val issue = report.issues.single { it.code == NO_FONT_FOR_CHARACTERS }
        assertEquals("title", issue.nodeId)
        assertTrue("no font for some symbols." in issue.detail, issue.detail)
    }
}
