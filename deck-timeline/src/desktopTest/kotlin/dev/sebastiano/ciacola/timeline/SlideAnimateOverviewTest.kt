package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** With nothing selected, Animate shows a labelled slide view and shared empty states (#175). */
@OptIn(ExperimentalTestApi::class)
class SlideAnimateOverviewTest {

    private fun text(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 80.0),
        text = TextPayload(value = RichTextValue.Plain(id)),
        builds = builds.toList(),
    )

    private val doc = DeckDocument(
        id = "overview",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(id = "plain", title = "Plain", nodes = listOf(text("a")), transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 400)),
            SlideSpec(
                id = "built",
                title = "Built",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("b", Build.Enter(beat = 1, effect = "dissolve"), Build.Enter(beat = 2, effect = "dissolve")),
                    text("c", Build.Enter(beat = 1, effect = "dissolve")),
                ),
            ),
            SlideSpec(id = "return", reprise = "built", beats = listOf(BeatSpec(), BeatSpec())),
        ),
    )

    private fun ComposeUiTest.show(slideId: String, sceneIndex: Int): DocumentTimelineController {
        val controller = DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        controller.updatePresentedLocation(slideId, sceneIndex = sceneIndex, beatIndex = 0)
        controller.clearSelection()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 700.dp)) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    @Test
    fun `a slide without build steps says so and offers to add one`() = runComposeUiTest {
        val controller = show("plain", 0)
        onNodeWithTag("ciacola-animate-slide-header", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Slide 1", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-empty", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-slide-no-steps", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-slide-transition").assertTextContains("Dissolve", substring = true)

        onNodeWithTag("ciacola-animate-slide-add-step", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2, controller.store.document.slides.first { it.id == "plain" }.beats.size)
    }

    @Test
    fun `build steps list their animations and select the step`() = runComposeUiTest {
        val controller = show("built", 1)
        onNodeWithTag("ciacola-animate-slide-step-1", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-slide-step-2", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DocumentTimelineSelection.BeatHeader("built", 2), controller.selection)
    }

    @Test
    fun `a return slide has no build steps and takes none, and the last slide has no transition`() = runComposeUiTest {
        show("return", 2)
        onNodeWithTag("ciacola-animate-slide-no-steps", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-slide-add-step").assertIsNotEnabled()
        onNodeWithTag("ciacola-animate-slide-no-transition", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `builds are counted per beat, nested elements included`() {
        val slide = doc.slides[1]
        assertEquals(mapOf(1 to 2, 2 to 1), buildsPerBeat(slide))
    }
}
