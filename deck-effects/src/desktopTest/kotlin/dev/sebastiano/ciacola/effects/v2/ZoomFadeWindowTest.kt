package dev.sebastiano.ciacola.effects.v2

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `fadeWindow` is the share of a `zoom` build the fade takes: the first share in, the last share out. */
class ZoomFadeWindowTest {

    private val context = EffectEvalContext(density = 1f)

    private fun alpha(kind: EffectBuildKind, progress: Float, args: EffectArgs): Float =
        BuildEffects.evaluateLayer(BuildEffects.ZOOM, kind, progress, context, args, CurveV2.Linear).alpha

    @Test
    fun `an exit fades over the last share of the build`() {
        val args = EffectArgs.of("fadeWindow" to 0.2f)
        assertEquals(1f, alpha(EffectBuildKind.Exit, 0.5f, args), 1e-4f)
        assertEquals(1f, alpha(EffectBuildKind.Exit, 0.8f, args), 1e-4f)
        assertEquals(0.5f, alpha(EffectBuildKind.Exit, 0.9f, args), 1e-3f)
        assertEquals(0f, alpha(EffectBuildKind.Exit, 1f, args), 1e-4f)
    }

    @Test
    fun `an exit mirrors the entrance`() {
        val args = EffectArgs.of("fadeWindow" to 0.4f)
        for (step in 0..20) {
            val p = step / 20f
            assertEquals(alpha(EffectBuildKind.Enter, 1f - p, args), alpha(EffectBuildKind.Exit, p, args), 1e-3f, "at $p")
        }
    }

    @Test
    fun `without a fade window the exit fades over the whole build`() {
        assertEquals(0.75f, alpha(EffectBuildKind.Exit, 0.25f, EffectArgs.Empty), 1e-4f)
        assertTrue(alpha(EffectBuildKind.Exit, 0.5f, EffectArgs.Empty) < 0.6f)
    }
}
