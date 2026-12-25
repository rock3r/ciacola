package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * "Text too small" looks at the smallest words as the slide draws them. The minimum is 14 sp, which is
 * 28 slide units.
 */
class TinyTextLintTest {

    private fun text(
        value: RichTextValue = RichTextValue.Plain("Some words"),
        size: Double = 40.0,
        scale: ScaleValue? = null,
        rotation: Double = 0.0,
        color: String = "#FFFFFF",
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = "note",
        name = "Note",
        frame = FrameSpec(x = 300.0, y = 300.0, w = 600.0, h = 200.0),
        scale = scale,
        rotation = rotation,
        text = TextPayload(value = value, size = size, color = color),
        builds = builds,
    )

    private fun group(child: NodeSpec, scale: ScaleValue) = NodeSpec(
        id = "group",
        frame = FrameSpec(x = 200.0, y = 100.0, w = 1200.0, h = 800.0),
        scale = scale,
        stack = ContainerPayload(children = listOf(child)),
    )

    private fun runs(vararg runs: TextRun) = RichTextValue.Runs(runs.toList())

    private fun deck(node: NodeSpec, steps: Int = 1) = DeckDocument(
        id = "tiny-text-lint",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "s1", background = Fill.Solid("#111111"), beats = List(steps) { BeatSpec() }, nodes = listOf(node)),
        ),
    )

    private fun issues(document: DeckDocument, code: String = "TINY_STAGE_TEXT"): List<DocumentLintIssue> = runBlocking {
        DocumentDeckLintEngine().use { engine -> engine.lintFullDeck(document).issues.filter { it.code == code } }
    }

    /** What the Issues panel says about text that is too small in [node]. */
    private fun sentences(node: NodeSpec): List<String> = deck(node).let { document -> issues(document).map { plainLintSentence(it, document) } }

    private fun tooSmall(size: String, subject: String = "\u201CNote\u201D") =
        listOf("$subject is too small to read from the room ($size, needs 14sp).")

    @Test
    fun `a few small words in a large text are found`() {
        val node = text(runs(TextRun("Large and "), TextRun("small", size = 16.0), TextRun(" and "), TextRun("smaller", size = 12.0)))
        assertEquals(tooSmall("6sp", subject = "Part of \u201CNote\u201D"), sentences(node))
    }

    @Test
    fun `text whose words are all small is too small as a whole`() {
        assertEquals(tooSmall("8sp"), sentences(text(runs(TextRun("Small ", size = 16.0), TextRun("words", size = 20.0)))))
    }

    @Test
    fun `text whose words all have a larger size of their own is not too small`() {
        val node = text(runs(TextRun("Large ", size = 40.0), TextRun("words", size = 60.0)), size = 20.0)
        assertEquals(emptyList(), sentences(node))
    }

    @Test
    fun `text that is scaled down is too small`() {
        assertEquals(tooSmall("10sp with its scale"), sentences(text(scale = ScaleValue.Uniform(0.5))))
    }

    @Test
    fun `text in a container that is scaled down is too small`() {
        val child = text(size = 80.0, scale = ScaleValue.Uniform(0.5))
        assertEquals(tooSmall("10sp with its scale"), sentences(group(child, ScaleValue.Uniform(0.5))))
    }

    @Test
    fun `small text that is scaled up is large enough`() {
        assertEquals(emptyList(), sentences(text(size = 20.0, scale = ScaleValue.Uniform(2.0))))
    }

    @Test
    fun `the height of the letters counts when the two scales are different`() {
        assertEquals(tooSmall("10sp with its scale"), sentences(text(scale = ScaleValue.NonUniform(1.0, 0.5))))
        // The letters of text turned on its side lie along the width of the container.
        assertEquals(tooSmall("10sp with its scale"), sentences(group(text(rotation = 90.0), ScaleValue.NonUniform(0.5, 1.0))))
    }

    @Test
    fun `text is too small only on the step that scales it down`() {
        val shrink = Build.Change(beat = 1, set = buildJsonObject { put("scale", 0.5) })
        assertEquals(listOf(1), issues(deck(text(builds = listOf(shrink)), steps = 2)).map { it.beatIndex })
    }

    @Test
    fun `a size just under the minimum is not rounded up to it`() {
        assertEquals(tooSmall("13.5sp"), sentences(text(size = 27.0)))
    }

    // The tests below also pass without the change. They guard against warnings that are not true.

    @Test
    fun `text that is squeezed or mirrored keeps its height`() {
        assertEquals(emptyList(), sentences(text(scale = ScaleValue.NonUniform(0.5, 1.0))))
        assertEquals(emptyList(), sentences(text(scale = ScaleValue.NonUniform(1.0, -1.0))))
    }

    @Test
    fun `text at exactly the minimum passes and small spaces do not count`() {
        assertEquals(emptyList(), sentences(text(size = 40.0, scale = ScaleValue.Uniform(0.7))))
        assertEquals(emptyList(), sentences(text(runs(TextRun("Large"), TextRun(" ", size = 8.0), TextRun("words")))))
    }

    @Test
    fun `the zoom of a loupe does not make the text around its lens larger`() {
        val loupe = NodeSpec(
            id = "loupe",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 1200.0, h = 800.0),
            loupe = LoupePayload(children = listOf(text(size = 20.0)), target = "note", zoom = 3.0),
        )
        assertEquals(tooSmall("10sp"), sentences(loupe))
    }

    @Test
    fun `text that is too small has no automatic fix`() {
        val document = deck(text(size = 20.0))
        val issue = issues(document).single()
        assertEquals(emptyList(), lintFixOptions(issue))
        assertEquals(null, lintFixPatch(issue, document))
    }

    @Test
    fun `small words in a transparent colour do not count`() {
        val invisible = TextRun("small", size = 16.0, color = "#00000000")
        assertEquals(emptyList(), sentences(text(runs(TextRun("Large and "), invisible))))
        val visible = TextRun("small", size = 20.0)
        assertEquals(tooSmall("10sp", "Part of \u201CNote\u201D"), sentences(text(runs(TextRun("Large and "), visible, invisible))))
    }

    @Test
    fun `the contrast limit does not follow the scale of the text`() {
        // #6B6B6B on #111111 is about 3.5:1: enough for large text (24 sp), not for smaller text.
        assertEquals(emptyList(), issues(deck(text(size = 60.0, scale = ScaleValue.Uniform(0.4), color = "#6B6B6B")), "LOW_CONTRAST"))
    }
}
