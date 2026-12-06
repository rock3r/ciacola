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
}
