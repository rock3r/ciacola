package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomBackground
import dev.sebastiano.ciacola.document.ZoomBeat
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Zoom section with several zooms selected: the slide they show, its build step and its background. */
@OptIn(ExperimentalTestApi::class)
class ZoomSectionTest {

    /** Two zooms that differ in every row, both selected with a text. */
    private fun ComposeUiTest.showDifferentZooms(): DeckDocumentStore {
        val nodes = listOf(
            NodeSpec(id = "first", zoom = ZoomPayload(target = "s2")),
            NodeSpec(id = "second", zoom = ZoomPayload(target = "s3", beat = ZoomBeat.Last, background = ZoomBackground.Hub)),
            NodeSpec(id = "text", text = TextPayload(value = RichTextValue.Plain("Label"))),
        )
        val slides = listOf(SlideSpec(id = "s1", nodes = nodes), SlideSpec(id = "s2", title = "Two"), SlideSpec(id = "s3", title = "Three"), SlideSpec(id = "s4", title = "Four"))
        val store = DeckDocumentStore(DeckDocument(id = "zooms", slides = slides), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("first", "second", "text"), primaryId = "first")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return store
    }

    /** [tag] shows `Mixed`, and picking [item] changes both zooms, and nothing else, with [change] in one undo step. */
    private fun assertMixedThenPick(tag: String, item: String, change: ZoomPayload.() -> ZoomPayload) = runComposeUiTest {
        val store = showDifferentZooms()
        val before = store.document
        assertPickerShows(tag, "Mixed")
        pick(tag, item)
        val expected = before.slides.first().nodes.map { node -> node.copy(zoom = node.zoom?.change()) }
        assertEquals(expected, store.document.slides.first().nodes)
        runOnIdle { store.undo() }
        assertEquals(before, store.document, "one undo step")
    }

    @Test
    fun differentTargetsShowMixedAndAPickReachesBoth() =
        assertMixedThenPick("ciacola-zoom-target", "Four") { copy(target = "s4") }

    /** A zoom on slide `s1` that shows [target]; `s2` is skipped, and `s3` and `s4` have no title. */
    private fun ComposeUiTest.showZoomTo(target: String): DeckDocumentStore {
        val zoom = NodeSpec(id = "zoom", zoom = ZoomPayload(target = target))
        val slides = listOf(
            SlideSpec(id = "s1", title = "One", nodes = listOf(zoom)),
            SlideSpec(id = "s2", skipped = true),
            SlideSpec(id = "s3"),
            SlideSpec(id = "s4"),
        )
        val store = DeckDocumentStore(DeckDocument(id = "zooms", slides = slides), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("zoom"), primaryId = "zoom")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return store
    }

    @Test
    fun anUntitledTargetShowsItsPlaceAndNotItsId() = runComposeUiTest {
        val store = showZoomTo("s3")
        assertPickerShows("ciacola-zoom-target", "Slide 2")
        pick("ciacola-zoom-target", "Slide 3")
        assertEquals("s4", store.document.slides.first().nodes.single().zoom?.target)
    }

    @Test
    fun theTargetsLeaveOutTheSlideOfTheZoomAndTheSkippedSlides() = runComposeUiTest {
        showZoomTo("s3")
        assertEquals(listOf("Slide 2", "Slide 3"), itemsOf("ciacola-zoom-target", listOf("One", "Slide 2 (skipped)", "Slide 2", "Slide 3")))
    }

    @Test
    fun aTargetThatCannotPlayStillShowsAndCanBeChanged() {
        for ((target, name) in listOf("s1" to "One", "s2" to "Slide 2 (skipped)")) runComposeUiTest {
            val store = showZoomTo(target)
            assertPickerShows("ciacola-zoom-target", name)
            pick("ciacola-zoom-target", "Slide 3")
            assertEquals("s4", store.document.slides.first().nodes.single().zoom?.target)
        }
    }

    @Test
    fun differentBuildStepsShowMixedAndAPickReachesBoth() =
        assertMixedThenPick("ciacola-zoom-beat", "Last build step") { copy(beat = ZoomBeat.Last) }

    @Test
    fun differentBackgroundsShowMixedAndAPickReachesBoth() =
        assertMixedThenPick("ciacola-zoom-background", "This slide's") { copy(background = ZoomBackground.Hub) }
}
