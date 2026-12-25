package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.autofitFrameHeight
import kotlin.math.roundToInt

/** The [TextFitFrame] of this node, or `null` when its text does not shrink to fit. */
internal fun NodeSpec.textFitFrame(fallbackWidthPx: Int? = null): TextFitFrame? =
    autofitFrameHeight?.let { TextFitFrame(frame?.w?.roundToInt() ?: fallbackWidthPx, it) }

/** A wrap width with [paddingPx] added back, or `null` when the text does not wrap. */
internal fun outerWidthPx(wrapWidthPx: Int, paddingPx: Int): Int? =
    if (wrapWidthPx == Int.MAX_VALUE) null else wrapWidthPx + paddingPx

/**
 * The morph of a text whose value or style [change] alters, or `null` when it alters neither.
 * [fromNode] and [toNode] are the node before and after the change.
 */
internal fun buildChangeTextMorphState(
    rawNode: NodeSpec,
    fromNode: NodeSpec,
    toNode: NodeSpec,
    change: Build.Change,
    track: TrackPlan,
    clock: DeckClock,
): DocumentTextRenderState.Morph? {
    val (fromTxt, toTxt) = fromNode.text to toNode.text
    if (rawNode.kind != NodeKind.Text || fromTxt == null || toTxt == null || !needsTextMorph(fromTxt, toTxt)) return null
    val morphSpec = change.morph ?: toTxt.morph ?: fromTxt.morph ?: TextMorphSpec()
    val durMs = track.durationMs.coerceAtLeast(1)
    val elapsedMs = (clock.t - track.startMs.toFloat()).coerceIn(0f, durMs.toFloat())
    return DocumentTextRenderState.Morph(
        from = fromTxt,
        to = toTxt,
        by = morphSpec.by,
        pruneStopwords = morphSpec.pruneStopwords,
        schedule = track.pieces,
        totalDurationMs = durMs,
        elapsedMs = elapsedMs,
        moveCurve = (morphSpec.phases?.move?.curve ?: track.curve).toCurveV2(),
        interpolateLayoutSize = true,
        clockSegment = clock.segment.takeIf { clock.isActive },
        trackStartMs = track.startMs,
        fromFit = fromNode.textFitFrame(),
        toFit = toNode.textFitFrame(),
    )
}
