package dev.sebastiano.ciacola.sim

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Collision shape of a rigid body, in body-local units around the body's centre of mass. */
sealed interface BodyShape {
    /** Area of the shape, used with density for the body's mass. */
    val area: Float

    /** Second moment of area about the local origin (multiply by density for the moment of inertia). */
    val areaInertia: Float

    /** Radius of the smallest origin-centred circle that contains the shape (for bounding boxes). */
    val boundingRadius: Float

    class Circle(val radius: Float) : BodyShape {
        override val area: Float = (kotlin.math.PI * radius * radius).toFloat()
        override val areaInertia: Float = 0.5f * area * radius * radius
        override val boundingRadius: Float = radius
    }

    /**
     * A convex polygon (or a two-point segment, for chains and static edges). Vertices are reordered
     * so the shoelace area is positive, which makes `(edge.y, -edge.x)` the outward normal.
     */
    class Polygon(xs: FloatArray, ys: FloatArray) : BodyShape {
        val count: Int = xs.size
        val x: FloatArray
        val y: FloatArray
        val nx: FloatArray = FloatArray(count)
        val ny: FloatArray = FloatArray(count)
        override val area: Float
        override val areaInertia: Float
        override val boundingRadius: Float

        init {
            require(count >= 2) { "A polygon needs at least two vertices" }
            var signed = 0f
            for (i in 0 until count) {
                val j = (i + 1) % count
                signed += xs[i] * ys[j] - xs[j] * ys[i]
            }
            if (signed < 0f) {
                x = xs.reversedArray()
                y = ys.reversedArray()
            } else {
                x = xs.copyOf()
                y = ys.copyOf()
            }
            for (i in 0 until count) {
                val j = (i + 1) % count
                val ex = x[j] - x[i]
                val ey = y[j] - y[i]
                val len = sqrt(ex * ex + ey * ey).coerceAtLeast(1e-9f)
                nx[i] = ey / len
                ny[i] = -ex / len
            }
            area = abs(signed) * 0.5f
            var inertia = 0f
            for (i in 0 until count) {
                val j = (i + 1) % count
                val cross = abs(x[i] * y[j] - x[j] * y[i])
                inertia += cross * (x[i] * x[i] + x[i] * x[j] + x[j] * x[j] + y[i] * y[i] + y[i] * y[j] + y[j] * y[j])
            }
            areaInertia = inertia / 12f
            var r = 0f
            for (i in 0 until count) r = maxOf(r, sqrt(x[i] * x[i] + y[i] * y[i]))
            boundingRadius = r
        }

        companion object {
            /** An axis-aligned [w] × [h] box centred on the origin. */
            fun box(w: Float, h: Float): Polygon {
                val hw = w / 2f
                val hh = h / 2f
                return Polygon(floatArrayOf(-hw, hw, hw, -hw), floatArrayOf(-hh, -hh, hh, hh))
            }

            /** A segment from ([ax], [ay]) to ([bx], [by]). */
            fun segment(ax: Float, ay: Float, bx: Float, by: Float): Polygon = Polygon(floatArrayOf(ax, bx), floatArrayOf(ay, by))

            /**
             * Recentres [xs]/[ys] on their area centroid. Returns the centroid; the arrays are shifted in
             * place so the polygon's centre of mass sits at the local origin.
             */
            fun centreOnCentroid(xs: FloatArray, ys: FloatArray): Pair<Float, Float> {
                var a = 0f
                var cx = 0f
                var cy = 0f
                for (i in xs.indices) {
                    val j = (i + 1) % xs.size
                    val cross = xs[i] * ys[j] - xs[j] * ys[i]
                    a += cross
                    cx += (xs[i] + xs[j]) * cross
                    cy += (ys[i] + ys[j]) * cross
                }
                if (abs(a) < 1e-9f) {
                    cx = xs.average().toFloat()
                    cy = ys.average().toFloat()
                } else {
                    cx /= 3f * a
                    cy /= 3f * a
                }
                for (i in xs.indices) {
                    xs[i] -= cx
                    ys[i] -= cy
                }
                return cx to cy
            }
        }
    }
}

/** A rotation as cosine and sine, plus a translation: maps body-local points to world. */
internal class Xf {
    var x = 0f
    var y = 0f
    var c = 1f
    var s = 0f

    fun set(px: Float, py: Float, angle: Float) {
        x = px
        y = py
        c = cos(angle)
        s = sin(angle)
    }

    fun px(lx: Float, ly: Float): Float = x + c * lx - s * ly
    fun py(lx: Float, ly: Float): Float = y + s * lx + c * ly
    fun rx(lx: Float, ly: Float): Float = c * lx - s * ly
    fun ry(lx: Float, ly: Float): Float = s * lx + c * ly
}

/** Up to two contact points between two shapes, normal pointing from shape A to shape B. */
internal class Manifold {
    var count = 0
    var normalX = 0f
    var normalY = 0f
    val px = FloatArray(2)
    val py = FloatArray(2)
    val separation = FloatArray(2)

