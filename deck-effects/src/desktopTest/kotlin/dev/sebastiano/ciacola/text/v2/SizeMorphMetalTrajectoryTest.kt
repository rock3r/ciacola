package dev.sebastiano.ciacola.text.v2

import dev.sebastiano.ciacola.text.v2.SizeMorphTrajectoryHarness.Layout
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The 60-sample edge trajectory of a 22 sp to 56 sp size-change move must stay within 0.5 px on
 * Metal, like the HankenGrotesk wrapped case in [MagicTextV2SafetyAndSubpixelParityTest] (#56).
 * These are the Metal cases that no other test covers. Where Metal is not available, the cases
 * run on CPU raster, as that test does.
 */
class SizeMorphMetalTrajectoryTest {

    @Test
    fun interSingleLine() = check("Inter", Layout.SingleLine)

    @Test
    fun interWrapped() = check("Inter", Layout.Wrapped)

    @Test
    fun hankenGroteskSingleLine() = check("HankenGrotesk", Layout.SingleLine)

    private fun check(family: String, layout: Layout) {
        MagicTextV2TestSupport.ensureComposeRegistered()
        SizeMorphTrajectoryHarness.withMetalOrRaster { target ->
            val result = SizeMorphTrajectoryHarness.measure(target, family, layout)
            assertTrue(
                result.maxDevPx <= 0.5,
                "${target.label} $family $layout trajectory dev exceeded 0.5 px: %.3f (${result.detail})".format(result.maxDevPx),
            )
        }
    }
}
