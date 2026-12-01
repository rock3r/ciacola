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
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** A corner drag that wraps the text keeps going when the taller frame brings back the side handles (#191). */
@OptIn(ExperimentalTestApi::class)
class TextFrameResizeDragTest {

    private val doc = DeckDocument(
        id = "resize-drag",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 1200.0, h = 20.0),
                        text = TextPayload(value = RichTextValue.Plain("EYEBROW / PROVISIONAL")),
                    ),
                ),
            ),
        ),
    )

    /** One 20-unit line down to 600 units of width, then the text wraps into a 200-unit block. */
    private val wrapsBelow600 = DocumentTextHeightMeasurer { _, width -> if (width < 600.0) 200.0 else 20.0 }

    @Test
    fun `the drag survives the side handles coming back and commits the wrapped frame`() = runComposeUiTest {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { textHeightMeasurer = wrapsBelow600 }
        c.selectLocation("s1", 0)
        c.selectNode("t")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-stage-resize-handle-t-E", useUnmergedTree = true).assertDoesNotExist()

        val px = density.density
        onNodeWithTag("ciacola-stage-resize-handle-t-SE", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset(-40f * px, 0f)) } // 800 units to the left: 400 wide, wrapped
            release()
        }
        waitForIdle()

        val frame = store.document.slides.single().nodes.single().frame
        assertEquals(400.0, frame?.w, "the drag committed its width")
        assertEquals(200.0, frame?.h, "and grew to the wrapped text")
        onNodeWithTag("ciacola-stage-resize-handle-t-E", useUnmergedTree = true).assertExists()
    }
}
