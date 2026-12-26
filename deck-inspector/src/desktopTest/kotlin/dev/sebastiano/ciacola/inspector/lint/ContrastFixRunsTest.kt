package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** The contrast fix changes the words that are hard to read, and only those. */
class ContrastFixRunsTest {

    private val solid = Fill.Solid("#111111")
    private val gradient = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, "#101010"), GradientStop(1.0, "#181818"))))

    private fun deck(background: Fill, color: String?, vararg runs: TextRun) = DeckDocument(
        id = "contrast-fix-runs",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                background = background,
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "label",
                        frame = FrameSpec(x = 200.0, y = 300.0, w = 1200.0, h = 100.0),
                        text = TextPayload(value = RichTextValue.Runs(runs.toList()), color = color, size = 60.0),
                    ),
                ),
            ),
        ),
    )

    private fun contrastIssue(document: DeckDocument): DocumentLintIssue? = runBlocking {
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues.singleOrNull { it.code == "LOW_CONTRAST" } }
    }

    private fun fix(document: DeckDocument): DeckDocument {
        val patch = assertNotNull(lintFixPatch(assertNotNull(contrastIssue(document)), document), "the issue has a fix")
        return DocumentThemeResolver.updateNodeInSlide(document, "s1", "label") { JsonMergePatch.applyEditAtBeat(it, 0, patch, emptySet()) }
    }

    private fun DeckDocument.text() = slides.single().nodes.single().text!!

    private fun DeckDocument.runColors() = (text().value as RichTextValue.Runs).runs.map { it.color }

    @Test
    fun `one dark word turns readable and the other words keep their colours`() {
        for (background in listOf(solid, gradient)) {
            val fixed = fix(deck(background, "#FFD54F", TextRun("Fast "), TextRun("and quiet ", color = "#1A1A1A"), TextRun("today", color = "#80DEEA")))
            assertEquals(listOf(null, "foreground", "#80DEEA"), fixed.runColors())
            assertEquals("#FFD54F", fixed.text().color)
            assertNull(contrastIssue(fixed), "the text is readable after the fix")
        }
    }

    @Test
    fun `a dark word in a text that has the foreground colour can be fixed too`() {
        val fixed = fix(deck(solid, "foreground", TextRun("Fast "), TextRun("and quiet", color = "#1A1A1A")))
        assertEquals(listOf(null, "foreground"), fixed.runColors())
        assertNull(contrastIssue(fixed))
    }

    @Test
    fun `words that take a dark colour from the whole text turn readable and a readable word keeps its colour`() {
        val fixed = fix(deck(solid, "#1A1A1A", TextRun("Fast "), TextRun("and quiet", color = "#80DEEA")))
        assertEquals(listOf("foreground", "#80DEEA"), fixed.runColors())
        assertNull(contrastIssue(fixed))
    }

    @Test
    fun `a large word that is easy enough to read keeps its colour when a small one is not`() {
        // Both are under 4.5:1 and over 3:1, and the large word has the lower contrast of the two.
        val document = deck(solid, "#6B6B6B", TextRun("Large "), TextRun("small", color = "#757575", size = 36.0))
        assertEquals(listOf(null, "foreground"), fix(document).runColors())
        assertEquals("Low text contrast (4.10:1)", contrastIssue(document)?.title, "the finding is about the small word")
    }

    @Test
    fun `a large word keeps its colour when only a small word in the same colour is hard to read`() {
        for (background in listOf(solid, gradient)) {
            val fixed = fix(deck(background, "#6B6B6B", TextRun("Large "), TextRun("small", size = 36.0)))
            assertEquals(listOf(null, "foreground"), fixed.runColors())
            assertNull(contrastIssue(fixed))
        }
    }

    @Test
    fun `there is no fix when the word already has the foreground colour`() {
        // White letters on a white highlight: the foreground colour does not help.
        val document = deck(solid, "#FFD54F", TextRun("Fast "), TextRun("quiet", color = "foreground", background = "#FFFFFF"))
        assertNull(lintFixPatch(assertNotNull(contrastIssue(document)), document))
    }
}
