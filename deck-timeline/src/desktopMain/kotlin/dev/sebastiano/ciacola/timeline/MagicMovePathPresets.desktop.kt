package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.MotionPath
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** The path shapes the Animate pane offers for one Magic Move element. */
internal enum class MagicMovePathPreset(val label: String) {
    Straight("Straight"),
    ArcUp("Arc up"),
    ArcDown("Arc down"),

    /** A path written by hand or by another tool; the pane shows it but cannot rebuild it. */
    Custom("Custom"),
}

/** A path as the pane reads it: its preset and, for an arc, its height in stage units. */
internal data class MagicMovePathShape(val preset: MagicMovePathPreset, val heightPx: Int)

/**
 * Builds and recognises the preset paths for a move of ([dx], [dy]) stage units.
 *
 * An arc is one cubic from `0 0` to `dx dy` whose control points sit at a quarter and three
 * quarters of the chord, pushed sideways by `4/3 × height`. Its middle point is then exactly
 * `height` away from the straight line. "Up" bends towards the top of the stage (towards the left
 * for a purely vertical move), "down" the other way.
 */
internal object MagicMovePathPresets {

    const val DEFAULT_ARC_HEIGHT: Int = 120

    fun build(preset: MagicMovePathPreset, dx: Double, dy: Double, heightPx: Int): String? {
        val sign = when (preset) {
            MagicMovePathPreset.ArcUp -> 1.0
            MagicMovePathPreset.ArcDown -> -1.0
            else -> return null
        }
        val (nx, ny) = upNormal(dx, dy) ?: return null
        val push = sign * heightPx * 4.0 / 3.0
        val c1x = dx / 4 + nx * push
        val c1y = dy / 4 + ny * push
        val c2x = dx * 3 / 4 + nx * push
        val c2y = dy * 3 / 4 + ny * push
        return "M 0 0 C ${num(c1x)} ${num(c1y)} ${num(c2x)} ${num(c2y)} ${num(dx)} ${num(dy)}"
    }

    /** Reads [path] back as a preset; anything this pane did not write is [MagicMovePathPreset.Custom]. */
    fun read(path: String?, dx: Double, dy: Double): MagicMovePathShape {
        if (path.isNullOrBlank()) return MagicMovePathShape(MagicMovePathPreset.Straight, DEFAULT_ARC_HEIGHT)
        val custom = MagicMovePathShape(MagicMovePathPreset.Custom, DEFAULT_ARC_HEIGHT)
        val parsed = MotionPath.parse(path) ?: return custom
        val cubic = parsed.segments.filterIsInstance<MotionPath.Segment.Cubic>().singleOrNull() ?: return custom
        val (nx, ny) = upNormal(dx, dy) ?: return custom
        val push = (cubic.c1.x - dx / 4) * nx + (cubic.c1.y - dy / 4) * ny
        val height = (push * 3.0 / 4.0).roundToInt()
        val preset = if (height >= 0) MagicMovePathPreset.ArcUp else MagicMovePathPreset.ArcDown
        val rebuilt = build(preset, dx, dy, abs(height)) ?: return custom
        return if (sameShape(rebuilt, path)) MagicMovePathShape(preset, abs(height)) else custom
    }

    /** Whether a move of ([dx], [dy]) is long enough to bend. A turn in place leaves only floating-point noise. */
    fun canBend(dx: Double, dy: Double): Boolean = upNormal(dx, dy) != null

    /** The straight move of [nodeId] from [fromSlideId], laid out as the renderer lays it out. */
    fun displacement(doc: DeckDocument, fromSlideId: String, toSlideId: String, nodeId: String): Pair<Double, Double>? =
        pair(doc, fromSlideId, toSlideId, nodeId)?.let { displacement(it) }

    /**
     * The straight move of the centre of [pair]'s element, as the stage draws it. The top-left corner of
     * an element that turns or changes its size moves another way, so an arc for the corner would bend wrong.
     */
    fun displacement(pair: MatchedPair): Pair<Double, Double> {
        // Only layout knows where a row or a column places its children. Such an end is at 0, and half its size is no move.
        val unplaced = !pair.isDocumentDetermined && listOf(pair.fromAffine, pair.toAffine).any { it.tx == 0.0 && it.ty == 0.0 }
        if (unplaced) return pair.toTransform.tx - pair.fromTransform.tx to pair.toTransform.ty - pair.fromTransform.ty
        val start = pair.fromAffine.mapPoint((pair.fromNode.frame?.w ?: 0.0) / 2, (pair.fromNode.frame?.h ?: 0.0) / 2)
        val end = pair.toAffine.mapPoint((pair.toNode.frame?.w ?: 0.0) / 2, (pair.toNode.frame?.h ?: 0.0) / 2)
        return end.x - start.x to end.y - start.y
    }

    fun pair(doc: DeckDocument, fromSlideId: String, toSlideId: String, nodeId: String): MatchedPair? {
        val from = drawnSlide(doc, fromSlideId) ?: return null
        val to = drawnSlide(doc, toSlideId) ?: return null
        return CrossSlideGeometry.matchCrossSlidePairs(from, to, doc.stage).pairs.firstOrNull { it.nodeId == nodeId }
    }

    private fun upNormal(dx: Double, dy: Double): Pair<Double, Double>? {
        val len = hypot(dx, dy)
        if (len < 1e-6) return null
        // The two normals are (dy, -dx) and (-dy, dx); "up" has the smaller y (or the smaller x).
        val a = dy / len to -dx / len
        val b = -dy / len to dx / len
        return when {
            abs(a.second - b.second) > 1e-9 -> if (a.second < b.second) a else b
            else -> if (a.first < b.first) a else b
        }
    }

    private fun sameShape(a: String, b: String): Boolean {
        val pa = MotionPath.parse(a)?.segments ?: return false
        val pb = MotionPath.parse(b)?.segments ?: return false
        return pa.size == pb.size && pa.zip(pb).all { (x, y) -> x.javaClass == y.javaClass && close(x, y) }
    }

    private fun close(a: MotionPath.Segment, b: MotionPath.Segment): Boolean {
        fun pts(s: MotionPath.Segment) = when (s) {
            is MotionPath.Segment.Cubic -> listOf(s.c1, s.c2, s.end)
            else -> listOf(s.end)
        }
        return pts(a).zip(pts(b)).all { (p, q) -> abs(p.x - q.x) < 1.0 && abs(p.y - q.y) < 1.0 }
    }

    private fun num(v: Double): String {
        val r = (v * 10).roundToInt() / 10.0
        return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
    }
}
