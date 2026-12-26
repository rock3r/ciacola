package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The measured size that places a motion path: whose it is, and which changes redraw its reader. */
@OptIn(ExperimentalTestApi::class)
class RestingStageSizesTest {

    private fun controller(): DocumentTimelineController {
        val document = DeckDocument(
            id = "sizes",
            title = "Sizes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec())), SlideSpec(id = "s1", beats = listOf(BeatSpec()))),
        )
        return DocumentTimelineController(store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded))
            .also { it.updatePresentedLocation("s0", 0, 0) }
    }

    private fun StageInspectionRegistry.recordA(bounds: Rect, sceneIndex: Int = 0) =
        record(StageNodeSnapshot(elementId = "a", kind = "text", label = "a", sceneIndex = sceneIndex, beatIndex = 0, stageBounds = bounds))

    @Test
    fun `a draw that reads the size runs again for a new size, not for a new position`() = runComposeUiTest {
        val registry = StageInspectionRegistry().apply { recordA(Rect(0f, 0f, 400f, 200f)) }
        val sizes = RestingStageSizes(controller(), registry)
        var draws = 0
        var drawn: Size? = null
        setContent {
            Canvas(Modifier.size(100.dp)) {
                drawn = sizes.of("a")
                draws++
            }
        }
        waitForIdle()
        assertEquals(Size(400f, 200f), drawn)
        val atRest = draws
        repeat(10) { i ->
            runOnUiThread { registry.recordA(Rect(10f * i, 0f, 400f + 10f * i, 200f)) }
            waitForIdle()
        }
        assertEquals(atRest, draws, "the element moved, its size did not change")
        runOnUiThread { registry.recordA(Rect(0f, 0f, 400f, 300f)) }
        waitForIdle()
        assertEquals(Size(400f, 300f), drawn, "a new size at rest redraws")
    }

    @Test
    fun `an element of another slide has no size`() {
        val registry = StageInspectionRegistry()
        val sizes = RestingStageSizes(controller(), registry)
        assertNull(sizes.of("a"), "not on stage")
        registry.recordA(Rect(0f, 0f, 400f, 200f), sceneIndex = 1)
        assertNull(sizes.of("a"), "the other slide's element")
    }
}
