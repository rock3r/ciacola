package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.review.LocalReviewStageBridge
import dev.sebastiano.ciacola.review.ReviewStageBridge
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The bounds Studio outlines and hit-tests for a node with its own `scale`, `origin` or `rotation`
 * are the bounds the renderer draws: the inspection registry's drawn bounds and the review target
 * both match the content's on-stage box, for a specimen scaled from its top-left corner, one
 * scaled about its centre, a rotated one, and a scaled text node. A code card that hugs its code
 * inside a wider frame is outlined at the card, with and without its own scale.
 */
class NodeDrawnBoundsTest {

    private val specimens = deckSpecimens {
        specimen("test.panel", label = "Panel") {
            content { Box(Modifier.fillMaxSize().testTag("panel-content")) }
        }
    }

    /** Records review targets the way the Studio review coordinator does. */
    private class RecordingReviewBridge : ReviewStageBridge {
        val targets = HashMap<String, Pair<LayoutCoordinates, NodeSpec?>>()
        val extents = HashMap<String, NodeContentExtent?>()
        override fun updateSceneHeader(header: String) = Unit
        override fun registerTarget(
            key: Any,
            kind: String,
            label: String,
            textSnippet: String,
            isContainer: Boolean,
            coordinates: LayoutCoordinates,
            nodeId: String?,
            drawnNode: NodeSpec?,
            contentExtent: NodeContentExtent?,
        ) {
            if (nodeId != null) {
                targets[nodeId] = coordinates to drawnNode
                extents[nodeId] = contentExtent
            }
        }
        override fun unregisterTarget(key: Any) = Unit
    }

    /** Bounds read while the slide is still composed (the registry forgets a node when it leaves). */
    private class Rendered(
        val layoutBounds: Rect?,
        val drawnBounds: Rect?,
        val liveDrawnBounds: Rect?,
        val reviewBounds: Rect?,
        val contentBounds: Rect?,
        val contentSize: Size?,
    )

    private fun render(node: NodeSpec, contentTag: String? = "panel-content"): Rendered {
        val registry = StageInspectionRegistry()
        val bridge = RecordingReviewBridge()
        val doc = DeckDocument(
            id = "drawn-bounds",
            stage = compactStage(width = 960, height = 540),
            slides = listOf(SlideSpec(id = "s1", title = "Drawn bounds", nodes = listOf(node))),
        )
        DocumentStageHarness(
            doc,
            initialConfig = DocumentRenderConfig(
                baseDensity = 1f,
                themeName = "dark",
                fontsDir = bundledFontsDirPath(),
                specimens = specimens,
                stageDecorator = ContentDecorator { inner ->
                    CompositionLocalProvider(
                        LocalStageInspectionRegistry provides registry,
                        LocalReviewStageBridge provides bridge,
                    ) { inner() }
                },
            ),
        ).use { h ->
            h.settle(6)
            return h.onUiThread {
                val content = contentTag?.let { tag ->
                    h.scene.semanticsOwners
                        .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                        .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                        ?.boundsInRoot
                }
                val review = bridge.targets[node.id]?.let { (coords, drawnNode) ->
                    NodeDrawTransform.drawnBoundsIn(coords.findRootCoordinates(), coords, drawnNode, bridge.extents[node.id]?.size)
                }
                Rendered(
                    layoutBounds = registry.nodes[node.id]?.stageBounds,
                    drawnBounds = registry.nodes[node.id]?.drawnStageBounds,
                    liveDrawnBounds = registry.liveDrawnStageBoundsOf(node.id),
                    reviewBounds = review,
                    contentBounds = content,
                    contentSize = registry.contentSizeOf(node.id),
                )
            }
        }
    }

    private fun assertRectNear(expected: Rect, actual: Rect?, what: String) {
        assertNotNull(actual, "$what: missing bounds")
        val close = abs(expected.left - actual.left) <= 1f && abs(expected.top - actual.top) <= 1f &&
            abs(expected.right - actual.right) <= 1f && abs(expected.bottom - actual.bottom) <= 1f
        assertTrue(close, "$what: expected $expected but was $actual")
    }

    private fun panel(id: String, frame: FrameSpec, scale: Double, origin: Vec2? = null, rotation: Double = 0.0) = NodeSpec(
        id = id,
        frame = frame,
        scale = ScaleValue.Uniform(scale),
        origin = origin,
        rotation = rotation,
        specimen = SpecimenPayload(ref = "test.panel"),
    )

    private fun checkSpecimen(node: NodeSpec, expectedDrawn: Rect) {
        val r = render(node)
        // The renderer draws the content inside the node's layer: that box is the ground truth.
        assertRectNear(expectedDrawn, r.contentBounds, "the renderer's drawn box")
        assertRectNear(expectedDrawn, r.drawnBounds, "Studio outline bounds")
        assertRectNear(expectedDrawn, r.liveDrawnBounds, "live outline bounds")
        assertRectNear(expectedDrawn, r.reviewBounds, "review target bounds")
        // Layout edits keep the authored frame.
        val f = node.frame!!
        assertRectNear(
            Rect(f.x!!.toFloat(), f.y!!.toFloat(), (f.x!! + f.w!!).toFloat(), (f.y!! + f.h!!).toFloat()),
            r.layoutBounds,
            "layout bounds",
        )
    }

