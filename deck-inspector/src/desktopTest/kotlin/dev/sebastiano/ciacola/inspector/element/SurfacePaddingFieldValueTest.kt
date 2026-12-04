package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.PaddingSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Padding field shows one number only when all four sides agree (#202). */
class SurfacePaddingFieldValueTest {
    @Test
    fun noPaddingReadsAsZero() = assertEquals(0.0, surfacePaddingFieldValue(null))

    @Test
    fun uniformPaddingReadsAsItsValue() = assertEquals(20.0, surfacePaddingFieldValue(PaddingSpec(20.0)))

    @Test
    fun asymmetricPaddingReadsAsMixed() =
        assertNull(surfacePaddingFieldValue(PaddingSpec(left = 12.0, top = 8.0, right = 12.0, bottom = 8.0)))
}
