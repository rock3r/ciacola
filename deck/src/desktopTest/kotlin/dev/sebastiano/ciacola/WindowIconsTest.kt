package dev.sebastiano.ciacola

import kotlin.test.Test
import kotlin.test.assertEquals

class WindowIconsTest {
    @Test
    fun theAppHasAnIconOfEverySize() {
        val sizes = listOf(16, 32, 48, 64, 128, 256)
        assertEquals(sizes.map { it to it }, WindowIcons.images.map { it.width to it.height })
    }
}
