package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The line under Copy Animations and Paste Animations always tells what the clipboard holds now. */
@OptIn(ExperimentalTestApi::class)
class BuildClipboardCaptionTest {

    private fun box(id: String, y: Double, builds: List<Build>) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, y, 200.0, 120.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds,
    )

    private fun deck() = DeckDocument(
        id = "clipboard-caption",
        title = "Clipboard caption",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Boxes",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    box("still", 500.0, emptyList()),
                    box("one", 100.0, listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300))),
                    box(
                        "two",
                        300.0,
                        listOf(
                            Build.Enter(beat = 0, effect = "dissolve", durationMs = 300),
                            Build.Emphasis(beat = 1, effect = "pulse", durationMs = 450),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.showInspector(): DocumentTimelineController {
        val controller = DocumentTimelineController(DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s1", "one")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 720.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.captions(text: String): Int =
        onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `copying another element with the keys replaces the report of the button`() = runComposeUiTest {
        val controller = showInspector()
        onNodeWithTag("ciacola-builds-copy", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, captions("Copied 1 animation."), "the button reports its copy")

        runOnIdle { controller.selectTracksForNode("s1", "two") }
        waitForIdle()
        assertEquals(0, captions("Copied 1 animation."), "the report was about the other element")
        assertEquals(1, captions("Holding 1 animation from"))

        // What the Copy Animations keys run.
        runOnIdle { assertTrue(controller.copyBuildsOfInspectedNode()) }
        waitForIdle()
        assertEquals(1, captions("Holding 2 animations"), "the line tells what the keys copied")
    }

    @Test
    fun `the keys say that an element has nothing to copy, and what is still held`() = runComposeUiTest {
        val controller = showInspector()
        runOnIdle {
            assertTrue(controller.copyBuildsOfInspectedNode())
            controller.selectTracksForNode("s1", "still")
        }
        waitForIdle()
        assertEquals(0, captions("Nothing to copy."))
        runOnIdle { assertFalse(controller.copyBuildsOfInspectedNode()) }
        waitForIdle()
        assertEquals(1, captions("Nothing to copy. Holding 1 animation from"))

        runOnIdle { controller.selectTracksForNode("s1", "two") }
        waitForIdle()
        assertEquals(0, captions("Nothing to copy."), "that was about the other element")
    }

    @Test
    fun `a paste with the keys tells which animations it left out`() = runComposeUiTest {
        val controller = showInspector()
        fun hold(vararg effects: String) {
            controller.copiedBuilds = CopiedBuilds("s1", "two", effects.map { Build.Enter(beat = 0, effect = it, durationMs = 300) })
        }
        // What the Paste Animations keys run.
        runOnIdle {
            hold("keyboard")
            assertEquals(0, controller.pasteBuildsOntoInspectedNode()?.pasted)
        }
        waitForIdle()
        assertEquals(1, captions("Nothing pasted: 'keyboard' does not play on shape nodes."))

        runOnIdle {
            hold("wipe", "keyboard")
            assertEquals(1, controller.pasteBuildsOntoInspectedNode()?.pasted)
        }
        waitForIdle()
        assertEquals(1, captions("Pasted 1; left out 1: 'keyboard' does not play on shape nodes."))
    }

    @Test
    fun `a paste keeps its report until something else is copied`() = runComposeUiTest {
        val controller = showInspector()
        runOnIdle {
            assertTrue(controller.copyBuildsOfInspectedNode())
            controller.selectTracksForNode("s1", "two")
        }
        waitForIdle()
        onNodeWithTag("ciacola-builds-paste", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, captions("Pasted 1 animation."), "the button reports its paste")

        runOnIdle { assertTrue(controller.copyBuildsOfInspectedNode()) }
        waitForIdle()
        assertEquals(0, captions("Pasted 1 animation."), "a later copy ends the report")
        assertEquals(1, captions("Holding 1 animation from"))
    }
}
