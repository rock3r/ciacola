package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Edit ▸ Add Transition… selects the transition after a slide and opens its Type picker once. */
@OptIn(ExperimentalTestApi::class)
class TimelineAddTransitionTest {

    private fun controller(): DocumentTimelineController {
        val doc = DeckDocument(
            id = "add-transition",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "a"), SlideSpec(id = "b")),
        )
        return DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
    }

    @Test
    fun addTransitionSelectsTheSeamAndHasNothingToDoOnTheLastSlide() {
        val controller = controller()
        assertFalse(controller.requestAddTransition("b"), "no slide follows the last one")
        assertNull(controller.transitionPickerRequest)

        assertTrue(controller.requestAddTransition("a"))
        assertEquals(DocumentTimelineSelection.TransitionHeader("a", "b"), controller.selection)
        assertEquals("a" to "b", controller.transitionPickerRequest)
    }

    @Test
    fun theTypePickerOpensForTheRequestAndOnlyOnce() = runComposeUiTest {
        val controller = controller()
        controller.requestAddTransition("a")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) {
                    DocumentMotionStaggerInspector(controller = controller, selection = DocumentTimelineSelection.TransitionHeader("a", "b"))
                }
            }
        }
        waitForIdle()
        assertTrue(
            onAllNodesWithTag("ciacola-transition-browser", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            "the Type picker is open",
        )
        assertNull(controller.transitionPickerRequest, "the request is used once")
    }
}
