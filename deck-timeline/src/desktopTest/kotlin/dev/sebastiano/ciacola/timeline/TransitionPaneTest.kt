package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.WipeShape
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
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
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
        runOnIdle { controller.updateTransitionColor("a", null) }
        assertEquals(null, controller.store.document.slides[0].transition?.color, "Black clears it back to the default")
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
