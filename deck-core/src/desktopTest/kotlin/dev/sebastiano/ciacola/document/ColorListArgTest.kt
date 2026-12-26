package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorSchemes
import dev.sebastiano.ciacola.theme.DeckCodePalette
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.JsonPrimitive

/** The colour list format of `auroraFill`'s `colors`, its edits, and the theme swatches the editor shows. */
class ColorListArgTest {
    private val accent = ColorListArg.Entry.Token("accent")
    private val secondary = ColorListArg.Entry.Token("secondary")
    private val red = ColorListArg.Entry.Custom(Color(0xFFFF0000))

    @Test
    fun `legacy strings parse into tokens and hex colours`() {
        assertEquals(listOf(accent, secondary), ColorListArg.parse(TextGlyphPresetDeclarations.AURORA_DEFAULT_COLORS))
        assertEquals(listOf(accent, secondary), ColorListArg.parse("accent,secondary"))
        assertEquals(
            listOf(accent, secondary, ColorListArg.Entry.Custom(Color(0xFF7CE0C3))),
            ColorListArg.parse("accent, secondary, #7CE0C3"),
        )
        assertEquals(listOf(ColorListArg.Entry.Custom(Color(0x80FF9F0A)), red), ColorListArg.parse(" #80ff9f0a ,#FF0000 "))
        assertEquals(listOf(accent, ColorListArg.Entry.Invalid("not a colour"), ColorListArg.Entry.Invalid("#12")), ColorListArg.parse("accent, not a colour, #12"))
        assertEquals(listOf(accent, ColorListArg.Entry.Invalid("#F80")), ColorListArg.parse("accent, #F80"), "the stage does not draw it")
        assertEquals(emptyList(), ColorListArg.parse(null))
        assertEquals(emptyList(), ColorListArg.parse("  "))
    }

    @Test
    fun `tokens and custom colours round-trip through the string`() {
        val lists = listOf(
            listOf(accent, secondary),
            listOf(red, accent),
            listOf(ColorListArg.Entry.Custom(Color(0xFF7CE0C3)), ColorListArg.Entry.Token("code.keyword"), ColorListArg.Entry.Custom(Color(0x80102030))),
        )
        for (entries in lists) {
            val text = ColorListArg.serialize(entries)
            assertEquals(entries, ColorListArg.parse(text), text)
        }
        assertEquals("accent, secondary", ColorListArg.serialize(listOf(accent, secondary)))
        assertEquals("#FF0000, #80102030", ColorListArg.serialize(listOf(red, ColorListArg.Entry.Custom(Color(0x80102030)))))
        // A legacy string the editor has not touched reads back the same; touching it normalises the spacing and hex case.
        assertEquals("accent, #7CE0C3", ColorListArg.serialize(ColorListArg.parse("accent,#7ce0c3")))
    }

    @Test
    fun `add, remove and move keep within the bounds`() {
        val two = listOf(accent, secondary)
        val three = ColorListArg.add(two, maxSize = 3, preferredTokens = ThemeColorTokens.PICKABLE)
        assertEquals(listOf(accent, secondary, ColorListArg.Entry.Token("positive")), three)
        assertSame(three, ColorListArg.add(three, maxSize = 3, preferredTokens = ThemeColorTokens.PICKABLE))

        assertEquals(listOf(accent, ColorListArg.Entry.Token("positive")), ColorListArg.remove(three, 1, minSize = 2))
        assertSame(two, ColorListArg.remove(two, 0, minSize = 2))
        assertSame(three, ColorListArg.remove(three, 5, minSize = 2))

        assertEquals(listOf(secondary, accent, ColorListArg.Entry.Token("positive")), ColorListArg.move(three, 1, -1))
        assertEquals(listOf(secondary, ColorListArg.Entry.Token("positive"), accent), ColorListArg.move(three, 0, 2))
        assertSame(three, ColorListArg.move(three, 0, -1))
        assertSame(three, ColorListArg.move(three, 2, 1))

        assertEquals(listOf(red, secondary), ColorListArg.replace(two, 0, red))
    }

