package dev.sebastiano.ciacola.effects.v2

import dev.sebastiano.ciacola.document.MarkStyles

/**
 * The pen of a `mark` node. [PathTrimState.startFraction]..[PathTrimState.endFraction] is the part
 * of the mark's total length that is inked, in reading order; the mark renderer spreads it over
 * the mark's lines at one pen speed (`MarkGeometry.penSpans`).
 *
 * - `draw` (enter): the pen inks from the start of the range to its end (`forward`, the default),
 *   or from the end back to the start (`backward`).
 * - `erase` (exit): the ink goes away in the reading direction, so the start of the range clears
 *   first (`forward`, the default), or it un-draws from the end back to the start (`backward`).
 *
 * Without a curve the pen moves at a constant speed.
 */
object MarkPenEffects {

    fun evaluate(
        effectId: String,
        kind: EffectBuildKind,
        progress: Float,
        args: EffectArgs = EffectArgs.Empty,
        curve: CurveV2? = null,
    ): PathTrimState {
        val e = (curve?.sample(progress.coerceIn(0f, 1f)) ?: progress).coerceIn(0f, 1f)
        val backward = args.string("direction", MarkStyles.FORWARD) == MarkStyles.BACKWARD
        val (start, end) = when (kind) {
            EffectBuildKind.Emphasis -> 0f to 1f
            EffectBuildKind.Enter -> pen(erasing = false, backward = backward, e = e)
            // `draw` played as an exit runs the draw backwards: it un-draws from where the pen stopped.
            EffectBuildKind.Exit -> pen(erasing = true, backward = if (effectId == BuildEffects.DRAW) !backward else backward, e = e)
        }
        return if (end <= start) PathTrimState.Empty else PathTrimState(startFraction = start, endFraction = end)
    }

    private fun pen(erasing: Boolean, backward: Boolean, e: Float): Pair<Float, Float> = when {
        !erasing && !backward -> 0f to e
        !erasing -> (1f - e) to 1f
        !backward -> e to 1f
        else -> 0f to (1f - e)
    }
}
