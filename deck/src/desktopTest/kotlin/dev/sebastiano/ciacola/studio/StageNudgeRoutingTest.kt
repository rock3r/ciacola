package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The stage's arrow nudges, whichever inspector tab shows. */
class StageNudgeRoutingTest {

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun arrowsNudgeTheSelectionWithTheAnimateTabShowing() = runComposeUiTest {
        val doc = DeckDocument(
            id = "nudge-animate-tab-test",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "box",
                            frame = FrameSpec(x = 128.0, y = 200.0, w = 400.0, h = 140.0),
                            text = TextPayload(value = RichTextValue.Plain("Card")),
                        ),
                    ),
                ),
            ),
        )
        val store = createLoadedTestDeckStore(doc)
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var elementController: DocumentElementInspectorController
        lateinit var workspace: StudioWorkspaceController

        setContent {
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            val timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            elementController = remember { DocumentElementInspectorController(store = store, specimens = specimens) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    elementController = elementController,
                    themeController = DocumentThemeInspectorController(store = store),
                    timelineController = timelineController,
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                ).apply {
                    this.timelineWindow = timelineWindow
                    isStageFocusedProvider = { true }
                }
            }
            CiacolaJewelTheme(isDark = true) {
                Box(
                    Modifier
                        .size(420.dp, 320.dp)
                        .studioKeyTestHost(workspace)
                        .focusable()
                        .testTag("key-host"),
                )
            }
        }
        waitForIdle()
        runOnIdle {
            workspace.activeTab = StudioInspectorTab.Animate
            // Inside Build 1, where a move used to become a per-build change by default.
            elementController.selectLocation("s1", 1)
            elementController.selectNode("box")
        }
        onNodeWithTag("key-host").requestFocus()
        waitForIdle()

        onNodeWithTag("key-host").performKeyInput { pressKey(Key.DirectionRight) }
        onNodeWithTag("key-host").performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()

        val box = store.document.slides.first().nodes.first { it.id == "box" }
        assertEquals(129.0, box.frame?.x, "→ nudges the base frame on the Animate tab")
        assertEquals(201.0, box.frame?.y, "↓ nudges the base frame on the Animate tab")
        assertTrue(box.builds.none { it is Build.Change }, "a nudge inside a build creates no per-build change")
    }
}
