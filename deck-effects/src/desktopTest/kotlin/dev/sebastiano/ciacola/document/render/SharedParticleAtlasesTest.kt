package dev.sebastiano.ciacola.document.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/**
 * A new particles node (for example a zoom thumbnail of a particles slide) reuses an atlas that an
 * earlier node built, instead of shaping its glyphs again in its first frame.
 */
class SharedParticleAtlasesTest {

    private fun atlas(): Pair<Image, Int> {
        val surface = Surface.makeRasterN32Premul(ParticleDrawCache.CELL, ParticleDrawCache.CELL)
        val image = surface.makeImageSnapshot()
        surface.close()
        return image to 1
    }

    @Test
    fun nodesWithTheSameLookShareOneAtlasAndOutliveEachOther() {
        val key = listOf("glyph", "test-${System.nanoTime()}", null, null, null)
        var builds = 0
        val build = { builds++; atlas() }

        val first = ParticleDrawCache()
        first.ensureAtlas(key, build)
        val second = ParticleDrawCache()
        second.ensureAtlas(key, build)

        assertEquals(1, builds, "The second node reuses the first node's atlas")
        assertSame(first.atlas, second.atlas)

        first.dispose()
        val shared = assertNotNull(second.atlas)
        assertFalse(shared.isClosed, "Disposing one node keeps the shared atlas usable for the other")
        assertNotNull(second.shader)

        val third = ParticleDrawCache()
        third.ensureAtlas(key, build)
        assertEquals(1, builds, "A node created after another one left still reuses the atlas")
        second.dispose()
        third.dispose()
    }
}
