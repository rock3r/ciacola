package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A node's `repeat`: the repeater draws the node's content [count] more times behind it (or a
 * [columns] × [rows] field around it), each copy moved, scaled, turned, faded and recoloured a
 * little more than the one before.
 *
 * - `"line"` [layout]: copy `k` (1..[count]) sits `k × step` from the original. A small step and a
 *   dark-to-accent colour ramp read as a solid extrusion (a depth stack).
 * - `"grid"` [layout]: a field of [columns] × [rows] cells centred on the original, [spacing]
 *   apart (default: the node's size × 1.1). The centre cell is the original itself.
 *
 * Every ramp runs from `from` on the copy nearest the original to `to` on the farthest one (the
 * first and last copies of a line; the cells next to the centre and the corner cells of a grid).
 * When every copy is equally far (one copy, or a 2 × 2 grid), they all get `from`. [colors] tints each copy to a single colour
 * (keeping its alpha); without it the copies keep the content's own colours. [phase] is the
 * per-copy delay, in cycles, that the repeater presets (`depthStack`, `letterField`) use instead of
 * their `phasePerCopy` arg.
 *
 * Drawing is a pure function of the node size and the build progress, so stills and video export
 * always show the same frames.
 */
@Immutable
@Serializable
data class RepeatSpec(
    val count: Int? = null,
    val layout: String = RepeatLayouts.LINE,
    val step: Vec2? = null,
    val columns: Int? = null,
    val rows: Int? = null,
    val spacing: Vec2? = null,
    val scale: RepeatRamp? = null,
    val rotation: RepeatRamp? = null,
    val opacity: RepeatRamp? = null,
    val colors: RepeatColorRamp? = null,
    val phase: Double? = null,
    /** Draw the original content on top of its copies (default `true`). `false` leaves only the copies. */
    val original: Boolean = true,
)

/** A numeric ramp across the copies: [from] on the nearest copy, [to] on the farthest. */
@Immutable
@Serializable
data class RepeatRamp(val from: Double? = null, val to: Double? = null)

/** A colour ramp across the copies (hex or theme tokens): [from] on the nearest copy, [to] on the farthest. */
@Immutable
@Serializable
data class RepeatColorRamp(val from: String, val to: String)

object RepeatLayouts {
    const val LINE: String = "line"
    const val GRID: String = "grid"
    val ALL: Set<String> = linkedSetOf(LINE, GRID)
}

object RepeatDefaults {
    const val LINE_COUNT: Int = 30
    const val GRID_COLUMNS: Int = 7
    const val GRID_ROWS: Int = 5
    val LINE_STEP: Vec2 = Vec2(3.0, 3.0)

    /** Default grid pitch, as a multiple of the node's size. */
    const val GRID_PITCH: Double = 1.1

    /**
     * Copies per node that hold 60 fps at 1920×1080: `RepeatRenderTest.frameBudget` measured a
     * 399-copy field at about 8 to 13 ms p95 on Metal. Lint warns `REPEAT_OVER_BUDGET` above it.
     */
    const val COPY_BUDGET: Int = 400

    /** Hard cap the renderer never exceeds, whatever the document says. */
    const val COPY_HARD_CAP: Int = 2_000
}

/**
 * Animation a repeater preset applies to the copies on one frame (see `depthStack` and
 * `letterField` in [MotionPresetDeclarations]). A `null` motion draws the copies at rest.
 *
 * - [turnDeg]: degrees the line's step direction is turned by.
 * - [reveal]: field entrance progress (`1` = every copy shown). A copy at normalised distance `d`
 *   from the original starts at `d × revealSpread` and is fully in by `d × revealSpread + (1 − revealSpread)`.
 * - [wave]: travelling-wave strength (`0..1`, already faded in and out); [wavePhase] is the cycles
 *   elapsed, [phasePerCopy] the delay per copy step (line) or per cell of distance (grid; along
 *   the column index, so it travels left to right, when [radial] is false). [liftEm], [swell], [tiltDeg] and [dim] are the wave's
 *   offset (em of the node's line height, up), scale, turn and opacity dip at its trough.
 * - [copiesAlpha] fades every copy (used when a preset borrows its own defaults because the node
 *   has no `repeat`), [originalAlpha] fades the original.
 * - [fallback]: the repeat the preset draws when the node has none of its own.
 */
@Immutable
data class RepeatMotion(
    val turnDeg: Float = 0f,
    val reveal: Float = 1f,
    val revealSpread: Float = 0.7f,
    val wave: Float = 0f,
    val wavePhase: Float = 0f,
    val phasePerCopy: Float = 0f,
    val radial: Boolean = true,
    val liftEm: Float = 0f,
    val swell: Float = 0f,
    val tiltDeg: Float = 0f,
    val dim: Float = 0f,
    val copiesAlpha: Float = 1f,
    val originalAlpha: Float = 1f,
    val fallback: RepeatSpec? = null,
)

/**
 * One copy to draw: offset from the original, scale and turn about the content's centre, opacity,
 * and where it sits on the colour ramp ([colorT] `0..1`, or `NaN` to keep the content's colours).
 */
@Immutable
data class RepeatCopy(
    val dx: Float,
    val dy: Float,
    val scale: Float,
    val rotationDeg: Float,
    val alpha: Float,
    val colorT: Float,
)

/** Pure, deterministic layout of a [RepeatSpec]'s copies, shared by the renderer and the tests. */
object RepeaterMath {

    /** Copies [spec] draws (before the hard cap); a grid's centre cell is the original. */
    fun copyCount(spec: RepeatSpec): Int = when (spec.layout) {
        RepeatLayouts.GRID -> {
            val cells = (spec.columns ?: RepeatDefaults.GRID_COLUMNS).coerceAtLeast(1).toLong() *
                (spec.rows ?: RepeatDefaults.GRID_ROWS).coerceAtLeast(1).toLong()
            val centre = if (hasCentreCell(spec)) 1 else 0
            (cells - centre).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        else -> (spec.count ?: RepeatDefaults.LINE_COUNT).coerceAtLeast(0)
    }

    private fun hasCentreCell(spec: RepeatSpec): Boolean {
        val cols = (spec.columns ?: RepeatDefaults.GRID_COLUMNS).coerceAtLeast(1)
        val rows = (spec.rows ?: RepeatDefaults.GRID_ROWS).coerceAtLeast(1)
        return cols % 2 == 1 && rows % 2 == 1
    }

    /**
     * The copies of [spec] for a node [width] × [height] (stage units), in drawing order: the
     * farthest first, so nearer copies (and the original after them) sit on top.
     */
    fun layout(spec: RepeatSpec, width: Float, height: Float, motion: RepeatMotion? = null): List<RepeatCopy> =
        when (spec.layout) {
            RepeatLayouts.GRID -> gridLayout(spec, width, height, motion)
            else -> lineLayout(spec, height, motion)
        }

    /**
     * The copies a Magic Move draws at [progress] (`0..1`) between a node's [from] copies and its
     * [to] copies, both as [layout] returns them (farthest first). Copies pair by nearness: the
     * nearest copy of [from] with the nearest copy of [to], the second nearest with the second
     * nearest, and so on. A paired copy moves, scales, turns, fades and moves along the colour ramp
     * from one to the other. A copy that only the longer list has stays where it is and fades out
     * (a [from] copy) or in (a [to] copy). The result is farthest first, like [layout]. At `0` it is
     * [from] and at `1` it is [to], so the transition starts and ends on the slides' own copies.
     */
    fun blend(from: List<RepeatCopy>, to: List<RepeatCopy>, progress: Float): List<RepeatCopy> {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0f) return from
        if (p >= 1f) return to
        val nf = from.size
        val nt = to.size
        val n = maxOf(nf, nt)
        val out = ArrayList<RepeatCopy>(n)
        // Rank 0 is the nearest copy, the last entry of each list.
        for (rank in n - 1 downTo 0) {
            val a = if (rank < nf) from[nf - 1 - rank] else null
            val b = if (rank < nt) to[nt - 1 - rank] else null
            out += when {
                a != null && b != null -> RepeatCopy(
                    dx = a.dx + (b.dx - a.dx) * p,
                    dy = a.dy + (b.dy - a.dy) * p,
                    scale = a.scale + (b.scale - a.scale) * p,
                    rotationDeg = a.rotationDeg + (b.rotationDeg - a.rotationDeg) * p,
                    alpha = a.alpha + (b.alpha - a.alpha) * p,
                    // Tinted and untinted copies cannot blend: the copy switches halfway.
                    colorT = when {
                        !a.colorT.isNaN() && !b.colorT.isNaN() -> a.colorT + (b.colorT - a.colorT) * p
                        p < 0.5f -> a.colorT
                        else -> b.colorT
                    },
                )
                a != null -> a.copy(alpha = a.alpha * (1f - p))
                else -> b!!.copy(alpha = b.alpha * p)
            }
        }
        return out
    }

    private fun lineLayout(spec: RepeatSpec, height: Float, motion: RepeatMotion?): List<RepeatCopy> {
        val count = copyCount(spec).coerceAtMost(RepeatDefaults.COPY_HARD_CAP)
        if (count <= 0) return emptyList()
        val step = spec.step ?: RepeatDefaults.LINE_STEP
        var sx = step.x.toFloat()
        var sy = step.y.toFloat()
        val turn = motion?.turnDeg ?: 0f
        if (turn != 0f) {
            val r = turn * (PI / 180.0).toFloat()
            val c = cos(r)
            val s = sin(r)
            val nx = sx * c - sy * s
            sy = sx * s + sy * c
            sx = nx
        }
        val out = ArrayList<RepeatCopy>(count)
        for (k in count downTo 1) {
            val t = if (count == 1) 0f else (k - 1f) / (count - 1f)
            val base = baseCopy(spec, k * sx, k * sy, t)
            out += animate(base, spec, motion, t, k.toFloat(), height)
        }
        return out
    }

    private fun gridLayout(spec: RepeatSpec, width: Float, height: Float, motion: RepeatMotion?): List<RepeatCopy> {
        val cols = (spec.columns ?: RepeatDefaults.GRID_COLUMNS).coerceAtLeast(1)
        val rows = (spec.rows ?: RepeatDefaults.GRID_ROWS).coerceAtLeast(1)
        val pitch = spec.spacing
        val px = pitch?.x?.toFloat() ?: (width * RepeatDefaults.GRID_PITCH.toFloat())
        val py = pitch?.y?.toFloat() ?: (height * RepeatDefaults.GRID_PITCH.toFloat())
        val cx = (cols - 1) / 2f
        val cy = (rows - 1) / 2f
        // Reveal order: distance from the centre, over the corner distance.
        val revealDist = sqrt(cx * cx + cy * cy).takeIf { it > 0f } ?: 1f
        data class Cell(val c: Int, val r: Int, val dist: Float)
        // Long arithmetic: columns × rows can overflow Int, and a huge grid must not size the list.
        val cells = ArrayList<Cell>(minOf(cols.toLong() * rows.toLong(), RepeatDefaults.COPY_HARD_CAP.toLong()).toInt())
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val dc = c - cx
                val dr = r - cy
                if (dc == 0f && dr == 0f) continue
                cells += Cell(c, r, sqrt(dc * dc + dr * dr))
                if (cells.size >= RepeatDefaults.COPY_HARD_CAP) break
            }
            if (cells.size >= RepeatDefaults.COPY_HARD_CAP) break
        }
        // Farthest first, then reading order, so the order never depends on sort stability.
        cells.sortWith(compareByDescending<Cell> { it.dist }.thenBy { it.r }.thenBy { it.c })
        // Ramps run over the copies actually drawn: `from` on the nearest, `to` on the farthest. The
        // centre cell (the original) is never a copy, so the ramp must not start at distance 0.
        val nearest = cells.minOfOrNull { it.dist } ?: 0f
        val farthest = cells.maxOfOrNull { it.dist } ?: 0f
        val span = farthest - nearest
        return cells.map { cell ->
            val t = if (span > 1e-6f) ((cell.dist - nearest) / span).coerceIn(0f, 1f) else 0f
            val base = baseCopy(spec, (cell.c - cx) * px, (cell.r - cy) * py, t)
            val reveal = (cell.dist / revealDist).coerceIn(0f, 1f)
            // Ripple: distance from the centre. Wave: the column index, so it travels left to right.
            val waveDistance = if (motion?.radial == false) cell.c.toFloat() else cell.dist
            animate(base, spec, motion, reveal, waveDistance, height)
        }
    }

    private fun baseCopy(spec: RepeatSpec, dx: Float, dy: Float, t: Float): RepeatCopy = RepeatCopy(
        dx = dx,
        dy = dy,
        scale = ramp(spec.scale, t, 1.0).toFloat(),
        rotationDeg = ramp(spec.rotation, t, 0.0).toFloat(),
        alpha = ramp(spec.opacity, t, 1.0).toFloat().coerceIn(0f, 1f),
        colorT = if (spec.colors != null) t else Float.NaN,
    )

    private fun ramp(ramp: RepeatRamp?, t: Float, rest: Double): Double {
        if (ramp == null) return rest
        val a = ramp.from ?: rest
        val b = ramp.to ?: rest
        return a + (b - a) * t
    }

    /**
     * Applies [motion] to [base]: [t] is the copy's reveal order (`0..1`; on a grid, its distance from
     * the centre over the corner distance), [waveDistance] its distance in copy steps or cells (wave
     * delay). Neither is the ramp position, which [baseCopy] has already applied.
     */
    private fun animate(
        base: RepeatCopy,
        spec: RepeatSpec,
        motion: RepeatMotion?,
        t: Float,
        waveDistance: Float,
        height: Float,
    ): RepeatCopy {
        if (motion == null) return base
        var alpha = base.alpha * motion.copiesAlpha.coerceIn(0f, 1f)
        var scale = base.scale
        var rotation = base.rotationDeg
        var dy = base.dy
        if (motion.reveal < 1f) {
            val spread = motion.revealSpread.coerceIn(0f, 1f)
            val start = t * spread
            val local = if (spread >= 1f) {
                if (motion.reveal >= start) 1f else 0f
            } else {
                ((motion.reveal - start) / (1f - spread)).coerceIn(0f, 1f)
            }
            val eased = 1f - (1f - local) * (1f - local) * (1f - local)
            alpha *= smoothstep(local)
            scale *= 0.6f + 0.4f * eased
            dy += (1f - eased) * 0.35f * height / 1.2f
        }
        val wave = motion.wave
        if (wave != 0f) {
            val phasePerCopy = spec.phase?.toFloat() ?: motion.phasePerCopy
            val cycle = motion.wavePhase - phasePerCopy * waveDistance
            val s = sin((cycle - floor(cycle)) * 2f * PI.toFloat()) * wave
            dy -= motion.liftEm * s * height / 1.2f
            scale *= 1f + motion.swell * s
            rotation += motion.tiltDeg * s
            alpha *= 1f - motion.dim.coerceIn(0f, 1f) * 0.5f * (abs(wave) - s)
        }
        return base.copy(dy = dy, scale = scale, rotationDeg = rotation, alpha = alpha.coerceIn(0f, 1f))
    }

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/** True when the node's `repeat` hides the original, so its own frame shows nothing but copies around it. */
val NodeSpec.hidesRepeatOriginal: Boolean
    get() = repeat?.original == false
