package dev.sebastiano.ciacola.document

import kotlin.math.roundToInt

/**
 * The timing of a text morph inside a container that travels in a Magic Move.
 *
 * The planner gives a track only to the outermost container, so the text has to fit in the container's
 * move, which lasts [durationMs]. Leaving words fade out first and new words fade in last, each for the
 * default share of that time ([TextMorphPhaseDefaults]). Kept words move for the whole of it: their
 * text's box moves with the container, and the two must stay together.
 */
fun nestedTextMorphSchedule(from: TextPayload, to: TextPayload, morph: TextMorphSpec, curve: Curve, durationMs: Int): PieceSchedule {
    val fromText = from.value.plainText
    val toText = to.value.plainText
    val diff = TextTokenizer.diff(fromText, toText, morph.by, morph.pruneStopwords)
    // A spring sets its own length, which is that of the whole move: too long for a fade.
    val fadeCurve = if (curve is Curve.Spring) Curve.EaseInOut else curve
    fun fadeMs(phase: SlotPhase): Int =
        (TextMorphPhaseDefaults.lengthFraction(phase, diff.exiting.isNotEmpty(), diff.entering.isNotEmpty()) * durationMs).roundToInt()
    val exitMs = fadeMs(SlotPhase.Exit)
    val enterMs = fadeMs(SlotPhase.Enter)
    val phases = Phases(
        exit = Timing(delayMs = 0, durationMs = exitMs, curve = fadeCurve),
        move = Timing(delayMs = 0, durationMs = durationMs, curve = curve),
        enter = Timing(delayMs = durationMs - enterMs, durationMs = enterMs, curve = fadeCurve),
    )
    return SegmentPlanner.buildTextMorphPieceSchedule(
        fromText = fromText,
        toText = toText,
        morph = TextMorphSpec(by = morph.by, pruneStopwords = morph.pruneStopwords, phases = phases),
        parentPhases = null,
        fallbackCurve = curve,
        fallbackDurationMs = durationMs,
    )
}
