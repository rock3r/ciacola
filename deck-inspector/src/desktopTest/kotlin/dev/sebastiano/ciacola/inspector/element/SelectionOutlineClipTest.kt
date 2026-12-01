package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals

/** The selection outline stays on the slide when its node is dragged past the edge (#206). */
@OptIn(ExperimentalTestApi::class)
class SelectionOutlineClipTest {

    @Test
    fun `nothing of the outline is drawn on the pasteboard`() = runComposeUiTest {
        val pasteboard = Color(0xFFFF00FF)
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1040.dp, 620.dp).background(pasteboard).padding(40.dp)) {
                    Box(Modifier.size(960.dp, 540.dp).background(Color.Black)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        // `a` (x 100, w 200) dragged 200 to the left: it now spans -100..100 on the slide.
        runOnIdle {
            c.beginMultiDrag("a")
            c.updateMultiDrag(-200.0, 0.0)
        }
        waitForIdle()

        val d = density.density
        val pixels = onRoot().captureToImage().toPixelMap()
        val outlineTopY = (40f * d + 100f * 0.5f * d).roundToInt()
        val x = (20f * d).roundToInt() // halfway across the pasteboard band, where the top edge would run
        for (y in outlineTopY - 3..outlineTopY + 3) {
            assertEquals(pasteboard, pixels[x, y], "pasteboard pixel ($x, $y)")
        }
    }
}
