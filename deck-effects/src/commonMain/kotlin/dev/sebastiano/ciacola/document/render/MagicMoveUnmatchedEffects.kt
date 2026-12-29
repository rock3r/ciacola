package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.document.carriesUnmatchedObjects
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectEvalContext
import dev.sebastiano.ciacola.effects.v2.LayerState

/**
 * Layer states for Magic Move's unmatched objects when the transition names `unmatchedExit` /
 * `unmatchedEnter` build effects, or a node names its own `magicMove` motion: each object plays its
 * effect on its own exit or enter track, a pure function of the segment time [tMs]. Objects without
 * an effect are absent and fade (or cut).
 */
internal class MagicMoveUnmatchedEffects(
    val exits: Map<String, LayerState>,
    val enters: Map<String, LayerState>,
) {
    companion object {
        val None: MagicMoveUnmatchedEffects = MagicMoveUnmatchedEffects(emptyMap(), emptyMap())

        /**
         * True when [effectId] can carry a whole unmatched object in or out (the rule the lint and
         * the inspector share); anything else keeps the fade.
         */
        fun isPlayable(effectId: String?): Boolean =
            effectId != null && BuildEffectRegistry.Standard.find(effectId)?.carriesUnmatchedObjects == true

        /**
         * The node's own `magicMove` motion for this side, if it has one: a playable effect of its
         * own, or no effect (it keeps the transition's) with its own direction, args or timing.
         */
        fun nodeMotion(node: NodeSpec?, exiting: Boolean): UnmatchedMotion? =
            node?.magicMove?.let { if (exiting) it.exit else it.enter }?.takeIf { it.effect == null || isPlayable(it.effect) }

        /**
         * The effect an unmatched [node] plays on this side: its own `magicMove` motion, else the
         * transition's `unmatchedExit` / `unmatchedEnter`; `null` when it fades (or cuts).
         */
        fun effectFor(transition: TransitionSpec, node: NodeSpec?, exiting: Boolean): String? {
            if (!transition.fadeUnmatched) return null
            return nodeMotion(node, exiting)?.effect
                ?: (if (exiting) transition.unmatchedExit else transition.unmatchedEnter)?.takeIf(::isPlayable)
        }

        fun evaluate(
            transition: TransitionSpec,
            plan: SegmentPlan,
            tMs: Float,
            nodesById: (String) -> NodeSpec?,
            stageSize: Size,
            density: Float,
            reducedMotion: Boolean,
            colorResolver: DocumentColorResolver,
            measuredSizeOf: (nodeId: String, exiting: Boolean) -> Size? = { _, _ -> null },
            nodeOnSide: (nodeId: String, exiting: Boolean) -> NodeSpec? = { id, _ -> nodesById(id) },
        ): MagicMoveUnmatchedEffects {
            if (reducedMotion || !transition.fadeUnmatched) return None
            val exitId = transition.unmatchedExit?.takeIf(::isPlayable)
            val enterId = transition.unmatchedEnter?.takeIf(::isPlayable)
            val defaultArgs = buildEffectArgs(emptyMap(), transition.direction, colorResolver)
            val exits = HashMap<String, LayerState>()
            val enters = HashMap<String, LayerState>()
            for (track in plan.tracks) {
                val (defaultId, kind, out) = when (track.kind) {
                    TrackKind.TransitionExit -> Triple(exitId, EffectBuildKind.Exit, exits)
                    TrackKind.TransitionEnter -> Triple(enterId, EffectBuildKind.Enter, enters)
                    else -> continue
                }
                // A node's own `magicMove` motion directs it; the others follow the transition.
                val node = nodeOnSide(track.nodeId, kind == EffectBuildKind.Exit)
                val own = nodeMotion(node, kind == EffectBuildKind.Exit)
                val effectId = own?.effect ?: defaultId ?: continue
                val args = if (own == null) {
                    defaultArgs
                } else {
                    buildEffectArgs(own.args, own.direction ?: transition.direction, colorResolver)
                }
                // Size-dependent effects (the 3D ones keep their camera clear of the layer) need the
                // object's real size: as measured on its slide, else its frame, else the stage for an
                // auto-sized dimension (the same conservative fallback as a node build's bounds).
                val size = measuredSizeOf(track.nodeId, kind == EffectBuildKind.Exit)
                    ?.takeIf { it.width >= 1f && it.height >= 1f }
                    ?: nodesById(track.nodeId)?.frame.let { frame ->
                        Size((frame?.w ?: stageSize.width.toDouble()).toFloat(), (frame?.h ?: stageSize.height.toDouble()).toFloat())
                    }
                val bounds = Rect(0f, 0f, size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
                out[track.nodeId] = BuildEffects.evaluateLayer(
                    effectId = effectId,
                    kind = kind,
                    progress = rawProgress(tMs, track.startMs, track.durationMs),
                    context = EffectEvalContext(
                        nodeBounds = bounds,
                        stageSize = stageSize,
                        density = density,
                        // As for a build: a text with more lines does not move further.
                        emPx = node?.let { wholeTextEmPx(it, colorResolver, density) } ?: 0f,
                    ),
                    args = args,
                    curve = track.curve.toCurveV2(),
                )
            }
            return MagicMoveUnmatchedEffects(exits, enters)
        }
    }
}

/**
 * Who owns the stage hooks (connector anchor, Studio inspection) of an id that an exiting and an
 * entering unmatched root both use: `(exiting owns, entering owns)`, exactly one of them true.
 * Both sides' visibility is resolved the same way, from the named effect when there is one and
 * from the fade otherwise, and the more visible side wins (the entering one on a tie).
 * Without a named effect on either side, the fades go through [collidingLayerAlphas] for [mode],
 * the same override the overlay draws with, so the visible copy owns the hooks.
 */
internal fun MagicMoveUnmatchedEffects.collidingHookOwners(
    id: String,
    exitFadeAlpha: Float,
    enterFadeAlpha: Float,
    exitOpacity: Float,
    enterOpacity: Float,
    mode: CollidingCrossfade = CollidingCrossfade.Dissolve,
): Pair<Boolean, Boolean> {
    val exitLayer = exits[id]
    val enterLayer = enters[id]
    val (exitFade, enterFade) = if (exitLayer == null && enterLayer == null) {
        collidingLayerAlphas(mode, exitFadeAlpha, enterFadeAlpha)
    } else {
        exitFadeAlpha to enterFadeAlpha
    }
    val exit = (exitLayer?.alpha ?: exitFade).coerceIn(0f, 1f) * exitOpacity
    val enter = (enterLayer?.alpha ?: enterFade).coerceIn(0f, 1f) * enterOpacity
    val exitingOwns = exit > enter
    return exitingOwns to !exitingOwns
}
