package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * One rule for every node kind: a node's content fills its frame, and the bounds Studio outlines
 * (the [StageInspectionRegistry] entry) are that same frame. Each node here has a frame larger than
 * its content needs, so a renderer that hugs its content would draw a smaller box than the outline.
 */
class NodeFrameBoundsTest {

    private val specimens = deckSpecimens {
        specimen("test.paragraph", label = "Paragraph") {
            content {
                Box(Modifier.fillMaxSize().testTag("specimen-content"))
            }
        }
    }

    private fun frameOf(node: NodeSpec): Rect {
        val f = node.frame!!
        return Rect(f.x!!.toFloat(), f.y!!.toFloat(), (f.x!! + f.w!!).toFloat(), (f.y!! + f.h!!).toFloat())
    }

    private fun assertRectNear(expected: Rect, actual: Rect?, what: String) {
        assertTrue(actual != null, "$what: missing bounds")
        val close = abs(expected.left - actual.left) <= 1f && abs(expected.top - actual.top) <= 1f &&
            abs(expected.right - actual.right) <= 1f && abs(expected.bottom - actual.bottom) <= 1f
        assertTrue(close, "$what: expected $expected but was $actual")
    }

    private fun renderAndCheck(node: NodeSpec, drawnTag: String, checkedId: String = node.id, frame: Rect = frameOf(node)) {
        val registry = StageInspectionRegistry()
        val doc = DeckDocument(
            id = "frame-bounds",
            stage = compactStage(width = 960, height = 540),
            slides = listOf(SlideSpec(id = "s1", title = "Frame bounds", nodes = listOf(node))),
        )
        DocumentStageHarness(
            doc,
            initialConfig = DocumentRenderConfig(
                baseDensity = 1f,
                themeName = "dark",
                fontsDir = bundledFontsDirPath(),
                specimens = specimens,
                stageDecorator = ContentDecorator { inner ->
                    CompositionLocalProvider(LocalStageInspectionRegistry provides registry) { inner() }
                },
            ),
        ).use { h ->
            h.settle(6)
            val drawn = h.onUiThread {
                h.scene.semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == drawnTag }
                    ?.boundsInRoot
            }
            assertRectNear(frame, drawn, "drawn box ($drawnTag)")
            assertRectNear(frame, registry.nodes[checkedId]?.stageBounds, "Studio outline bounds")
        }
    }

    @Test
    fun `code card fills a frame taller than its one line of code`() = renderAndCheck(
        node = NodeSpec(
            id = "code",
            frame = FrameSpec(x = 80.0, y = 60.0, w = 600.0, h = 240.0),
            code = CodePayload(value = "span.token { animation: fadeIn .22s; }", language = "css", fit = "fillWidth"),
        ),
        drawnTag = "doc-warp-surface-code",
    )

    @Test
    fun `code card fills the width its weight gives it in a row`() = renderAndCheck(
        node = NodeSpec(
            id = "row",
            frame = FrameSpec(x = 40.0, y = 50.0, w = 800.0, h = 200.0),
            row = ContainerPayload(
                gap = 20.0,
                children = listOf(
                    NodeSpec(
                        id = "code",
                        weight = 1.0,
                        frame = FrameSpec(h = 120.0),
                        code = CodePayload(value = "a = 1", language = "kotlin", fit = "fillWidth"),
                    ),
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(w = 200.0, h = 100.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                    ),
                ),
            ),
        ),
        drawnTag = "doc-warp-surface-code",
        checkedId = "code",
        // 800 px less the 200 px box and the 20 px gap.
        frame = Rect(40f, 50f, 620f, 170f),
    )

    @Test
    fun `specimen content is laid out in its frame`() = renderAndCheck(
        node = NodeSpec(
            id = "specimen",
            frame = FrameSpec(x = 40.0, y = 50.0, w = 390.0, h = 350.0),
            specimen = SpecimenPayload(ref = "test.paragraph"),
        ),
        drawnTag = "specimen-content",
    )

    @Test
    fun `short text keeps its node box at the frame`() = renderAndCheck(
        node = NodeSpec(
            id = "text",
            frame = FrameSpec(x = 300.0, y = 400.0, w = 380.0, h = 80.0),
            text = TextPayload(value = RichTextValue.Plain("animation")),
        ),
        drawnTag = "doc-node-text",
    )
}
