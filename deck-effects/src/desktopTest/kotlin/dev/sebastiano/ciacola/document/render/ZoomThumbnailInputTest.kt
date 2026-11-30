package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nothing inside a zoom thumbnail takes input: no keyboard capture, no Studio inspection. */
@OptIn(ExperimentalComposeUiApi::class)
class ZoomThumbnailInputTest {

    private val doc = DeckDocument(
        id = "zoom-thumbnail-input",
        stage = compactStage(640, 360),
        slides = listOf(
            SlideSpec(
                id = "hub",
                background = Fill.Solid("#0B0D12"),
                nodes = listOf(NodeSpec(id = "toT", frame = FrameSpec(40.0, 40.0, 320.0, 180.0), zoom = ZoomPayload(target = "t"))),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toT"),
            ),
            SlideSpec(
                id = "t",
                // A keyboard specimen filling the whole target, so any click in the thumbnail lands on it.
                nodes = listOf(NodeSpec(id = "kb", frame = FrameSpec(0.0, 0.0, 640.0, 360.0), interactive = "keyboard", specimen = SpecimenPayload(ref = "pad"))),
            ),
        ),
    )

    private val specimens = deckSpecimens {
        specimen("pad") { content { Box(Modifier.fillMaxSize().background(Color(0xFF2563EB))) } }
    }

    @Test
    fun `clicking a keyboard specimen inside a thumbnail does not capture the presenter's keyboard`() {
        val controller = DocumentKeyboardCaptureController(isEditMode = false)
        val registry = StageInspectionRegistry()
        DocumentStageHarness(
            doc,
            initialConfig = DocumentRenderConfig(
                baseDensity = 1f,
                specimens = specimens,
                fontsDir = bundledFontsDirPath(),
                keyboardController = controller,
                stageDecorator = ContentDecorator { inner -> CompositionLocalProvider(LocalStageInspectionRegistry provides registry) { inner() } },
            ),
        ).use { h ->
            h.settle()
            val inThumbnail = Offset(200f, 130f)
            h.onUiThread {
                h.scene.sendPointerEvent(PointerEventType.Press, inThumbnail)
                h.scene.sendPointerEvent(PointerEventType.Release, inThumbnail)
            }
            h.settle()
            assertNull(controller.capturedNodeId, "a thumbnail click must not enter keyboard capture")
            assertNull(controller.capturedSlideId)
            // The hub's zoom node is an ordinary, inspectable node; nothing inside its thumbnail is.
            assertTrue("toT" in registry.nodes, "${registry.nodes.keys}")
            assertTrue("kb" !in registry.nodes, "${registry.nodes.keys}")
            assertEquals(null, controller.focusedKeyboardNodeId)
        }
    }
}
