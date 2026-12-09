package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The text emphasis pack: every effect rests exactly at progress 0 and 1, moves in between, is
 * deterministic, and staggers its pieces from first to last.
 */
class EmphasisPresetsTest {

    private val em = 100f
    private val eps = 1e-4f

    private fun context(index: Int = 0, count: Int = 1) = EffectEvalContext(
        nodeBounds = Rect(0f, 0f, 60f, 120f),
        piece = PieceContext(
            index = index,
            count = count,
            line = 0,
            indexInLine = index,
            lineLength = count,
            emPx = em,
            textBounds = Rect(0f, 0f, 1000f, 120f),
        ),
    )

    private fun eval(id: String, progress: Float, args: EffectArgs = EffectArgs.Empty, index: Int = 0, count: Int = 1): LayerState =
        MotionPresets.evaluate(
            assertNotNull(MotionPresets.resolve(id, EffectBuildKind.Emphasis, args), id),
            progress,
            context(index, count),
        )

    @Test
    fun `every pack effect is declared as an emphasis and resolves`() {
        for (id in EmphasisPresetDeclarations.ids) {
            val declaration = assertNotNull(BuildEffectRegistry.Standard.find(id), id)
            assertTrue(declaration.isEmphasis, id)
            assertNotNull(BuildEffects.declarations[id], id)
            assertNotNull(MotionPresets.resolve(id, EffectBuildKind.Emphasis, EffectArgs.Empty), id)
        }
        val sheen = assertNotNull(BuildEffectRegistry.Standard.find(EmphasisPresetDeclarations.SHEEN))
        assertTrue(sheen.isEmphasis)
        assertNotNull(BuildEffects.declarations[EmphasisPresetDeclarations.SHEEN])
    }

    @Test
    fun `every pack effect rests exactly at the start and end of the build, on every piece`() {
        for (id in EmphasisPresetDeclarations.ids) {
            for (count in listOf(1, 2, 7)) {
                for (index in 0 until count) {
                    for (p in listOf(0f, 1f)) {
                        val state = eval(id, p, index = index, count = count)
                        assertTrue(state.isIdentity, "$id piece $index/$count at $p: $state")
                    }
                }
            }
        }
    }

    @Test
    fun `every pack effect moves the text during the build`() {
        for (id in EmphasisPresetDeclarations.ids) {
            val moved = (1..19).any { step -> !eval(id, step / 20f, index = 0, count = 5).isIdentity }
            assertTrue(moved, id)
        }
    }

    @Test
    fun `evaluation is deterministic`() {
        for (id in EmphasisPresetDeclarations.ids) {
            for (step in 0..20) {
                val p = step / 20f
                assertEquals(eval(id, p, index = 2, count = 5), eval(id, p, index = 2, count = 5), "$id at $p")
            }
        }
    }

    @Test
    fun `declared defaults render the same as leaving the arguments out`() {
        for (id in EmphasisPresetDeclarations.ids) {
            val declaration = assertNotNull(BuildEffectRegistry.Standard.find(id))
            val defaults = EffectArgs(
                declaration.args.mapNotNull { spec ->
                    when (spec) {
                        is ParamSpec.FloatParam -> spec.name to spec.defaultValue
                        is ParamSpec.IntParam -> spec.name to spec.defaultValue
                        else -> null
                    }
                }.toMap(),
            )
            for (step in 0..20) {
                val p = step / 20f
                assertEquals(eval(id, p, index = 1, count = 4), eval(id, p, defaults, index = 1, count = 4), "$id at $p")
            }
        }
    }

    @Test
    fun `swept progress starts each piece later and keeps both ends at rest`() {
        val stagger = 0.5f
        // The first piece plays over the first half of the build, the last over the second half.
        assertEquals(0f, EmphasisPresets.sweptProgress(0f, 0f, stagger), eps)
        assertEquals(0.5f, EmphasisPresets.sweptProgress(0.25f, 0f, stagger), eps)
        assertEquals(1f, EmphasisPresets.sweptProgress(0.5f, 0f, stagger), eps)
        assertEquals(0f, EmphasisPresets.sweptProgress(0.5f, 1f, stagger), eps)
        assertEquals(0.5f, EmphasisPresets.sweptProgress(0.75f, 1f, stagger), eps)
        assertEquals(1f, EmphasisPresets.sweptProgress(1f, 1f, stagger), eps)
        // The middle piece starts a quarter of the way in.
        assertEquals(0f, EmphasisPresets.sweptProgress(0.25f, 0.5f, stagger), eps)
        assertEquals(0.5f, EmphasisPresets.sweptProgress(0.5f, 0.5f, stagger), eps)
        // No stagger plays every piece on the build's own progress.
        assertEquals(0.3f, EmphasisPresets.sweptProgress(0.3f, 1f, 0f), eps)
        // Stagger is clamped so the last piece always has time to play.
        assertEquals(1f, EmphasisPresets.sweptProgress(1f, 1f, 5f), eps)
        assertTrue(EmphasisPresets.sweptProgress(0.95f, 1f, 5f) > 0f)
    }

