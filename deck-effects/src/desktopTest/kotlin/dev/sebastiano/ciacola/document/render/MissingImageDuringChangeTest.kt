package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** An image without its file shows the same placeholder at rest and while a change plays on it. */
class MissingImageDuringChangeTest {
    /** A placeholder has no tint, so this change alters nothing on the slide. */
    private val tint = Build.Change(
        beat = 1,
        durationMs = 1000,
        curve = Curve.Linear,
        set = buildJsonObject { putJsonObject("image") { put("tint", "accent") } },
    )

    private fun assertKeepsPlaceholder(frame: FrameSpec) {
        val node = NodeSpec(id = "photo", frame = frame, image = ImagePayload("not-there.png"), builds = listOf(tint))
        val slide = SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
        val deck = DeckDocument(id = "missing-image-change", stage = compactStage(400, 240), slides = listOf(slide))
        val config = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())
        DocumentStageHarness(deck, initialConfig = config).use { h ->
            val rest = h.renderCurrent()
            assertTrue((0 until 240).any { y -> (0 until 400).any { x -> rest.pixelRgba(x, y)[0] > 60 } }, "the placeholder shows")
            assertFramesEqual(rest, h.seekSegment(h.valueStateIndex(0, 0), 0.5f), "during the change")
        }
    }

    @Test
    fun `a missing image with a size keeps its label during a change`() =
        assertKeepsPlaceholder(FrameSpec(40.0, 20.0, 300.0, 200.0))

    @Test
    fun `a missing image without a size keeps its place during a change`() = assertKeepsPlaceholder(FrameSpec(40.0, 20.0))
}