    /** Stable id of each point's features, for warm starting across steps. */
    val feature = IntArray(2)
}

/**
 * Narrow-phase collision between convex shapes (after Box2D's polygon and circle routines). Holds
 * scratch buffers, so each world owns one.
 */
internal class Collide {
    companion object {
        /** Contacts closer than this count, so resting bodies keep their contact points. */
        const val SPECULATIVE: Float = 2f

        /** How much better the second shape's face must be before it becomes the reference face. */
        const val FLIP_TOLERANCE: Float = 0.1f
    }

    fun shapes(a: BodyShape, xa: Xf, b: BodyShape, xb: Xf, m: Manifold): Boolean {
        m.count = 0
        return when (a) {
            is BodyShape.Circle -> when (b) {
                is BodyShape.Circle -> circles(a, xa, b, xb, m)
                is BodyShape.Polygon -> polygonCircle(b, xb, a, xa, m).also { if (it) flip(m) }
            }
            is BodyShape.Polygon -> when (b) {
                is BodyShape.Circle -> polygonCircle(a, xa, b, xb, m)
                is BodyShape.Polygon -> polygons(a, xa, b, xb, m)
            }
        }
    }

    private fun flip(m: Manifold) {
        m.normalX = -m.normalX
        m.normalY = -m.normalY
    }

    private fun circles(a: BodyShape.Circle, xa: Xf, b: BodyShape.Circle, xb: Xf, m: Manifold): Boolean {
        val dx = xb.x - xa.x
        val dy = xb.y - xa.y
        val d = sqrt(dx * dx + dy * dy)
        val sep = d - a.radius - b.radius
        if (sep > SPECULATIVE) return false
        if (d > 1e-6f) {
            m.normalX = dx / d
            m.normalY = dy / d
        } else {
            m.normalX = 0f
            m.normalY = 1f
        }
        m.count = 1
        // Midpoint between the two surfaces.
        m.px[0] = xa.x + m.normalX * (a.radius + sep / 2f)
        m.py[0] = xa.y + m.normalY * (a.radius + sep / 2f)
        m.separation[0] = sep
        m.feature[0] = 0
        return true
    }

    /** Polygon [a] against circle [b]; normal from the polygon to the circle. */
    private fun polygonCircle(a: BodyShape.Polygon, xa: Xf, b: BodyShape.Circle, xb: Xf, m: Manifold): Boolean {
        // Circle centre in polygon-local space.
        val dx = xb.x - xa.x
        val dy = xb.y - xa.y
        val cx = xa.c * dx + xa.s * dy
        val cy = -xa.s * dx + xa.c * dy
        var best = -Float.MAX_VALUE
        var edge = 0
        for (i in 0 until a.count) {
            val s = a.nx[i] * (cx - a.x[i]) + a.ny[i] * (cy - a.y[i])
            if (s > best) {
                best = s
                edge = i
            }
        }
        if (best - b.radius > SPECULATIVE) return false
        val i1 = edge
        val i2 = (edge + 1) % a.count
        val v1x = a.x[i1]
        val v1y = a.y[i1]
        val v2x = a.x[i2]
        val v2y = a.y[i2]
        var lnx: Float
        var lny: Float
        var sep: Float
        val u1 = (cx - v1x) * (v2x - v1x) + (cy - v1y) * (v2y - v1y)
        val u2 = (cx - v2x) * (v1x - v2x) + (cy - v2y) * (v1y - v2y)
        when {
            best < 1e-6f -> {
                lnx = a.nx[edge]; lny = a.ny[edge]; sep = best - b.radius
            }
            u1 <= 0f -> {
                val ex = cx - v1x
                val ey = cy - v1y
                val d = sqrt(ex * ex + ey * ey).coerceAtLeast(1e-9f)
                lnx = ex / d; lny = ey / d; sep = d - b.radius
            }
            u2 <= 0f -> {
                val ex = cx - v2x
                val ey = cy - v2y
                val d = sqrt(ex * ex + ey * ey).coerceAtLeast(1e-9f)
                lnx = ex / d; lny = ey / d; sep = d - b.radius
            }
            else -> {
                lnx = a.nx[edge]; lny = a.ny[edge]; sep = best - b.radius
            }
        }
        if (sep > SPECULATIVE) return false
        m.normalX = xa.rx(lnx, lny)
        m.normalY = xa.ry(lnx, lny)
        m.count = 1
        m.px[0] = xb.x - m.normalX * (b.radius + sep / 2f)
        m.py[0] = xb.y - m.normalY * (b.radius + sep / 2f)
        m.separation[0] = sep
        m.feature[0] = edge
        return true
    }

    private val sepEdge = IntArray(1)

