package dev.sebastiano.ciacola.studio.warmup

import kotlin.test.Test
import kotlin.test.assertEquals

class WarmUpFramesPerPointTest {
    @Test
    fun `software rendering draws each point once, GPU rendering twice`() {
        assertEquals(1, warmUpFramesPerPoint("SOFTWARE_FAST"))
        assertEquals(1, warmUpFramesPerPoint("SOFTWARE_COMPAT"))
        assertEquals(1, warmUpFramesPerPoint("SOFTWARE"))
        assertEquals(2, warmUpFramesPerPoint("METAL"))
        assertEquals(2, warmUpFramesPerPoint("DIRECT3D"))
        assertEquals(2, warmUpFramesPerPoint("OPENGL"))
        assertEquals(2, warmUpFramesPerPoint("unknown"))
    }
}
