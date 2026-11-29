package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.effects.GlassLoupeEmergence
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Setting or clearing an optional loupe field animates from the value it renders with. */
class LoupeInterpolationTest {
    @Test
    fun `an omitted side stands in its default`() {
        assertNull(lerpWithDefault(null, null, 260.0, 0.5))
        assertEquals(260.0, lerpWithDefault(null, 500.0, 260.0, 0.0))
        assertEquals(380.0, lerpWithDefault(null, 500.0, 260.0, 0.5))
        assertEquals(500.0, lerpWithDefault(null, 500.0, 260.0, 1.0))
        assertEquals(380.0, lerpWithDefault(500.0, null, 260.0, 0.5))
        assertEquals(260.0, lerpWithDefault(500.0, null, 260.0, 1.0))
    }

    @Test
    fun `adding or removing the source blends the resolved values`() {
        assertNull(lerpOverride(null, null, 2.0, 4.0, 0.5))
        assertEquals(2.0, lerpOverride(null, null, 2.0, 4.0, 0.0, sourceChanges = true))
        assertEquals(3.0, lerpOverride(null, null, 2.0, 4.0, 0.5, sourceChanges = true))
        assertEquals(4.0, lerpOverride(null, null, 2.0, 4.0, 1.0, sourceChanges = true))
    }

    @Test
    fun `reduced motion dissolves a resting lens instead of emerging or melting it`() {
        val emerge = ContentEffectInvocation(LoupeGlass.EMERGE, EffectBuildKind.Enter, 0.25f, EffectArgs())
        val melt = ContentEffectInvocation(LoupeGlass.MELT, EffectBuildKind.Exit, 0.25f, EffectArgs())
        assertEquals(GlassLoupeEmergence(0.25f) to 1f, loupeGlassPresentation(emerge, reducedMotion = false))
        assertEquals(GlassLoupeEmergence.Resting to 0.25f, loupeGlassPresentation(emerge, reducedMotion = true))
        assertEquals(GlassLoupeEmergence.Resting to 0.75f, loupeGlassPresentation(melt, reducedMotion = true))
        assertEquals(GlassLoupeEmergence.Resting to 1f, loupeGlassPresentation(null, reducedMotion = true))
    }
}
