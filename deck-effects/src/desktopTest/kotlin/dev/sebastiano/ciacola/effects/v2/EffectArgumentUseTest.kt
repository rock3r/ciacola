package dev.sebastiano.ciacola.effects.v2

import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** An editor shows an argument for a build only when that kind of build plays it ([BuildEffectDeclaration.emphasisArgs]). */
class EffectArgumentUseTest {

    private val effects = listOf(
        MotionPresetDeclarations.FOCUS_PULL,
        MotionPresetDeclarations.DRUM,
        MotionPresetDeclarations.FLIP,
        MotionPresetDeclarations.LETTER_FIELD,
    ).map { assertNotNull(BuildEffectRegistry.Standard.find(it), it) }

    /** A value of [spec] that differs from its default. */
    private fun otherValue(spec: ParamSpec<*>): Any = when (spec) {
        is ParamSpec.FloatParam -> spec.range.run { if (spec.defaultValue == endInclusive) start else endInclusive }
        is ParamSpec.IntParam -> spec.range.run { if (spec.defaultValue == last) first else last }
        is ParamSpec.BooleanParam -> !spec.defaultValue
        is ParamSpec.ChoiceParam -> spec.choices.first { it != spec.defaultValue }
        else -> error("no other value for ${spec.name}")
    }

    /** All that [effect] draws over a [kind] build with [args]. */
    private fun played(effect: BuildEffectDeclaration, kind: EffectBuildKind, args: EffectArgs): Any? =
        if (RepeaterPresets.isRepeaterPreset(effect.id)) {
            (0..20).map { RepeaterPresets.evaluate(effect.id, kind, it / 20f, args, reducedMotion = false) }
        } else {
            MotionPresets.resolve(effect.id, kind, args)
        }

    private fun plays(effect: BuildEffectDeclaration, kind: EffectBuildKind, spec: ParamSpec<*>): Boolean =
        played(effect, kind, EffectArgs(mapOf(spec.name to otherValue(spec)))) != played(effect, kind, EffectArgs())

    @Test
    fun `an enter and an exit play every argument that is not only for an emphasis`() {
        for (effect in effects) {
            assertEquals(played(effect, EffectBuildKind.Enter, EffectArgs()), played(effect, EffectBuildKind.Enter, EffectArgs()), effect.id)
            for (kind in listOf(EffectBuildKind.Enter, EffectBuildKind.Exit)) for (spec in effect.args) {
                assertEquals(spec.name !in effect.emphasisArgs, plays(effect, kind, spec), "${effect.id} $kind ${spec.name}")
            }
        }
    }

    @Test
    fun `an emphasis plays the arguments that are only for it`() {
        for (effect in effects) {
            val names = effect.args.map { it.name }
            assertTrue(effect.emphasisArgs.isNotEmpty() && names.containsAll(effect.emphasisArgs), effect.id)
            for (spec in effect.args) {
                if (spec.name in effect.emphasisArgs) assertTrue(plays(effect, EffectBuildKind.Emphasis, spec), "${effect.id} ${spec.name}")
            }
        }
    }
}