    @Test
    fun `specimen scaled from its top-left corner is outlined where it draws`() = checkSpecimen(
        node = panel("tl", FrameSpec(x = 64.0, y = 55.0, w = 300.0, h = 200.0), scale = 1.4, origin = Vec2(0.0, 0.0)),
        expectedDrawn = Rect(64f, 55f, 64f + 420f, 55f + 280f),
    )

    @Test
    fun `specimen scaled about its centre is outlined where it draws`() = checkSpecimen(
        node = panel("centre", FrameSpec(x = 300.0, y = 200.0, w = 200.0, h = 100.0), scale = 1.25),
        expectedDrawn = Rect(275f, 187.5f, 525f, 312.5f),
    )

    @Test
    fun `rotated and scaled specimen is outlined by its drawn bounding box`() = checkSpecimen(
        // 90 degrees about the centre (400, 250) turns 200 x 100 into 100 x 200, then 1.2x: 120 x 240.
        node = panel("turned", FrameSpec(x = 300.0, y = 200.0, w = 200.0, h = 100.0), scale = 1.2, rotation = 90.0),
        expectedDrawn = Rect(340f, 130f, 460f, 370f),
    )

    @Test
    fun `scaled text node is outlined where it draws`() {
        val node = NodeSpec(
            id = "caption",
            frame = FrameSpec(x = 200.0, y = 300.0, w = 300.0, h = 60.0),
            scale = ScaleValue.Uniform(1.5),
            text = TextPayload(value = RichTextValue.Plain("Caption"), size = 32.0),
        )
        val r = render(node, contentTag = null)
        val layout = assertNotNull(r.layoutBounds, "layout bounds")
        assertEquals(300f, layout.width, 1f, "the text keeps its authored width")
        // 1.5x about the centre of whatever height the text lays out to.
        val expected = Rect(
            layout.center.x - layout.width * 0.75f,
            layout.center.y - layout.height * 0.75f,
            layout.center.x + layout.width * 0.75f,
            layout.center.y + layout.height * 0.75f,
        )
        assertRectNear(expected, r.drawnBounds, "Studio outline bounds")
        assertRectNear(expected, r.reviewBounds, "review target bounds")
    }

    private fun huggingCode(
        id: String,
        scale: Double? = null,
        origin: Vec2? = scale?.let { Vec2(0.0, 0.0) },
        rotation: Double = 0.0,
    ) = NodeSpec(
        id = id,
        // Far wider than one short line of code: the card hugs the code at the frame's left edge.
        frame = FrameSpec(x = 60.0, y = 80.0, w = 800.0, h = 120.0),
        scale = scale?.let { ScaleValue.Uniform(it) },
        origin = origin,
        rotation = rotation,
        code = CodePayload(value = "val x = 1", language = "kotlin"),
    )

    /**
     * A transformed card that hugs its code pivots about its full frame, as the renderer's layer
     * does. Studio's outline (the same [NodeDrawTransform.drawnBounds] the stage overlay uses), the
     * live inspection bounds and the review target all agree on it.
     */
    private fun checkTransformedHuggingCard(node: NodeSpec) {
        val r = render(node, contentTag = null)
        val size = assertNotNull(r.contentSize, "the card reports its drawn size")
        val frame = Rect(60f, 80f, 860f, 200f)
        val expected = NodeDrawTransform.drawnBounds(node, frame, size)
        assertRectNear(expected, r.liveDrawnBounds, "live inspection bounds")
        assertRectNear(expected, r.reviewBounds, "review target bounds")
        // A pivot about the clipped card instead of the frame lands elsewhere: the check can tell them apart.
        val wrongPivot = NodeDrawTransform.drawnBounds(node, Rect(60f, 80f, 60f + size.width, 80f + size.height))
        assertTrue(abs(wrongPivot.left - expected.left) > 20f || abs(wrongPivot.top - expected.top) > 20f, "fixture discriminates pivots")
    }

    @Test
    fun `rotated code card that hugs its code pivots about its full frame`() =
        checkTransformedHuggingCard(huggingCode("rot", rotation = 90.0))

    @Test
    fun `code card scaled about a corner origin pivots about its full frame`() =
        checkTransformedHuggingCard(huggingCode("org", scale = 1.5, origin = Vec2(1.0, 1.0)))

    @Test
    fun `code card that hugs its code is outlined at the card, not the frame`() {
        val node = huggingCode("hug")
        val r = render(node, contentTag = "doc-warp-surface-hug")
        val card = assertNotNull(r.contentBounds, "the drawn card")
        assertTrue(card.width < 400f, "the fixture card hugs its code: $card")
        assertRectNear(card, r.liveDrawnBounds, "Studio outline bounds")
        assertRectNear(card, r.reviewBounds, "review target bounds")
        // Layout edits keep the authored frame.
        assertRectNear(Rect(60f, 80f, 860f, 200f), r.layoutBounds, "layout bounds")
    }

    @Test
    fun `scaled code card that hugs its code is outlined at the scaled card`() {
        val r = render(huggingCode("hug2", scale = 1.5), contentTag = "doc-warp-surface-hug2")
        val unscaled = render(huggingCode("hug2"), contentTag = "doc-warp-surface-hug2").contentBounds!!
        // 1.5x from the frame's top-left corner, which is also the card's.
        val expected = Rect(60f, 80f, 60f + unscaled.width * 1.5f, 80f + unscaled.height * 1.5f)
        assertRectNear(expected, r.liveDrawnBounds, "Studio outline bounds")
        assertRectNear(expected, r.reviewBounds, "review target bounds")
    }
}
