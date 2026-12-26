package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectEvalContext
import dev.sebastiano.ciacola.effects.v2.EffectTier
import dev.sebastiano.ciacola.effects.v2.LayerState

/** How many steps of a build [loupeLensLayer] looks at. An effect that fades in less time than one step only pops. */
private const val FADE_CHECK_STEPS = 16

/**
 * The state of a loupe's lens while a build plays on it. The lens takes only the alpha of a build, because its
 * other values would move the slide content that the loupe wraps.
 *
 * An enter or exit whose effect does not fade (a wipe, a move, a shader) would make the lens pop, so the lens
 * dissolves instead, with [buildCurve]. An effect that fades keeps its own fade, played with [curve]. `appear`
 * shows and hides the lens at once, as its name says.
 */
internal fun loupeLensLayer(
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    context: EffectEvalContext,
    args: EffectArgs,
    curve: CurveV2?,
    buildCurve: CurveV2,
): LayerState {
    fun effectAt(p: Float): LayerState =
        BuildEffects.evaluateLayer(effectId = effectId, kind = kind, progress = p, context = context, args = args, curve = curve)

    val tier = BuildEffects.declarations[effectId]?.tier ?: EffectTier.Layer
    val drawsLayer = tier == EffectTier.Layer || tier == EffectTier.Text
    if (kind == EffectBuildKind.Emphasis) return if (drawsLayer) effectAt(progress) else LayerState.Identity
    val keepsOwnFade = effectId == BuildEffects.APPEAR ||
        (drawsLayer && (1 until FADE_CHECK_STEPS).any { effectAt(it / FADE_CHECK_STEPS.toFloat()).alpha < 0.999f })
    if (keepsOwnFade) return effectAt(progress)
    return BuildEffects.evaluateLayer(effectId = BuildEffects.DISSOLVE, kind = kind, progress = progress, context = context, curve = buildCurve)
}
