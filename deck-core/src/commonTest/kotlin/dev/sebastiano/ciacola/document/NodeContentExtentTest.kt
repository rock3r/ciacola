package dev.sebastiano.ciacola.document

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals

class NodeContentExtentTest {

    private val frame = Rect(100f, 50f, 900f, 250f)

    @Test
    fun noContentSizeKeepsTheFrame() {
        assertEquals(frame, NodeContentExtent.clip(frame, null))
    }

    @Test
    fun contentNarrowerThanTheFrameClipsFromTheTopLeftCorner() {
        assertEquals(Rect(100f, 50f, 420f, 250f), NodeContentExtent.clip(frame, Size(320f, 200f)))
        assertEquals(Rect(100f, 50f, 420f, 130f), NodeContentExtent.clip(frame, Size(320f, 80f)))
    }

    @Test
    fun contentLargerThanTheFrameNeverGrowsIt() {
        assertEquals(frame, NodeContentExtent.clip(frame, Size(2000f, 900f)))
    }

    @Test
    fun updateWritesOnlyChangedSizes() {
        val extent = NodeContentExtent()
        extent.update(Size(10f, 20f))
        assertEquals(Size(10f, 20f), extent.size)
        extent.update(null)
        assertEquals(null, extent.size)
    }

    @Test
    fun drawnBoundsPivotAboutTheFullFrameAndMapOnlyTheDrawnPart() {
        // Frame 800 x 200 at (100, 100), centre (500, 200). The card covers its left 300 units.
        val node = NodeSpec(id = "code", scale = ScaleValue.Uniform(2.0))
        val content = Size(300f, 200f)
        // x: 100..400 scaled 2x about 500 gives -300..300; y: 100..300 about 200 gives 0..400.
        assertEquals(Rect(-300f, 0f, 300f, 400f), NodeDrawTransform.drawnBounds(node, frame.copy(top = 100f, bottom = 300f), content))
        // Without a transform the drawn part is the clipped frame.
        assertEquals(Rect(100f, 50f, 400f, 250f), NodeDrawTransform.drawnBounds(NodeSpec(id = "plain"), frame, content))
    }
}