    /** Largest separation of [b]'s vertices along [a]'s edge normals; the edge goes in [sepEdge]. */
    private fun maxSeparation(a: BodyShape.Polygon, xa: Xf, b: BodyShape.Polygon, xb: Xf): Float {
        var best = -Float.MAX_VALUE
        var bestEdge = 0
        for (i in 0 until a.count) {
            val nx = xa.rx(a.nx[i], a.ny[i])
            val ny = xa.ry(a.nx[i], a.ny[i])
            val vx = xa.px(a.x[i], a.y[i])
            val vy = xa.py(a.x[i], a.y[i])
            var min = Float.MAX_VALUE
            for (j in 0 until b.count) {
                val s = nx * (xb.px(b.x[j], b.y[j]) - vx) + ny * (xb.py(b.x[j], b.y[j]) - vy)
                if (s < min) min = s
            }
            if (min > best) {
                best = min
                bestEdge = i
            }
        }
        sepEdge[0] = bestEdge
        return best
    }

    private val clipX = FloatArray(2)
    private val clipY = FloatArray(2)

    private fun polygons(a: BodyShape.Polygon, xa: Xf, b: BodyShape.Polygon, xb: Xf, m: Manifold): Boolean {
        val sepA = maxSeparation(a, xa, b, xb)
        val edgeA = sepEdge[0]
        if (sepA > SPECULATIVE) return false
        val sepB = maxSeparation(b, xb, a, xa)
        val edgeB = sepEdge[0]
        if (sepB > SPECULATIVE) return false
        val flip = sepB > sepA + FLIP_TOLERANCE
        val ref = if (flip) b else a
        val xr = if (flip) xb else xa
        val inc = if (flip) a else b
        val xi = if (flip) xa else xb
        val refEdge = if (flip) edgeB else edgeA
        val r1 = refEdge
        val r2 = (refEdge + 1) % ref.count
        val nx = xr.rx(ref.nx[refEdge], ref.ny[refEdge])
        val ny = xr.ry(ref.nx[refEdge], ref.ny[refEdge])
        // Incident edge: the one on the other shape most opposed to the reference normal.
        var minDot = Float.MAX_VALUE
        var incEdge = 0
        for (i in 0 until inc.count) {
            val d = nx * xi.rx(inc.nx[i], inc.ny[i]) + ny * xi.ry(inc.nx[i], inc.ny[i])
            if (d < minDot) {
                minDot = d
                incEdge = i
            }
        }
        val i1 = incEdge
        val i2 = (incEdge + 1) % inc.count
        clipX[0] = xi.px(inc.x[i1], inc.y[i1]); clipY[0] = xi.py(inc.x[i1], inc.y[i1])
        clipX[1] = xi.px(inc.x[i2], inc.y[i2]); clipY[1] = xi.py(inc.x[i2], inc.y[i2])
        val v1x = xr.px(ref.x[r1], ref.y[r1])
        val v1y = xr.py(ref.x[r1], ref.y[r1])
        val v2x = xr.px(ref.x[r2], ref.y[r2])
        val v2y = xr.py(ref.x[r2], ref.y[r2])
        var tx = v2x - v1x
        var ty = v2y - v1y
        val tl = sqrt(tx * tx + ty * ty).coerceAtLeast(1e-9f)
        tx /= tl
        ty /= tl
        // Clip the incident edge to the reference edge's side planes.
        if (!clip(-tx, -ty, -(tx * v1x + ty * v1y))) return false
        if (!clip(tx, ty, tx * v2x + ty * v2y)) return false
        val front = nx * v1x + ny * v1y
        var n = 0
        for (k in 0 until 2) {
            val sep = nx * clipX[k] + ny * clipY[k] - front
            if (sep <= SPECULATIVE) {
                m.px[n] = clipX[k] - nx * sep / 2f
                m.py[n] = clipY[k] - ny * sep / 2f
                m.separation[n] = sep
                // The slot (which end of the incident edge) stays the same whether or not the
                // point was clipped, so warm starting survives tiny rotations.
                m.feature[n] = (refEdge shl 16) or (incEdge shl 2) or (k shl 1) or (if (flip) 1 else 0)
                n++
            }
        }
        if (n == 0) return false
        m.count = n
        m.normalX = if (flip) -nx else nx
        m.normalY = if (flip) -ny else ny
        return true
    }

    /** Keeps the part of the clip segment with `dot(n, p) <= offset`. */
    private fun clip(nx: Float, ny: Float, offset: Float): Boolean {
        val d0 = nx * clipX[0] + ny * clipY[0] - offset
        val d1 = nx * clipX[1] + ny * clipY[1] - offset
        if (d0 > 0f && d1 > 0f) return false
        if (d0 > 0f || d1 > 0f) {
            val t = d0 / (d0 - d1)
            val ix = clipX[0] + (clipX[1] - clipX[0]) * t
            val iy = clipY[0] + (clipY[1] - clipY[0]) * t
            if (d0 > 0f) {
                clipX[0] = ix; clipY[0] = iy
            } else {
                clipX[1] = ix; clipY[1] = iy
            }
        }
        return true
    }
}
