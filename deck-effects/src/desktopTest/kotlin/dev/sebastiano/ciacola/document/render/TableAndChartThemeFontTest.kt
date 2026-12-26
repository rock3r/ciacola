package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.ResolvedFontFace
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Tables and charts draw their text in the font and the axes of the theme's `body` role. */
class TableAndChartThemeFontTest {

    private val firstTable = """"table": { "rows": [["Head", "Name"], ["Hamburg", "Gate"]] }"""
    private val secondTable = """"table": { "rows": [["Head", "Name"], ["Gate", "Hamburg"]] }"""
    private fun chart(type: String, values: String = "5, 20") =
        """"chart": { "type": "$type", "categories": ["Hamburg", "Gate"], "colors": ["#FF0000"], "series": [{ "name": "s", "values": [$values] }] }"""

    /** Two slides with the same node [payload] and [arriving], joined by a Magic Move. [change] is a `change` build's `set`. */
    private fun deck(payload: String, body: TextStyleOverride?, arriving: String = payload, change: String? = null): DeckDocument {
        val builds = change?.let { """[{ "kind": "change", "beat": 1, "durationMs": 1000, "curve": "linear", "set": { $it } }]""" } ?: "[]"
        val json = """
            {
              "format": 1, "id": "theme-font", "title": "Theme font",
              "stage": { "width": 480, "height": 270 },
              "themes": { "t": { "colors": { "background": "#000000", "foreground": "#FFFFFF" } } },
              "defaultTheme": "t",
              "slides": [
                { "id": "a", "beats": [{}, {}], "transition": { "type": "magicMove", "durationMs": 1000 },
                  "nodes": [{ "id": "n", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 }, $payload, "builds": $builds }] },
                { "id": "b", "beats": [{}],
                  "nodes": [{ "id": "n", "frame": { "x": 0, "y": 0, "w": 480, "h": 270 }, $arriving }] }
              ]
            }
        """.trimIndent()
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
        return decoded.copy(fonts = listOf(BundledFontCatalog.Fredoka)).withBody(body)
    }

    private fun DeckDocument.withBody(body: TextStyleOverride?): DeckDocument =
        copy(themes = themes.mapValues { (_, theme) -> theme.copy(typography = if (body == null) emptyMap() else mapOf("body" to body)) })

    private fun <T> DeckDocument.staged(block: (DocumentStageHarness) -> T): T = DocumentStageHarness(this).use(block)

    private fun DeckDocument.atRest(): RenderedFrame = staged { it.jumpAndSettle(Storyboard.Index(0, 0)) }

    private val fredoka = TextStyleOverride(font = "Fredoka")

    private fun assertFramesDiffer(a: RenderedFrame, b: RenderedFrame, message: String) {
        val diff = diffFrames(a, b, tolerance = 40)
        assertTrue(diff.differingPixels > 40, "$message, but only ${diff.differingPixels} pixels differ")
    }

    /** A pie is not here: it draws no text. */
    private val payloads = listOf(
        "table" to firstTable,
        "bar chart" to chart("bar"),
        "line chart" to chart("line"),
    )

    @Test
    fun `tables and charts draw in the body font of the theme`() {
        for ((name, payload) in payloads) {
            assertFramesDiffer(deck(payload, body = null).atRest(), deck(payload, fredoka).atRest(), "$name: the body font changes the text")
        }
    }

    @Test
    fun `tables and charts use the axes of the body role`() {
        for ((name, payload) in payloads) {
            val narrow = deck(payload, fredoka.copy(axes = mapOf("wdth" to 75.0))).atRest()
            val wide = deck(payload, fredoka.copy(axes = mapOf("wdth" to 125.0))).atRest()
            assertFramesDiffer(narrow, wide, "$name: the width axis changes the text")
        }
    }

    @Test
    fun `chart labels follow the weight axis of the body role`() {
        for (type in listOf("bar", "line")) {
            val light = deck(chart(type), fredoka.copy(axes = mapOf("wght" to 300.0))).atRest()
            val bold = deck(chart(type), fredoka.copy(axes = mapOf("wght" to 700.0))).atRest()
            assertFramesDiffer(light, bold, "$type chart: the weight axis changes the labels")
        }
    }

