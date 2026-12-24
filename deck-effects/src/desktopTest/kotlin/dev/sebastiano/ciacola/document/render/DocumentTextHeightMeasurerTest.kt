package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The measurer lays text out like the stage, in document units (#191). */
@OptIn(ExperimentalTestApi::class)
class DocumentTextHeightMeasurerTest {

    private val doc = DeckDocument(
        id = "measure",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf("body" to TextStyleOverride(size = 60.0, lineHeight = 80.0)),
            ),
        ),
    )

    private val body = TextPayload(value = RichTextValue.Plain("A scene begins with one deterministic state."), style = "body")

    @Test
    fun `wrapped lines add the theme line height and padding adds its top and bottom`() = runComposeUiTest {
        lateinit var measurer: DocumentTextHeightMeasurer
        setContent { measurer = rememberDocumentTextHeightMeasurer(doc) }
        waitForIdle()

        // One line: the 60-unit glyphs inside the 80-unit line height, trimmed above and below like on stage.
        val oneLine = measurer.heightAt(body, 1664.0)
        assertTrue(oneLine in 60.0..80.0, "one line, was $oneLine")

        // A narrow frame wraps; every extra line adds exactly the theme's 80-unit line height.
        val wrapped = measurer.heightAt(body, 400.0)
        val extraLines = (wrapped - oneLine) / 80.0
        assertTrue(extraLines >= 1.0, "a 400-unit frame wraps, was $wrapped")
        assertEquals(Math.round(extraLines).toDouble(), extraLines, 0.02, "whole extra lines, was $wrapped")

        val padded = body.copy(surface = SurfaceSpec(padding = PaddingSpec(left = 20.0, top = 10.0, right = 20.0, bottom = 10.0)))
        assertEquals(oneLine + 20.0, measurer.heightAt(padded, 1664.0), 0.5, "top and bottom padding add to the height")
    }

    @Test
    fun `an edit that adds a font is measured with that font`() = runComposeUiTest {
        lateinit var measurer: DocumentTextHeightMeasurer
        setContent { measurer = rememberDocumentTextHeightMeasurer(doc) }
        waitForIdle()

        val edited = doc.copy(fonts = listOf(DeckFontDeclaration(family = "JetBrainsMono", src = "JetBrainsMono-Regular.ttf", weight = 400)))
        // Narrow letters take far more room in a monospaced font, so the text wraps to more lines.
        val text = TextPayload(value = RichTextValue.Plain("illi ".repeat(40)), style = "body", font = "JetBrainsMono")
        val expected = documentTextHeightMeasurer(edited, createDocumentFontResolver(edited)).heightAt(text, 800.0)

        assertTrue(measurer.heightAt(text, 800.0) < expected, "the deck does not have the font yet")
        assertEquals(expected, measurer.forDocument(edited).heightAt(text, 800.0))
    }

    @Test
    fun `builds without composition locals, as the Studio application scope wires it`() = runComposeUiTest {
        // The Studio builds the measurer above its windows, where window-only locals (LocalOwner) are
        // absent, so it is made by a plain function; only measuring needs Compose's text engine running.
        setContent {}
        val measurer = documentTextHeightMeasurer(doc, fontResolverHandle = null)
        val oneLine = measurer.heightAt(body, 1664.0)
        assertTrue(oneLine in 60.0..80.0, "one line, was $oneLine")
        assertTrue(measurer.heightAt(body, 400.0) > oneLine, "a narrow frame wraps")
    }
}
