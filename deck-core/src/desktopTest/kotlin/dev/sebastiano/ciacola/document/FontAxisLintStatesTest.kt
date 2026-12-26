package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The font axis warnings for the weight that words take over, and for text that changes on a later step. */
class FontAxisLintStatesTest {

    private fun deck(text: TextPayload, vararg builds: Build, themes: Map<String, DeckThemeSpec> = emptyMap()) = DeckDocument(
        id = "axis-states",
        themes = themes,
        fonts = listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.NanumPenScript),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(4) { BeatSpec() },
                nodes = listOf(NodeSpec(id = "headline", text = text, builds = builds.toList())),
            ),
        ),
    )

    private fun fredoka(axes: Map<String, Double> = emptyMap(), vararg runs: TextRun = arrayOf(TextRun("Words"))) =
        TextPayload(value = RichTextValue.Runs(runs.toList()), font = "Fredoka", axes = axes)

    private fun change(beat: Int, text: String) =
        Build.Change(beat = beat, set = Json.parseToJsonElement("""{ "text": $text }""").jsonObject)

    private fun resolverFor(document: DeckDocument): DeckFontResolver {
        val fontsDir = listOf(
            File("deck/src/desktopMain/resources/fonts"),
            File("../deck/src/desktopMain/resources/fonts"),
        ).first { it.isDirectory }
        return DeckFontResolver(
            declarations = document.fonts,
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    private fun lint(document: DeckDocument) = DeckFontAxisLint.validate(document, resolverFor(document))

    @Test
    fun `words in a font with no weight axis take over the weight of the text around them`() {
        fun issues(nodeAxes: Map<String, Double>, run: TextRun) = lint(deck(fredoka(nodeAxes, TextRun("Fredoka "), run)))
        val static = TextRun("Nanum", font = "Nanum Pen Script")

        assertEquals(emptyList(), issues(mapOf("wght" to 600.0), static))

        val width = issues(mapOf("wght" to 600.0, "wdth" to 80.0), static).single()
        assertEquals(DeckFontAxisLint.CODE_AXES_IGNORED, width.code)
        assertTrue("declares axes [wdth] but" in width.message, width.message)

        val own = issues(mapOf("wght" to 600.0), static.copy(axes = mapOf("wght" to 500.0))).single()
        assertEquals(DeckFontAxisLint.CODE_AXES_IGNORED, own.code)
        assertTrue("declares axes [wght] but" in own.message, own.message)
    }

    @Test
    fun `a text in a static font does not draw at the weight axis of its role`() {
        val role = TextStyleOverride(font = "Fredoka", weight = 400, axes = mapOf("wght" to 600.0))
        val document = deck(
            TextPayload(value = RichTextValue.Plain("Words"), style = "body", font = "Nanum Pen Script"),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to role))),
        )
        val issue = lint(document).single()
        assertEquals(DeckFontAxisLint.CODE_AXES_IGNORED, issue.code)
        assertTrue("[wght]" in issue.message, issue.message)
    }

    @Test
    fun `axes that only a change sets are checked on its step`() {
        val inNode = deck(fredoka(), change(2, """{ "axes": { "wdth": 200 } }"""))
        val inRun = deck(fredoka(), change(2, """{ "value": [{ "text": "Wide", "axes": { "wdth": 200 } }] }"""))
        for (document in listOf(inNode, inRun)) {
            assertTrue(DeckFontAxisLint.declaresAxes(document))
            val issue = lint(document).single()
            assertEquals(DeckFontAxisLint.CODE_AXIS_OUT_OF_RANGE, issue.code)
            assertEquals(listOf("s0/headline", "headline", 2), listOf(issue.address, issue.nodeId, issue.beat))
        }
        assertTrue(!DeckFontAxisLint.declaresAxes(deck(fredoka(), change(2, """{ "axes": null, "size": 80 }"""))))
    }

    @Test
    fun `a change to a static font is checked with the axes that the text already has`() {
        val issue = lint(deck(fredoka(mapOf("wdth" to 80.0)), change(1, """{ "font": "Nanum Pen Script" }"""))).single()
        assertEquals(DeckFontAxisLint.CODE_AXES_IGNORED, issue.code)
        assertEquals(1, issue.beat)
    }

    @Test
    fun `a problem is reported once for the step where it starts`() {
        val issues = lint(
            deck(
                fredoka(mapOf("wdth" to 200.0)),
                change(1, """{ "value": "Other words" }"""),
                // The file can list a later step first.
                change(3, """{ "value": "Last words" }"""),
                change(2, """{ "axes": { "GRAD": 10 } }"""),
            ),
        )
        assertEquals(
            listOf(DeckFontAxisLint.CODE_AXIS_OUT_OF_RANGE to null, DeckFontAxisLint.CODE_UNSUPPORTED_AXIS to 2),
            issues.map { it.code to it.beat },
        )
    }

    @Test
    fun `new words with the same problem do not repeat it`() {
        val issues = lint(
            deck(
                fredoka(emptyMap(), TextRun("Wide", axes = mapOf("wdth" to 200.0))),
                change(1, """{ "value": [{ "text": "Other", "axes": { "wdth": 200 } }] }"""),
                change(2, """{ "value": [{ "text": "Wider", "axes": { "wdth": 300 } }] }"""),
            ),
        )
        assertEquals(listOf(null, 2), issues.map { it.beat }, "$issues")
    }

    @Test
    fun `a change on the first step is part of how the text starts`() {
        assertEquals(emptyList(), lint(deck(fredoka(mapOf("wdth" to 200.0)), change(0, """{ "axes": { "wdth": 100 } }"""))))
        val issue = lint(deck(fredoka(), change(0, """{ "axes": { "wdth": 200 } }"""))).single()
        assertEquals(null, issue.beat)
    }

    @Test
    fun `a change that does not decode does not stop the check`() {
        val broken = change(1, """{ "axes": "wide" }""")
        val wave = Build.Emphasis(beat = 2, effect = "axisWave", durationMs = 300)
        val document = deck(fredoka(mapOf("wdth" to 200.0)), broken, wave)
        assertEquals(listOf(DeckFontAxisLint.CODE_AXIS_OUT_OF_RANGE), lint(document).map { it.code })
        assertEquals(emptyList(), DeckFontAxisLint.validateAxisEffects(document, resolverFor(document)))
    }
}