    @Test
    fun `piece position runs from 0 on the first piece to 1 on the last`() {
        assertEquals(0f, EmphasisPresets.piecePosition(context(0, 1).piece), eps)
        assertEquals(0f, EmphasisPresets.piecePosition(context(0, 5).piece), eps)
        assertEquals(0.5f, EmphasisPresets.piecePosition(context(2, 5).piece), eps)
        assertEquals(1f, EmphasisPresets.piecePosition(context(4, 5).piece), eps)
    }

    @Test
    fun `bounce lifts the first letter before the last`() {
        val early = 0.2f
        val first = eval(EmphasisPresetDeclarations.BOUNCE, early, index = 0, count = 5)
        val last = eval(EmphasisPresetDeclarations.BOUNCE, early, index = 4, count = 5)
        assertTrue(first.translationY < 0f, "first letter is up: ${first.translationY}")
        assertEquals(0f, last.translationY, eps)
        // A single hop peaks at the declared height (0.3 em) halfway through the piece's own window.
        val peak = eval(EmphasisPresetDeclarations.BOUNCE, 0.25f, index = 0, count = 5)
        assertEquals(-0.3f * em, peak.translationY, 0.5f)
    }

    @Test
    fun `zero stagger plays every piece together`() {
        val args = EffectArgs.of("stagger" to 0f)
        val first = eval(EmphasisPresetDeclarations.BOUNCE, 0.3f, args, index = 0, count = 5)
        val last = eval(EmphasisPresetDeclarations.BOUNCE, 0.3f, args, index = 4, count = 5)
        assertEquals(first, last)
    }

    @Test
    fun `zero amounts leave the text at rest`() {
        val cases = mapOf(
            EmphasisPresetDeclarations.BOUNCE to "height",
            EmphasisPresetDeclarations.WORD_POP to "amount",
            EmphasisPresetDeclarations.SWING to "angle",
            EmphasisPresetDeclarations.WEIGHT_PULSE to "amount",
            EmphasisPresetDeclarations.COLOR_SWEEP to "strength",
            EmphasisPresetDeclarations.RAINBOW to "strength",
        )
        for ((id, name) in cases) {
            for (step in 0..20) {
                assertTrue(eval(id, step / 20f, EffectArgs.of(name to 0f), index = 1, count = 3).isIdentity, "$id with $name 0")
            }
        }
    }

    @Test
    fun `weight pulse drives the chosen axis and nothing else`() {
        val wght = eval(EmphasisPresetDeclarations.WEIGHT_PULSE, 0.2f)
        assertTrue((wght.axisOffsets["wght"] ?: 0f) > 0f, "${wght.axisOffsets}")
        val wdth = eval(EmphasisPresetDeclarations.WEIGHT_PULSE, 0.2f, EffectArgs.of("axis" to "wdth"))
        assertEquals(setOf("wdth"), wdth.axisOffsets.keys)
        assertEquals(1f, wdth.alpha)
        assertEquals(0f, wdth.translationY)
    }

    @Test
    fun `color sweep tints with the chosen color and rainbow tints each letter differently`() {
        val sweep = eval(EmphasisPresetDeclarations.COLOR_SWEEP, 0.15f)
        assertNotNull(sweep.colorMatrix)
        val first = eval(EmphasisPresetDeclarations.RAINBOW, 0.5f, index = 0, count = 6)
        val third = eval(EmphasisPresetDeclarations.RAINBOW, 0.5f, index = 2, count = 6)
        assertNotNull(first.colorMatrix)
        assertNotNull(third.colorMatrix)
        assertFalse(first.colorMatrix contentEquals third.colorMatrix)
        // The hue turns over the build as well as across the text.
        assertNotEquals(
            EmphasisPresets.hueAt(EmphasisPresets.HueCycle(1f, 1f, 1f), 0.3f, 0f),
            EmphasisPresets.hueAt(EmphasisPresets.HueCycle(1f, 1f, 1f), 0.6f, 0f),
        )
    }

    @Test
    fun `blur focus blurs and dims without moving`() {
        val mid = eval(EmphasisPresetDeclarations.BLUR_FOCUS, 0.5f)
        assertTrue(mid.blurRadiusPx > 0f)
        assertTrue(mid.alpha < 1f)
        assertEquals(0f, mid.translationX)
        assertEquals(0f, mid.translationY)
        assertEquals(1f, mid.scaleX)
    }

    @Test
    fun `pack effects are not resolved for ids outside the pack`() {
        assertNull(EmphasisPresets.resolve("notAnEffect", EffectBuildKind.Emphasis, EffectArgs.Empty))
        assertFalse(EmphasisPresets.isPreset(EmphasisPresetDeclarations.SHEEN))
    }
}