    @Test
    fun `theme swatches follow the palette, the theme colours and the preset`() {
        val slide = SlideSpec(id = "s", title = "S", palette = "warm")
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf(slide, SlideSpec(id = "plain", title = "Plain")),
            themes = mapOf(
                "dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("secondary" to "#123456", "warning" to "secondary")),
                "light" to DeckThemeSpec(preset = "keynoteLight"),
            ),
            defaultTheme = "dark",
            palettes = mapOf("warm" to SlidePaletteSpec(accent = "#FF8800")),
        )
        assertEquals(Color(0xFFFF8800), ThemeColorTokens.swatch(doc, "dark", "s", "accent"))
        assertEquals(DeckThemes.StageDarkColors.accent, ThemeColorTokens.swatch(doc, "dark", "plain", "accent"))
        assertEquals(Color(0xFF123456), ThemeColorTokens.swatch(doc, null, "plain", "secondary"))
        assertEquals(Color(0xFF123456), ThemeColorTokens.swatch(doc, "dark", "plain", "warning"), "one hop to another token")
        assertEquals(DeckThemes.KeynoteLightColors.accent, ThemeColorTokens.swatch(doc, "light", "plain", "accent"))
        assertNull(ThemeColorTokens.swatch(doc, "dark", "plain", "nope"))
        for (spelling in listOf("@accent", "@palette.accent", "palette.accent")) {
            assertEquals(Color(0xFFFF8800), ThemeColorTokens.swatch(doc, "dark", "s", spelling), spelling)
            assertEquals(DeckThemes.StageDarkColors.accent, ThemeColorTokens.swatch(doc, "dark", "plain", spelling), spelling)
        }
    }

    @Test
    fun `a theme alias keeps the slide palette, like the renderer`() {
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf(SlideSpec(id = "s", title = "S", palette = "warm")),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("warning" to "accent"))),
            defaultTheme = "dark",
            palettes = mapOf("warm" to SlidePaletteSpec(accent = "#FF8800")),
        )
        assertEquals(Color(0xFFFF8800), ThemeColorTokens.swatch(doc, "dark", "s", "warning"))
    }

    @Test
    fun `a palette value that leads nowhere leaves the theme colour`() {
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf("typo", "self", "swap").map { SlideSpec(id = it, title = it, palette = it) },
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("accent" to "#123456"))),
            defaultTheme = "dark",
            palettes = mapOf(
                "typo" to SlidePaletteSpec(accent = "acent"),
                "self" to SlidePaletteSpec(accent = "accent"),
                "swap" to SlidePaletteSpec(canvas = "ink", ink = "canvas"),
            ),
        )
        assertEquals(Color(0xFF123456), ThemeColorTokens.swatch(doc, "dark", "typo", "accent"))
        assertEquals(Color(0xFF123456), ThemeColorTokens.swatch(doc, "dark", "self", "accent"))
        assertEquals(DeckThemes.StageDarkColors.foreground, ThemeColorTokens.swatch(doc, "dark", "swap", "canvas"))
        assertEquals(DeckThemes.StageDarkColors.background, ThemeColorTokens.swatch(doc, "dark", "swap", "ink"))
    }

    @Test
    fun `theme and palette values use the renderer's literal syntax`() {
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf(SlideSpec(id = "s", title = "S", palette = "short"), SlideSpec(id = "plain", title = "Plain")),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("secondary" to "rgb(0, 128, 255)"))),
            defaultTheme = "dark",
            palettes = mapOf("short" to SlidePaletteSpec(accent = "#F80")),
        )
        assertEquals(Color(0xFFFF8800), ThemeColorTokens.swatch(doc, "dark", "s", "accent"))
        assertEquals(Color(red = 0f, green = 128f / 255f, blue = 1f), ThemeColorTokens.swatch(doc, "dark", "plain", "secondary"))
    }

    @Test
    fun `a literal at the end of a three hop chain counts, like the renderer`() {
        val chain = mapOf("warning" to "secondary", "secondary" to "positive", "positive" to "accent", "accent" to "#123456")
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf(SlideSpec(id = "s", title = "S")),
            themes = mapOf(
                "dark" to DeckThemeSpec(preset = "stageDark", colors = chain),
                "deep" to DeckThemeSpec(preset = "stageDark", colors = chain + ("accent" to "onAccent")),
            ),
            defaultTheme = "dark",
        )
        assertEquals(Color(0xFF123456), ThemeColorTokens.swatch(doc, "dark", "s", "warning"))
        // A fourth token hop is past the renderer's limit. Like the renderer, the chain then takes the
        // theme's own `accent`, which is the preset `onAccent`.
        assertEquals(DeckThemes.StageDarkColors.onAccent, ThemeColorTokens.swatch(doc, "deep", "s", "warning"))
    }

    @Test
    fun `code tokens follow the theme code scheme and its overrides, like the renderer`() {
        val github = DeckCodePalette.fromScheme(SyntaxColorSchemes.findById("github-dark")!!)
        val doc = DeckDocument(
            id = "d",
            title = "D",
            slides = listOf(SlideSpec(id = "s", title = "S")),
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    codeScheme = "github-dark",
                    colors = mapOf("secondary" to "code.keyword", "code.string" to "#112233", "code.function" to "accent"),
                ),
                "plain" to DeckThemeSpec(preset = "stageDark"),
            ),
            defaultTheme = "dark",
        )
        assertEquals(github.keyword, ThemeColorTokens.swatch(doc, "dark", "s", "code.keyword"))
        assertEquals(github.keyword, ThemeColorTokens.swatch(doc, "dark", "s", "secondary"), "a theme alias to a code token")
        assertEquals(Color(0xFF112233), ThemeColorTokens.swatch(doc, "dark", "s", "code.string"))
        assertEquals(DeckThemes.StageDarkColors.accent, ThemeColorTokens.swatch(doc, "dark", "s", "code.functionCall"))
        val defaultDark = DeckCodePalette.fromScheme(SyntaxColorSchemes.defaultFor(isLight = false))
        assertEquals(defaultDark.comment, ThemeColorTokens.swatch(doc, "plain", "s", "code.comment"))
        assertEquals(Color.Transparent, ThemeColorTokens.swatch(doc, "plain", "s", "transparent"))
    }

    @Test
    fun `a legacy fade shows as fade in and out, and editing one keeps the other`() {
        val legacy = mapOf<String, kotlinx.serialization.json.JsonElement>("fade" to JsonPrimitive(0.3), "speed" to JsonPrimitive(2))
        assertEquals(
            mapOf("speed" to JsonPrimitive(2), "fadeIn" to JsonPrimitive(0.3), "fadeOut" to JsonPrimitive(0.3)),
            TextGlyphPresetDeclarations.auroraDisplayArgs(legacy),
        )
        val edited = TextGlyphPresetDeclarations.withAuroraArg(legacy, "fadeIn", JsonPrimitive(0.1))
        assertEquals(mapOf("speed" to JsonPrimitive(2), "fadeIn" to JsonPrimitive(0.1), "fadeOut" to JsonPrimitive(0.3)), edited)
        val reset = TextGlyphPresetDeclarations.withAuroraArg(legacy, "fadeOut", null)
        assertEquals(mapOf("speed" to JsonPrimitive(2), "fadeIn" to JsonPrimitive(0.3)), reset)
        // Other arguments leave a legacy fade alone.
        assertEquals(legacy + ("scale" to JsonPrimitive(1)), TextGlyphPresetDeclarations.withAuroraArg(legacy, "scale", JsonPrimitive(1)))
    }
}
