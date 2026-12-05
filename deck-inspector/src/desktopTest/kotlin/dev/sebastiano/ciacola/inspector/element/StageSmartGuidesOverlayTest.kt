package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StageSmartGuidesOverlayTest {

    private fun frameOf(store: DeckDocumentStore, id: String) = store.document.slides.first().nodes.first { it.id == id }.frame!!

    @Test
    fun draggingNearAnotherElementSnapsAndShowsAGuideUntilRelease() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        val px = density.density
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()

        // Drag "a" (x 100) right by 296 stage units: its left edge lands 4 units short of "b" (x 400) and snaps.
        overlay.performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(8) { moveBy(Offset(18.5f * px, 0f)) }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertExists()
        overlay.performMouseInput { release() }
        waitForIdle()
        onNodeWithTag("ciacola-doc-stage-snap-guides", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(400.0, frameOf(store, "a").x)

        // "late" (x 50) has not entered yet at this build, so a left edge 2 units from it does not snap.
        runOnIdle { store.undo() }
        overlay.performMouseInput {
            moveTo(Offset(100f * px, 75f * px))
            press()
            repeat(4) { moveBy(Offset(-6f * px, 0f)) }
            release()
        }
        waitForIdle()
        assertEquals(52.0, frameOf(store, "a").x)
    }
}
