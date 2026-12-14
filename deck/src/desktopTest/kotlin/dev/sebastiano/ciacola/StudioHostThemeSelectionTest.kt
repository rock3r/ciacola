package dev.sebastiano.ciacola

import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.TextField

/**
 * The deck theme stays on the deck (#217): Studio text fields select with Jewel's colours, and the
 * slide stage keeps the deck's selection colours.
 */
@OptIn(ExperimentalTestApi::class)
class StudioHostThemeSelectionTest {
    private val accent = Color(0xFFFF6B5E)

    private fun deck(preset: String) = DeckDocument(
        id = "selection-217",
        defaultTheme = "main",
        themes = mapOf("main" to DeckThemeSpec(preset = preset, colors = mapOf("accent" to "#FF6B5E"))),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun studioTextFieldSelectsWithJewelColoursNotTheDeckAccent() {
        for ((isDark, preset) in listOf(true to "stageDark", false to "keynoteLight")) {
            val hostTheme = resolveDeckTheme(deck(preset))
            assertEquals(accent, hostTheme.colors.accent)
            var fieldColors: TextSelectionColors? = null
            var jewelFocus: Color? = null
            runComposeUiTest {
                setContent {
                    StudioHostTheme(isDark = isDark, hostTheme = hostTheme) {
                        fieldColors = LocalTextSelectionColors.current
                        jewelFocus = JewelTheme.globalColors.outlines.focused
                        TextField(state = rememberTextFieldState("Slide title"))
                    }
                }
                waitForIdle()
            }
            val colors = checkNotNull(fieldColors)
            assertNotEquals(accent, colors.handleColor, "isDark=$isDark")
            assertNotEquals(hostTheme.toTextSelectionColors(), colors, "isDark=$isDark")
            assertEquals(checkNotNull(jewelFocus), colors.handleColor, "isDark=$isDark")
            assertEquals(jewelFocus!!.copy(alpha = 0.4f), colors.backgroundColor, "isDark=$isDark")
        }
    }

    @Test
    fun slideStageKeepsTheDeckSelectionColours() {
        for ((isDark, preset) in listOf(true to "stageDark", false to "keynoteLight")) {
            val doc = deck(preset)
            val hostTheme = resolveDeckTheme(doc)
            val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = doc))
            var stageInChrome: TextSelectionColors? = null
            var stageInDeckHost: TextSelectionColors? = null
            val reviewHostTheme = if (isDark) DeckThemes.stageDark() else DeckThemes.keynoteLight()
            runComposeUiTest {
                setContent {
                    StudioHostTheme(isDark = isDark, hostTheme = hostTheme) {
                        // A stage straight in Studio chrome, as the presenter previews are.
                        storyboard.decorator.decorate { stageInChrome = LocalTextSelectionColors.current }
                        // A stage inside a deck host, as the Story window's stage is: the host's colours win.
                        DeckHostTheme(reviewHostTheme) {
                            storyboard.decorator.decorate { stageInDeckHost = LocalTextSelectionColors.current }
                        }
                    }
                }
                waitForIdle()
            }
            assertEquals(hostTheme.toTextSelectionColors(), stageInChrome, "isDark=$isDark")
            assertEquals(accent, stageInChrome!!.handleColor, "isDark=$isDark")
            assertEquals(reviewHostTheme.toTextSelectionColors(), stageInDeckHost, "isDark=$isDark")
        }
    }
}
