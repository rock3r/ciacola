package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/** Track rows show the element's name and then the build type, never the slide title. */
@OptIn(ExperimentalTestApi::class)
class TimelineTrackRowLabelsTest {

    private val longSlideTitle = "SpanStyle(alpha) at 400 words"

    private fun deck() = DeckDocument(
        id = "labels",
        title = "Labels",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = longSlideTitle,
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("Alpha")),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "Beta") }) },
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 0.0, y = 300.0, w = 400.0, h = 200.0),
                        text = TextPayload(RichTextValue.Plain("Card")),
                        builds = listOf(Build.Enter(beat = 1, effect = "fade")),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
            ),
            SlideSpec(
                id = "s2",
                title = longSlideTitle,
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 100.0),
                        text = TextPayload(RichTextValue.Plain("Gamma")),
                    ),
                ),
            ),
        ),
    )

    private fun controller() = DocumentTimelineController(store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))

    private fun DocumentTimelineController.row(predicate: (DocumentTimelineTrackRef) -> Boolean): TimelineTrackRow {
        val trackId = snapshot.trackRefsByTrackId.values.single(predicate).trackId
        return snapshot.snapshot.tracks.single { it.trackId == trackId }
    }

    @Test
    fun rowsShowTheElementAndTheBuildType() {
        val controller = controller()
        val change = controller.row { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "title" }
        assertEquals("Alpha", change.name)
        assertEquals("Change", change.kind)

        val enter = controller.row { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "card" }
        assertEquals("Card", enter.name)
        assertEquals("Enter", enter.kind)

        val move = controller.row { it is DocumentTimelineTrackRef.TransitionTrackBar && it.nodeId == "title" }
        assertEquals("Magic Move", move.kind)
        assertFalse(longSlideTitle in move.name, "The slide title is not in the row: ${move.name}")
        assertFalse(move.name.startsWith("→"), "No arrow prefix: ${move.name}")

        val exit = controller.row { it is DocumentTimelineTrackRef.TransitionTrackBar && it.nodeId == "card" }
        assertEquals("Card", exit.name)
        assertEquals("Exit", exit.kind)

        // The tooltip keeps the full description, with the target slide.
        val tooltip = trackRowTooltip(move)
        assertTrue(longSlideTitle in tooltip, tooltip)
        assertTrue(tooltip.endsWith("Magic Move"), tooltip)
    }

    @Test
    fun theTrackListShowsTheNameAndTheTypeApart() = runComposeUiTest {
        val controller = controller()
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setContent {
            IntUiTheme {
                Box(Modifier.size(1280.dp, 680.dp)) { DocumentTimelineStudioPanel(controller = controller) }
            }
        }
        waitForIdle()
        // The title's Change and its Magic Move share one row, which lists both types.
        val change = controller.row { it is DocumentTimelineTrackRef.SlideBuildTrack && it.nodeId == "title" }
        onNodeWithTag("ciacola-doc-track-label-${change.trackId}", useUnmergedTree = true).assertTextEquals("Alpha")
        onNodeWithTag("ciacola-doc-track-kind-${change.trackId}", useUnmergedTree = true).assertTextEquals("Change · Magic Move")
    }
}
