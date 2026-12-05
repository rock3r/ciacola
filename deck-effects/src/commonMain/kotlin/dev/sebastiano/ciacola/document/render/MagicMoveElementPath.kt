package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset

/**
 * The offset, in stage units, that bends a matched element's straight Magic Move onto its
 * `transition.elements[nodeId].path` at eased move [progress].
 *
 * The straight move already places the element at `start + (end - start) * progress`. The path is
 * relative to the start, so the element should sit at `start + path(progress)`. The difference is
 * `path(progress) - pathEnd * progress`, which is zero at both ends. So the element always starts
 * and lands exactly where the slides place it, even if the path's end no longer matches the
 * destination: the mismatch spreads over the move instead of popping at the end.
 *
 * A path that cannot be parsed or sampled gives [Offset.Zero], so the element moves straight. This
 * never throws: a bad path in a deck must not break presenting.
 */
internal fun magicMovePathOffset(path: String?, progress: Float): Offset {
    if (path.isNullOrBlank() || !progress.isFinite()) return Offset.Zero
    val p = progress.coerceIn(0f, 1f)
    val offset = runCatching {
        val at = sampleSvgPathOffset(path, p)
        val end = sampleSvgPathOffset(path, 1f)
        Offset(at.x - end.x * p, at.y - end.y * p)
    }.getOrNull() ?: return Offset.Zero
    return if (offset.x.isFinite() && offset.y.isFinite()) offset else Offset.Zero
}
