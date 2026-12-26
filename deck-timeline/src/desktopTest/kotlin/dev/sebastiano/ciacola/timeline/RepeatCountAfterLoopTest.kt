package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Turning "Loop while the build step is held" on and off again keeps how many times the animation plays. */
@OptIn(ExperimentalTestApi::class)
class RepeatCountAfterLoopTest {

    private fun ComposeUiTest.show(repeat: BuildRepeat?): DocumentTimelineController {
        val node = NodeSpec(
            id = "word",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
            text = TextPayload(RichTextValue.Plain("Pulse")),
            builds = listOf(Build.Emphasis(beat = 1, effect = "pulse", durationMs = 500, repeat = repeat)),
        )
        val doc = DeckDocument(
            id = "repeat-after-loop",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        )
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        val ref = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 400.dp)) { BuildRepeatInspectorSection(controller, ref) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.repeat() =
        (store.document.slides.single().nodes.single().builds.single() as Build.Emphasis).repeat

    private fun ComposeUiTest.clickLoop() {
        onNodeWithTag("ciacola-track-repeat-loop").performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.shownCount() =
        onNodeWithTag("ciacola-scrub-input-track-repeat-count", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `the count comes back when the loop is turned off`() = runComposeUiTest {
        val controller = show(BuildRepeat.Count(3))
        clickLoop()
        assertEquals(BuildRepeat.Loop, controller.repeat())
        assertEquals("3", shownCount(), "the disabled field shows the count that comes back")
        clickLoop()
        assertEquals(BuildRepeat.Count(3), controller.repeat())
    }

    /** A guard: this also holds without the remembered count. */
    @Test
    fun `an animation that plays once plays once again after the loop`() = runComposeUiTest {
        val controller = show(null)
        val before = controller.store.document
        clickLoop()
        clickLoop()
        assertEquals(before, controller.store.document)
    }

    /** A guard: a deck can open with a loop, which has no count. */
    @Test
    fun `a loop from the deck file plays once when it is turned off`() = runComposeUiTest {
        val controller = show(BuildRepeat.Loop)
        assertEquals("1", shownCount())
        clickLoop()
        assertEquals(null, controller.repeat())
    }
}