    @Test
    fun `a change build and a Magic Move keep the body font`() {
        val cases = listOf(
            Triple("table", firstTable, secondTable),
            Triple("chart", chart("bar"), chart("bar", values = "20, 5")),
        )
        for ((name, before, after) in cases) {
            fun change(body: TextStyleOverride?) =
                deck(before, body, change = after).staged { it.seekSegment(it.valueStateIndex(0, 0), 0.5f) }
            fun move(body: TextStyleOverride?) =
                deck(before, body, arriving = after).staged { it.seekSegment(it.crossFromStateIndex(0), 0.5f) }
            assertFramesDiffer(change(null), change(fredoka), "$name: the body font shows during a change")
            assertFramesDiffer(move(null), move(fredoka), "$name: the body font shows during a Magic Move")
        }
    }

    @Test
    fun `a new body font replaces the text already on the stage`() {
        for ((name, payload) in payloads) {
            val expected = deck(payload, fredoka).atRest()
            deck(payload, body = null).staged { h ->
                val before = h.jumpAndSettle(Storyboard.Index(0, 0))
                assertTrue(h.onUiThread { h.store.edit("Body font") { it.withBody(fredoka) } }, "$name: the edit applies")
                val after = h.settle()
                assertFramesDiffer(before, after, "$name: the text changes with the theme")
                assertFramesEqual(expected, after, "$name: the stage shows what a fresh one shows")
            }
        }
    }

    @Test
    fun `without a body font the other body fields change nothing`() {
        val noFont = TextStyleOverride(size = 90.0, weight = 900, italic = true, axes = mapOf("wdth" to 75.0, "wght" to 300.0))
        for ((name, payload) in payloads) {
            assertFramesEqual(deck(payload, body = null).atRest(), deck(payload, noFont).atRest(), name)
        }
    }

    /** The look of a table with 20-unit text in a deck whose `body` role is [body], and the deck's font resolver. */
    private fun resolvedLook(body: TextStyleOverride?): Pair<TableLook, DeckFontResolver> {
        val doc = deck(firstTable, body)
        val fonts = assertNotNull(createDocumentFontResolver(doc, bundledFontsDirPath()))
        val theme = resolveDeckTheme(doc)
        val resolver = DocumentColorResolver(themeSpec = resolveActiveThemeSpec(doc), baseTheme = theme, fontResolverHandle = fonts)
        return tableLook(TablePayload(rows = listOf(listOf("A")), textSize = 20.0), theme, resolver, Density(1f)) to fonts
    }

    @Test
    fun `without a body font a table keeps the text styles of the preset`() {
        val preset = resolveDeckTheme(deck(firstTable, body = null)).defaultContentTextStyle()
        val (look, _) = resolvedLook(body = null)
        val sized = preset.merge(TextStyle(color = look.text.color, fontSize = 20.sp, lineHeight = (20.0 * TablePayload.LINE_HEIGHT_FACTOR).sp))
        assertEquals(sized.copy(fontWeight = FontWeight.Normal), look.text)
        assertEquals(sized.copy(fontWeight = FontWeight.Bold), look.headerText)
    }

    @Test
    fun `rows stay regular and headers bold for any weight axis of the body role`() {
        for (wght in listOf(300.0, 700.0)) {
            val (look, fonts) = resolvedLook(fredoka.copy(axes = mapOf("wght" to wght, "wdth" to 75.0)))
            fun face(style: TextStyle): ResolvedFontFace {
                val family = assertNotNull(fonts.findResolvedFamily(style.fontFamily), "the text uses a font of the deck")
                assertEquals("Fredoka", family.familyName)
                return assertNotNull(family.resolveFace(assertNotNull(style.fontWeight)))
            }
            for ((style, weight) in listOf(look.text to FontWeight.Normal, look.headerText to FontWeight.Bold)) {
                assertEquals(weight, style.fontWeight, "wght $wght")
                assertEquals(weight.weight, face(style).weight, "wght $wght: the face has the weight of the style")
                assertEquals(mapOf("wdth" to 75f), face(style).axisCoordinates, "wght $wght: the width applies, the weight axis does not")
                assertEquals(20.sp, style.fontSize, "the table keeps its own text size")
            }
        }
    }
}
