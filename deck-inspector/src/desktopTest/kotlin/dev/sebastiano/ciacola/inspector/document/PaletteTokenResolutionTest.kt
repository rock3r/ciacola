package dev.sebastiano.ciacola.inspector.document

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** The checks and the inspector see the slide colours that the stage draws. */
class PaletteTokenResolutionTest {

    @Test
    fun `a palette that swaps canvas and ink gives an inverted slide`() {
        val theme = DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#000000", "foreground" to "#0000FF"))
        val slide = SlideSpec(id = "s", palette = "inverted")
        val doc = DeckDocument(
            id = "d",
            themes = mapOf("dark" to theme),
            defaultTheme = "dark",
            palettes = mapOf("inverted" to SlidePaletteSpec(canvas = "ink", ink = "canvas")),
            slides = listOf(slide),
        )
        assertEquals(Color(0xFF0000FF), DocumentThemeResolver.resolveSlideCanvasColor(slide, doc, theme))
        assertEquals(Color(0xFF000000), DocumentThemeResolver.resolveDefaultInkColor(slide, doc, theme))
    }
}
