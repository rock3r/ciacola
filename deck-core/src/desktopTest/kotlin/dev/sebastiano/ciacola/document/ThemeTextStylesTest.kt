package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThemeTextStylesTest {
    private val title = TextStyleOverride(size = 40.0)
    private val quote = TextStyleOverride(size = 30.0)
    private val typography = mapOf("title" to title, "quote" to quote)

    @Test
    fun `the letter case of a built-in style does not matter, that of a theme's own style does`() {
        assertEquals(title, typography.forStyle("Title"))
        assertEquals(quote, typography.forStyle("quote"))
        assertNull(typography.forStyle("Quote"))
        assertNull(typography.forStyle(null))
    }

    @Test
    fun `the exact name comes first`() {
        val other = TextStyleOverride(size = 50.0)
        assertEquals(other, (typography + ("Title" to other)).forStyle("Title"))
    }
}
