package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.WipeShape
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The transition pane shows only the chosen type's parameters, on one grid (#172). */
@OptIn(ExperimentalTestApi::class)
class TransitionPaneTest {

    private fun ComposeUiTest.show(type: TransitionType): DocumentTimelineController {
        val doc = DeckDocument(
            id = "transitions",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "a", transition = TransitionSpec(type = type, durationMs = 500)), SlideSpec(id = "b")),
        )
        return show(doc)
    }

    private fun ComposeUiTest.show(doc: DeckDocument, themeName: String? = null): DocumentTimelineController {
        val controller = DocumentTimelineController(
            store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded),
            themeNameProvider = { themeName ?: doc.defaultTheme },
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 800.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.TransitionHeader("a", "b"))
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.bounds(tag: String) =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun `Iris shows its parameters on one grid and no Magic Move shortcut`() = runComposeUiTest {
        show(TransitionType.Iris)
        onNodeWithTag("ciacola-transition-switch-magic-move", useUnmergedTree = true).assertDoesNotExist()
        val type = bounds("ciacola-transition-type-dropdown")
        val direction = bounds("ciacola-transition-direction-dropdown")
        val duration = bounds("ciacola-scrub-field-transition-duration")
        assertEquals(type.left, direction.left, "controls start on one column")
        assertEquals(type.right, direction.right, "dropdowns end on one edge")
        assertEquals(type.left, duration.left, "the duration field starts on the same column")
    }

    @Test
    fun `Fade through colour offers the colour, and picking one stores its theme token`() = runComposeUiTest {
        val controller = show(TransitionType.FadeThroughColor)
        onNodeWithTag("ciacola-transition-color", useUnmergedTree = true).assertExists()
        runOnIdle { controller.updateTransitionColor("a", "accent") }
        assertEquals("accent", controller.store.document.slides[0].transition?.color)
        assertEquals("Change transition color", controller.store.undoLabel, "undo spells it as the Color row does")
        runOnIdle { controller.updateTransitionColor("a", null) }
        assertEquals(null, controller.store.document.slides[0].transition?.color, "Black clears it back to the default")
    }

    /** A light deck that fades through [color]; slide `a`, which leaves, has [palette]. */
    private fun fadeDeck(color: String?, palette: SlidePaletteSpec? = null) = DeckDocument(
        id = "fade",
        defaultTheme = "light",
        themes = mapOf(
            "light" to DeckThemeSpec(preset = "keynoteLight"),
            "custom" to DeckThemeSpec(preset = "stageDark", colors = mapOf("accent" to "#00AA55")),
        ),
        palettes = if (palette == null) emptyMap() else mapOf("own" to palette),
        slides = listOf(
            SlideSpec(
                id = "a",
                palette = if (palette == null) null else "own",
                transition = TransitionSpec(type = TransitionType.FadeThroughColor, color = color),
            ),
            SlideSpec(id = "b"),
        ),
    )

    /** The pixel in the middle of the 12 dp swatch, which ends 8 dp before the text [label] inside [container]. */
    private fun ComposeUiTest.swatchBefore(label: SemanticsNodeInteraction, container: SemanticsNodeInteraction): Color {
        val text = label.fetchSemanticsNode().boundsInWindow
        val box = container.fetchSemanticsNode().boundsInWindow
        val x = text.left - box.left - 14f * density.density
        val y = text.center.y - box.top
        return container.captureToImage().toPixelMap()[x.toInt(), y.toInt()]
    }

    private val inColorRow = hasAnyAncestor(hasTestTag("ciacola-transition-color"))

    private fun ComposeUiTest.rowSwatch(label: String): Color = swatchBefore(
        onNode(hasText(label) and inColorRow, useUnmergedTree = true),
        onNodeWithTag("ciacola-transition-color", useUnmergedTree = true),
    )

    /** The swatch of the entry [label] in the open colour menu. */
    private fun ComposeUiTest.menuSwatch(label: String): Color = swatchBefore(
        onNode(hasText(label) and !inColorRow, useUnmergedTree = true),
        // The merged node is the whole menu entry.
        onNode(hasText(label) and !hasTestTag("ciacola-transition-color")),
    )

    @Test
    fun `the colour swatch shows the deck's theme colour`() = runComposeUiTest {
        val controller = show(fadeDeck("background"))
        val colors = DeckThemes.KeynoteLightColors
        assertEquals(colors.background, rowSwatch("Background"))
        runOnIdle { controller.updateTransitionColor("a", "accent") }
        waitForIdle()
        assertEquals(colors.accent, rowSwatch("Accent"))
        runOnIdle { controller.updateTransitionColor("a", null) }
        waitForIdle()
        assertEquals(Color.Black, rowSwatch("Black"))
    }

    @Test
    fun `the colour swatch follows the active theme, not the default one`() = runComposeUiTest {
        show(fadeDeck("accent"), themeName = "custom")
        assertEquals(Color(0xFF00AA55), rowSwatch("Accent"))
    }

    @Test
    fun `the colour swatch uses the palette of the slide that leaves`() = runComposeUiTest {
        show(fadeDeck("background", SlidePaletteSpec(canvas = "#123456")))
        assertEquals(Color(0xFF123456), rowSwatch("Background"))
    }

    @Test
    fun `the colour menu shows the same colours as the row`() = runComposeUiTest {
        show(fadeDeck(null, SlidePaletteSpec(accent = "#3366CC")))
        onNodeWithTag("ciacola-transition-color", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(Color.White, menuSwatch("White"))
        assertEquals(DeckThemes.KeynoteLightColors.background, menuSwatch("Background"))
        assertEquals(DeckThemes.KeynoteLightColors.foreground, menuSwatch("Foreground"))
        assertEquals(Color(0xFF3366CC), menuSwatch("Accent"))
    }

    @Test
    fun `a stored hex colour shows itself`() = runComposeUiTest {
        show(fadeDeck("#336699"))
        assertEquals(Color(0xFF336699), rowSwatch("#336699"))
    }

    @Test
    fun `an unknown colour token shows black, as it plays`() = runComposeUiTest {
        show(fadeDeck("noSuchColor"))
        assertEquals(Color.Black, rowSwatch("noSuchColor"))
    }

    @Test
    fun `Wipe offers a direction only for the shapes that use it`() = runComposeUiTest {
        val controller = show(TransitionType.Wipe)
        runOnIdle { controller.updateTransitionDirection("a", "up") }
        for (shape in WipeShape.entries) {
            runOnIdle { controller.updateTransitionWipeShape("a", shape, count = null) }
            waitForIdle()
            val rows = onAllNodesWithTag("ciacola-transition-direction-dropdown", useUnmergedTree = true).fetchSemanticsNodes().size
            val usesDirection = shape == WipeShape.Edge || shape == WipeShape.Bars
            assertEquals(if (usesDirection) 1 else 0, rows, "Direction rows for $shape")
            assertEquals("up", controller.store.document.slides[0].transition?.direction, "$shape keeps the direction for later")
        }
    }

    @Test
    fun `other types have no colour row`() = runComposeUiTest {
        show(TransitionType.Dissolve)
        onNodeWithTag("ciacola-transition-color", useUnmergedTree = true).assertDoesNotExist()
    }
}
