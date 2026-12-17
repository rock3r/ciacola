package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import kotlin.test.assertFalse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** In the All scope, shared loop rows sit under their own slide, and a slide without rows says so (#187). */
@OptIn(ExperimentalTestApi::class)
class TimelineLoopRowGroupingTest {

    private fun text(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = 100.0, w = 900.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain("Body of $id")),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 250)),
    )

    private fun specimen(id: String, ref: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 1100.0, y = 200.0, w = 400.0, h = 300.0),
        specimen = SpecimenPayload(ref = ref),
    )

    /**
     * Slide 1: a build and the shared "Ambient pulse" loop (also on slide 4). Slide 2: a build.
     * Slide 3: only the "Wave drift" loop. Slide 4: only the shared pulse loop, and no transition out.
     * Slide 5: nothing.
     */
    private fun deck() = DeckDocument(
        id = "loop-grouping",
        slides = listOf(
            SlideSpec(id = "s1", title = "Intro", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("t1"), specimen("pulse-a", "demo.pulse"))),
            SlideSpec(id = "s2", title = "Middle", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text("t2"))),
            SlideSpec(id = "s3", title = "Mesh", beats = listOf(BeatSpec()), nodes = listOf(specimen("wave", "demo.wave"))),
            SlideSpec(
                id = "s4",
                title = "Pulse again",
                beats = listOf(BeatSpec()),
                nodes = listOf(specimen("pulse-b", "demo.pulse")),
                transition = TransitionSpec(type = TransitionType.None),
            ),
            SlideSpec(id = "s5", title = "Empty", beats = listOf(BeatSpec())),
        ),
    )

    private fun ComposeUiTest.showAll(scene: Int, keymap: Boolean = false): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deck())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        controller.updatePresentedLocation("s${scene + 1}", scene, 0)
        val panel: @Composable () -> Unit = {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 320.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        if (keymap) setKeymapContent(panel) else setContent(panel)
        waitForIdle()
        return controller
    }

    @Test
    fun `a loop-only slide's loop row sits under that slide's header`() = runComposeUiTest {
        showAll(scene = 2)
        val header = onNodeWithTag("ciacola-doc-timeline-slide-group-2", useUnmergedTree = true)
        header.assertIsDisplayed()
        val loopRow = onNodeWithText("Wave drift", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(loopRow.top > header.fetchSemanticsNode().boundsInRoot.top, "the drift loop is listed under Slide 3, not Slide 2")
    }

    @Test
    fun `a slide whose only loop is listed under an earlier slide says where it is`() = runComposeUiTest {
        showAll(scene = 3)
        onNodeWithText("No tracks on this slide", substring = true, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Ambient pulse is listed under Slide 1", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `an empty slide says it has no tracks`() = runComposeUiTest {
        showAll(scene = 4)
        onNodeWithText("No tracks on this slide", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a search that hides the active slide's rows says so and offers to clear it`() = runComposeUiTest {
        val controller = showAll(scene = 1)
        // "Wave" matches only slide 3's loop; slide 2 has rows of its own that the search hides.
        controller.trackSearchQuery = "Wave"
        waitForIdle()
        onNodeWithText("No matching tracks on this slide", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, onAllNodesWithText("No tracks on this slide", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-doc-timeline-no-tracks-clear-search", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("", controller.trackSearchQuery)
        onNodeWithText("Body of t2", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `Enter on the Clear search button clears the search instead of activating a track row`() = runComposeUiTest {
        val controller = showAll(scene = 1, keymap = true)
        controller.trackSearchQuery = "Wave"
        waitForIdle()
        // The button sits inside the track list, which is one roving Tab stop: Enter belongs to the button.
        val clear = onNodeWithTag("ciacola-doc-timeline-no-tracks-clear-search", useUnmergedTree = true)
        clear.requestFocus()
        waitForIdle()
        clear.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("", controller.trackSearchQuery)
    }

    @Test
    fun `Space on a focused Clear search button clears the search and does not play`() = runComposeUiTest {
        val controller = showAll(scene = 1, keymap = true)
        controller.trackSearchQuery = "Wave"
        waitForIdle()
        val clear = onNodeWithTag("ciacola-doc-timeline-no-tracks-clear-search", useUnmergedTree = true)
        clear.requestFocus()
        waitForIdle()
        clear.assertIsFocused()
        val selection = controller.selection

        // The track list's Up and Down select rows only while the list itself holds focus.
        clear.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(selection, controller.selection, "Down on the button does not select a track")

        clear.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals("", controller.trackSearchQuery, "Space presses the focused button")
        assertFalse(controller.isPlaying, "Space on the focused button does not play")
    }

    @Test
    fun `Space on the focused track list still plays and pauses`() = runComposeUiTest {
        val controller = showAll(scene = 1, keymap = true)
        val tracks = onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true)
        tracks.requestFocus()
        waitForIdle()
        tracks.assertIsFocused()
        assertFalse(controller.isPlaying)
        tracks.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertTrue(controller.isPlaying, "Space on the focused list plays")
        tracks.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertFalse(controller.isPlaying, "Space again pauses")
    }

    /** Saves light and dark shots of the All-scope list on slides 3 and 4 when `CIACOLA_SHOTS_DIR` is set. */
    @Test
    fun `save loop row grouping screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let { java.io.File(it) } ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) for (scene in listOf(2, 3)) runComposeUiTest {
            val controller = TimelineFixtures.controller(deck())
            controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
            controller.updatePresentedLocation("s${scene + 1}", scene, 0)
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_100.dp, 320.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
                }
            }
            waitForIdle()
            val image = onRoot().captureToImage().toAwtImage()
            javax.imageio.ImageIO.write(image, "png", java.io.File(dir, "loop-rows-slide${scene + 1}-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
