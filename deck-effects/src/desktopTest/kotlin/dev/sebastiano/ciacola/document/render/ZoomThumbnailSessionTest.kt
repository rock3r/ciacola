package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertTrue

/** A zoom thumbnail renders its target's specimens in an isolated still session. */
class ZoomThumbnailSessionTest {

    @Test
    fun `thumbnail specimens see a still session while the stage presents`() {
        val seen = CopyOnWriteArrayList<RenderPurpose>()
        val specimens = deckSpecimens {
            specimen("probe") {
                content {
                    seen += purpose
                    Box(Modifier.size(40.dp).background(Color.Green))
                }
            }
        }
        val doc = DeckDocument(
            id = "zoom-thumbnail-session",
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
                    nodes = listOf(NodeSpec(id = "probe", frame = FrameSpec(100.0, 100.0, 200.0, 120.0), specimen = SpecimenPayload(ref = "probe"))),
                ),
            ),
        )
        DocumentStageHarness(
            doc,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, specimens = specimens, fontsDir = bundledFontsDirPath()),
        ).use { h ->
            h.settle()
            // Only the thumbnail on the hub shows the target's specimen at this point.
            assertTrue(seen.isNotEmpty(), "the thumbnail draws the target's specimen")
            assertTrue(seen.all { it == RenderPurpose.Still }, "thumbnail specimens render in a still session, got $seen")
        }
    }
}
