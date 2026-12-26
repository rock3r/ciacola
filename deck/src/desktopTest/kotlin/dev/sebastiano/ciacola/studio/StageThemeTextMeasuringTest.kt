package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.WireStudioFontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.StageTextToolbarKeys
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Studio measures text in the theme on stage, which can be another one than the deck's default. */
@OptIn(ExperimentalTestApi::class)
class StageThemeTextMeasuringTest {

    private fun theme(preset: String, size: Double, lineHeight: Double) =
        DeckThemeSpec(preset = preset, typography = mapOf("body" to TextStyleOverride(size = size, lineHeight = lineHeight)))

    private val twoLines = TextPayload(value = RichTextValue.Plain("One\nTwo"), style = "body")

    private val doc = DeckDocument(
        id = "stage-theme",
        defaultTheme = "dark",
        themes = mapOf("dark" to theme("stageDark", 40.0, 50.0), "light" to theme("keynoteLight", 80.0, 100.0)),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "text",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 1_200.0, h = 60.0),
                        text = twoLines.copy(value = RichTextValue.Plain("One")),
                    ),
                ),
            ),
        ),
    )

    private val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
    private val element = DocumentElementInspectorController(store)
    private val themes = DocumentThemeInspectorController(store, initialThemeName = "light")

    private fun ComposeUiTest.openStudio() {
        val timeline = DocumentTimelineController(store = store, specimens = DeckSpecimenRegistry.Empty)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = element,
            themeController = themes,
            lintController = DocumentDeckLintController(store = store, specimens = DeckSpecimenRegistry.Empty),
        )
        val source = DeckSource.File(Path.of("stage-theme.deck.json"), assetsDir = null)
        setContent { WireStudioFontAxisCatalog(store, source, element, themes, timeline, workspace.fontSheets, assetsRootDir = null) }
        waitForIdle()
    }

    private fun ComposeUiTest.showTheme(name: String) {
        runOnIdle { themes.selectTheme(name) }
        waitForIdle()
    }

    @Test
    fun aTypedLineGrowsTheFrameToItsHeightInTheThemeOnStage() = runComposeUiTest {
        openStudio()
        runOnIdle {
            element.selectLocation("s1", 0)
            element.selectNode("text")
            element.applyWholeTextReplacement("One\nTwo")
        }
        val height = assertNotNull(store.document.slides.single().nodes.single().frame?.h)
        assertTrue(height in 180.0..200.0, "two lines of 100 in Light, was $height")
    }

    @Test
    fun theHeightFollowsAThemeSwitchAndKeepsTheThemeWhenAnEditAddsAFont() = runComposeUiTest {
        openStudio()
        val withFont = doc.copy(fonts = listOf(DeckFontDeclaration(family = "JetBrainsMono", src = "JetBrainsMono-Regular.ttf", weight = 400)))
        fun height() = assertNotNull(element.textHeightMeasurer).heightAt(twoLines, 1_200.0)
        fun heightWithFont() = assertNotNull(element.textHeightMeasurer).forDocument(withFont).heightAt(twoLines, 1_200.0)

        assertTrue(height() in 180.0..200.0, "Light, was ${height()}")
        assertTrue(heightWithFont() in 180.0..200.0, "Light with a new font, was ${heightWithFont()}")
        showTheme("dark")
        assertTrue(height() in 80.0..100.0, "Dark, was ${height()}")
    }

    @Test
    fun baselinesAndShrunkTextFollowTheThemeOnStage() = runComposeUiTest {
        openStudio()
        fun lineGap() = assertNotNull(assertNotNull(element.textBaselineMeasurer).baselinesAt(twoLines, 1_200.0)).let { it.last - it.first }
        val shrinking = twoLines.copy(autofit = true)
        fun fitted() = assertNotNull(assertNotNull(element.textBaselineMeasurer).fitted(shrinking, 1_200.0, 120.0))

        assertEquals(100.0, lineGap(), 1.0, "Light")
        assertTrue(fitted() != shrinking, "two Light lines are too tall for 120, so they shrink")
        showTheme("dark")
        assertEquals(50.0, lineGap(), 1.0, "Dark")
        assertEquals(shrinking, fitted(), "two Dark lines fit in 120")
    }

    @Test
    fun boldAsksTheDecksFontsWhatTheyCanDraw() = runComposeUiTest {
        openStudio()
        val text = TextPayload(value = RichTextValue.Plain("One"), font = BundledFontCatalog.NanumPenScript.family)
        runOnIdle {
            store.edit { doc ->
                val slide = doc.slides.single()
                doc.copy(fonts = listOf(BundledFontCatalog.NanumPenScript), slides = listOf(slide.copy(nodes = slide.nodes.map { it.copy(text = text) })))
            }
            element.selectLocation("s1", 0)
            element.selectNode("text")
            StageTextToolbarKeys.toggleOnSelection(element, TextFormatToggle.Bold)
        }
        assertEquals(text, store.document.slides.single().nodes.single().text, "the font has no bold")
    }
}
