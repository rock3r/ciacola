package dev.sebastiano.ciacola.effects

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ShaderErrorSummaryTest {
    @Test
    fun `a shader error summary keeps only a short first line`() {
        val longLine = "x".repeat(500)
        val summary = shaderErrorSummary(IllegalStateException("$longLine\nsecret-shader-marker"))
        assertEquals(161, summary.length)
        assertFalse("secret-shader-marker" in summary)
        assertEquals("IllegalStateException", shaderErrorSummary(IllegalStateException()))
        assertEquals("bad size", shaderErrorSummary(IllegalArgumentException("\n  bad size  \nmore")))
    }
}
