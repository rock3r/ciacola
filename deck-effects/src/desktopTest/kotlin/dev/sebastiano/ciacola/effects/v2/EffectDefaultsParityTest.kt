package dev.sebastiano.ciacola.effects.v2

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The defaults an editor shows for an effect must be what the effect renders when the argument is
 * left out: a deck that writes the shown default looks the same as one that writes nothing.
 */
class EffectDefaultsParityTest {

    // Slides draw at density 2. An argument is in slide pixels, so its default must not follow the density.
    private val context = EffectEvalContext(density = 2f)

    private fun declaredDefaults(effectId: String, kind: EffectBuildKind): EffectArgs {
        val declaration = assertNotNull(BuildEffectRegistry.Standard.find(effectId), effectId)
        val values = declaration.argsFor(isExit = kind == EffectBuildKind.Exit).mapNotNull { spec ->
            when (spec) {
                is ParamSpec.FloatParam -> spec.name to spec.defaultValue
                is ParamSpec.IntParam -> spec.name to spec.defaultValue
                else -> null
            }
        }.toMap()
        return EffectArgs(values)
    }

    private fun assertSameWithDeclaredDefaults(effectId: String, kind: EffectBuildKind, names: List<String>) {
        val defaults = declaredDefaults(effectId, kind)
        for (name in names) assertTrue(name in defaults.values, "$effectId declares $name")
        val onlyNamed = EffectArgs(defaults.values.filterKeys { it in names })
        for (step in 0..20) {
            val p = step / 20f
            assertEquals(
                BuildEffects.evaluateLayer(effectId, kind, p, context),
                BuildEffects.evaluateLayer(effectId, kind, p, context, onlyNamed),
                "$effectId $kind at $p",
            )
        }
    }

    @Test
    fun `pop renders its declared start scale and overshoot by default`() {
        assertSameWithDeclaredDefaults(BuildEffects.POP, EffectBuildKind.Enter, listOf("initialScale", "overshootScale"))
    }

    @Test
    fun `blur renders its declared radius by default`() {
        assertSameWithDeclaredDefaults(BuildEffects.BLUR, EffectBuildKind.Enter, listOf("radius"))
        assertSameWithDeclaredDefaults(BuildEffects.BLUR, EffectBuildKind.Exit, listOf("radius"))
    }

    @Test
    fun `fade and move travels its declared distance by default`() {
        assertSameWithDeclaredDefaults(BuildEffects.FADE_MOVE, EffectBuildKind.Enter, listOf("distance"))
        assertSameWithDeclaredDefaults(BuildEffects.FADE_MOVE, EffectBuildKind.Exit, listOf("distance"))
    }

    @Test
    fun `zoom renders its declared start and end scale by default`() {
        assertSameWithDeclaredDefaults(BuildEffects.ZOOM, EffectBuildKind.Enter, listOf("fromScale", "toScale"))
        assertSameWithDeclaredDefaults(BuildEffects.ZOOM, EffectBuildKind.Exit, listOf("fromScale", "toScale"))
    }

    @Test
    fun `jiggle renders its declared amplitude and cycles by default`() {
        assertSameWithDeclaredDefaults(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, listOf("amplitude", "cycles"))
    }

    @Test
    fun `pop grows from a small point and overshoots`() {
        val start = BuildEffects.evaluateLayer(BuildEffects.POP, EffectBuildKind.Enter, 0.01f, context)
        assertTrue(start.scaleX < 0.35f, "pop starts small, was ${start.scaleX}")
        val peak = (1..99).maxOf { BuildEffects.evaluateLayer(BuildEffects.POP, EffectBuildKind.Enter, it / 100f, context).scaleX }
        assertTrue(peak > 1.08f, "pop overshoots past its rest size, peak was $peak")
        assertEquals(1f, BuildEffects.evaluateLayer(BuildEffects.POP, EffectBuildKind.Enter, 1f, context).scaleX)
    }

    @Test
    fun `jiggle pieces shake out of step and in proportion to their font`() {
        fun piece(index: Int) = context.copy(piece = PieceContext(index = index, count = 5, emPx = 96f))
        val p = 0.3f
        val first = BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, p, piece(0))
        val second = BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, p, piece(1))
        assertTrue(abs(first.rotationZ - second.rotationZ) > 0.5f, "neighbours differ: ${first.rotationZ} vs ${second.rotationZ}")

        // A piece's sideways shake follows its font size; a whole node keeps its pixel shake.
        val maxShift = (1..99).maxOf {
            abs(BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, it / 100f, piece(0)).translationX)
        }
        val wholeShift = (1..99).maxOf {
            abs(BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, it / 100f, context).translationX)
        }
        assertTrue(maxShift > wholeShift, "piece shake $maxShift should exceed the whole-node $wholeShift")

        // Endpoints stay at rest for every piece.
        for (i in 0 until 5) {
            assertEquals(LayerState.Identity.rotationZ, BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, 0f, piece(i)).rotationZ, 1e-4f)
            assertEquals(0f, BuildEffects.evaluateLayer(BuildEffects.JIGGLE, EffectBuildKind.Emphasis, 1f, piece(i)).rotationZ, 1e-4f)
        }
    }
}
