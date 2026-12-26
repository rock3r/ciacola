package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The editing overlay goes on and off with the Studio mode. The slide under it stays composed. */
@OptIn(ExperimentalTestApi::class)
class SlideKeptUnderStageOverlayTest {

    private val overlay = "ciacola-doc-stage-direct-edit"

    @Test
    fun theSlideStaysComposedAndStillFollowsItsContent() = runComposeUiTest {
        val doc = DeckDocument(id = "kept", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
            .apply { selectLocation("s1", 0) }
        var enabled by mutableStateOf(true)
        var slide by mutableStateOf("first")
        var builds = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(480.dp, 270.dp)) {
                    val shown = slide // Read here, so each slide comes with a content of its own.
                    DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.25f, enabled = enabled) {
                        remember { Any().also { builds++ } }
                        Box(Modifier.fillMaxSize().testTag(shown))
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(overlay).assertExists()
        assertEquals(1, builds)

        runOnIdle { enabled = false }
        waitForIdle()
        onAllNodesWithTag(overlay).fetchSemanticsNodes().let { assertEquals(0, it.size, "the overlay is off") }
        assertEquals(1, builds, "turning the overlay off keeps the slide")

        runOnIdle { slide = "second" }
        waitForIdle()
        onNodeWithTag("second").assertExists("the slide follows a new content")

        runOnIdle { enabled = true }
        waitForIdle()
        onNodeWithTag(overlay).assertExists()
        onNodeWithTag("second").assertExists()
        assertEquals(1, builds, "turning the overlay on keeps the slide")
    }
}
