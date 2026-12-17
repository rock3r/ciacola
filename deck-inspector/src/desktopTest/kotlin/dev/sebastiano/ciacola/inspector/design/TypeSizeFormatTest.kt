package dev.sebastiano.ciacola.inspector.design

import kotlin.test.Test
import kotlin.test.assertEquals

/** The Type tab shows a size one way in the role list and in the editor: `60`, never `60.0`. */
class TypeSizeFormatTest {

    @Test
    fun wholeSizesHaveNoDecimal() {
        assertEquals("60", formatTypeSize(60.0))
        assertEquals("144", formatTypeSize(144.0))
        assertEquals("10", formatTypeSize(10.0))
    }

    @Test
    fun halfPointSizesKeepOneDecimal() {
        assertEquals("60.5", formatTypeSize(60.5))
        assertEquals("12.5", formatTypeSize(12.5))
    }
}
