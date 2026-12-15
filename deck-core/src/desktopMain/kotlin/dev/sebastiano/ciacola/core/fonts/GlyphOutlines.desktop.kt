package dev.sebastiano.ciacola.core.fonts

/**
 * A big-endian reader that never throws. Every read outside the byte array returns 0, so a
 * malformed offset can produce a wrong value but never a crash. Callers still check [has] before
 * they trust a structure.
 */
internal class SafeFontReader(private val bytes: ByteArray) {
    val size: Long get() = bytes.size.toLong()

    fun has(pos: Long, length: Long): Boolean = pos >= 0L && length >= 0L && pos + length <= bytes.size.toLong()

    fun u8(pos: Long): Int = if (pos >= 0L && pos < bytes.size.toLong()) bytes[pos.toInt()].toInt() and 0xFF else 0

    fun i8(pos: Long): Int = u8(pos).toByte().toInt()

    fun u16(pos: Long): Int = (u8(pos) shl 8) or u8(pos + 1L)

    fun i16(pos: Long): Int = u16(pos).toShort().toInt()

    fun u32(pos: Long): Long = (u16(pos).toLong() shl 16) or u16(pos + 2L).toLong()

    fun fixed1616(pos: Long): Float = u32(pos).toInt() / 65536f

    fun f2dot14(pos: Long): Float = i16(pos) / 16384f

    fun tag(pos: Long): String = String(CharArray(4) { k -> u8(pos + k).toChar() })

    fun string(pos: Long, length: Int, utf16: Boolean): String? {
        if (!has(pos, length.toLong())) return null
        val start = pos.toInt()
        return if (utf16) {
            val chars = CharArray(length / 2) { i -> ((u8(pos + 2L * i) shl 8) or u8(pos + 2L * i + 1L)).toChar() }
            String(chars)
        } else {
            // Macintosh Roman agrees with ASCII for the characters that font names use.
            String(CharArray(length) { i -> (bytes[start + i].toInt() and 0xFF).toChar() })
        }
    }
}

/** A byte range of one SFNT table. */
internal data class FontTableRange(val offset: Long, val length: Long) {
    val end: Long get() = offset + length
}

/** One point of a TrueType contour, after component transforms. */
internal data class OutlinePoint(val x: Float, val y: Float, val onCurve: Boolean)

/** A flattened point. */
internal data class FlatPoint(val x: Float, val y: Float)

/** The bounding box stored in a glyph header. */
internal data class GlyphBox(val xMin: Int, val yMin: Int, val xMax: Int, val yMax: Int) {
    val width: Int get() = xMax - xMin
    val height: Int get() = yMax - yMin
}

/**
 * Reads TrueType `glyf` outlines through `loca`. Every offset is checked against the table
 * bounds. Composite glyphs are resolved up to [MAX_DEPTH] levels and [MAX_COMPONENTS] components.
 */
internal class GlyfOutlineReader(
    private val reader: SafeFontReader,
    private val loca: FontTableRange,
    private val glyf: FontTableRange,
    private val longLoca: Boolean,
    private val numGlyphs: Int,
) {
    /** The byte range of glyph [glyphId], an empty range for a blank glyph, or `null` when invalid. */
    fun glyphRange(glyphId: Int): FontTableRange? {
        if (glyphId < 0 || glyphId >= numGlyphs) return null
        val entrySize = if (longLoca) 4L else 2L
        val entryPos = loca.offset + glyphId.toLong() * entrySize
        if (entryPos + 2L * entrySize > loca.end) return null
        val start: Long
        val end: Long
        if (longLoca) {
            start = reader.u32(entryPos)
            end = reader.u32(entryPos + 4L)
        } else {
            start = reader.u16(entryPos) * 2L
            end = reader.u16(entryPos + 2L) * 2L
        }
        if (start > end || end > glyf.length) return null
        return FontTableRange(glyf.offset + start, end - start)
    }

    fun box(glyphId: Int): GlyphBox? {
        val range = glyphRange(glyphId) ?: return null
        if (range.length < 10L) return null
        val box = GlyphBox(
            xMin = reader.i16(range.offset + 2L),
            yMin = reader.i16(range.offset + 4L),
            xMax = reader.i16(range.offset + 6L),
            yMax = reader.i16(range.offset + 8L),
        )
        return if (box.xMin <= box.xMax && box.yMin <= box.yMax) box else null
    }

    /** The contours of [glyphId] flattened into closed polygons, or `null` when they cannot be read. */
    fun polygons(glyphId: Int): List<List<FlatPoint>>? {
        val contours = ArrayList<List<OutlinePoint>>()
        val budget = intArrayOf(MAX_COMPONENTS)
        if (!collectContours(glyphId, IDENTITY, 0, contours, budget)) return null
        val polygons = contours.map(::flatten).filter { it.size >= 3 }
        return polygons.ifEmpty { null }
    }

    private fun collectContours(
        glyphId: Int,
        transform: FloatArray,
        depth: Int,
        out: MutableList<List<OutlinePoint>>,
        budget: IntArray,
    ): Boolean {
        if (depth > MAX_DEPTH) return false
        val range = glyphRange(glyphId) ?: return false
        if (range.length == 0L) return true
        if (range.length < 10L) return false
        val contourCount = reader.i16(range.offset)
        return if (contourCount >= 0) {
            val contours = readSimple(range, contourCount) ?: return false
            contours.mapTo(out) { contour -> contour.map { applyTransform(it, transform) } }
            true
        } else {
            readComposite(range, transform, depth, out, budget)
        }
    }

    private fun readSimple(range: FontTableRange, contourCount: Int): List<List<OutlinePoint>>? {
        if (contourCount == 0) return emptyList()
        val end = range.end
        var pos = range.offset + 10L
        if (pos + contourCount * 2L + 2L > end) return null
        val endPoints = IntArray(contourCount)
        var previous = -1
        for (i in 0 until contourCount) {
            val endPoint = reader.u16(pos)
            if (endPoint < previous) return null
            endPoints[i] = endPoint
            previous = endPoint
            pos += 2L
        }
        val pointCount = endPoints.last() + 1
        if (pointCount > MAX_POINTS) return null
        val instructionLength = reader.u16(pos)
        pos += 2L + instructionLength
        if (pos > end) return null

        val flags = IntArray(pointCount)
        var index = 0
        while (index < pointCount) {
            if (pos >= end) return null
            val flag = reader.u8(pos++)
            flags[index++] = flag
            if ((flag and REPEAT) != 0) {
                if (pos >= end) return null
                val repeat = reader.u8(pos++)
                for (r in 0 until repeat) {
                    if (index >= pointCount) break
                    flags[index++] = flag
                }
            }
        }

        val xs = IntArray(pointCount)
        var x = 0
        for (i in 0 until pointCount) {
            val flag = flags[i]
            x += when {
                (flag and X_SHORT) != 0 -> reader.u8(pos).also { pos += 1L }.let { if ((flag and X_SAME_OR_POSITIVE) != 0) it else -it }
                (flag and X_SAME_OR_POSITIVE) != 0 -> 0
                else -> reader.i16(pos).also { pos += 2L }
            }
            xs[i] = x
        }
        val ys = IntArray(pointCount)
        var y = 0
        for (i in 0 until pointCount) {
            val flag = flags[i]
            y += when {
                (flag and Y_SHORT) != 0 -> reader.u8(pos).also { pos += 1L }.let { if ((flag and Y_SAME_OR_POSITIVE) != 0) it else -it }
                (flag and Y_SAME_OR_POSITIVE) != 0 -> 0
                else -> reader.i16(pos).also { pos += 2L }
            }
            ys[i] = y
        }
        if (pos > end) return null

        val contours = ArrayList<List<OutlinePoint>>(contourCount)
        var start = 0
        for (endPoint in endPoints) {
            contours += (start..endPoint).map { OutlinePoint(xs[it].toFloat(), ys[it].toFloat(), (flags[it] and ON_CURVE) != 0) }
            start = endPoint + 1
        }
        return contours
    }

    private fun readComposite(
        range: FontTableRange,
        transform: FloatArray,
        depth: Int,
        out: MutableList<List<OutlinePoint>>,
        budget: IntArray,
    ): Boolean {
        val end = range.end
        var pos = range.offset + 10L
        while (true) {
            if (budget[0]-- <= 0) return false
            if (pos + 4L > end) return false
            val flags = reader.u16(pos)
            val component = reader.u16(pos + 2L)
            pos += 4L
            val dx: Int
            val dy: Int
            if ((flags and ARGS_ARE_WORDS) != 0) {
                if (pos + 4L > end) return false
                dx = reader.i16(pos)
                dy = reader.i16(pos + 2L)
                pos += 4L
            } else {
                if (pos + 2L > end) return false
                dx = reader.i8(pos)
                dy = reader.i8(pos + 1L)
                pos += 2L
            }
            var a = 1f
            var b = 0f
            var c = 0f
            var d = 1f
            when {
                (flags and HAS_SCALE) != 0 -> {
                    if (pos + 2L > end) return false
                    a = reader.f2dot14(pos)
                    d = a
                    pos += 2L
                }
                (flags and HAS_XY_SCALE) != 0 -> {
                    if (pos + 4L > end) return false
                    a = reader.f2dot14(pos)
                    d = reader.f2dot14(pos + 2L)
                    pos += 4L
                }
                (flags and HAS_2X2) != 0 -> {
                    if (pos + 8L > end) return false
                    a = reader.f2dot14(pos)
                    b = reader.f2dot14(pos + 2L)
                    c = reader.f2dot14(pos + 4L)
                    d = reader.f2dot14(pos + 6L)
                    pos += 8L
                }
            }
            // Point-matched components (no x/y offsets) are rare in Latin letters; skip them.
            if ((flags and ARGS_ARE_XY) != 0) {
                val local = floatArrayOf(a, b, c, d, dx.toFloat(), dy.toFloat())
                if (!collectContours(component, compose(transform, local), depth + 1, out, budget)) return false
            }
            if ((flags and MORE_COMPONENTS) == 0) return true
        }
    }

    private companion object {
        const val MAX_POINTS = 20_000
        const val MAX_DEPTH = 6
        const val MAX_COMPONENTS = 64
        const val CURVE_STEPS = 8

        const val ON_CURVE = 0x01
        const val X_SHORT = 0x02
        const val Y_SHORT = 0x04
        const val REPEAT = 0x08
        const val X_SAME_OR_POSITIVE = 0x10
        const val Y_SAME_OR_POSITIVE = 0x20

        const val ARGS_ARE_WORDS = 0x0001
        const val ARGS_ARE_XY = 0x0002
        const val HAS_SCALE = 0x0008
        const val MORE_COMPONENTS = 0x0020
        const val HAS_XY_SCALE = 0x0040
        const val HAS_2X2 = 0x0080

        /** Affine transform as `[a, b, c, d, e, f]`: `x' = a*x + c*y + e`, `y' = b*x + d*y + f`. */
        val IDENTITY = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)

        fun applyTransform(p: OutlinePoint, t: FloatArray): OutlinePoint =
            OutlinePoint(t[0] * p.x + t[2] * p.y + t[4], t[1] * p.x + t[3] * p.y + t[5], p.onCurve)

        /** Returns `outer ∘ inner`: apply [inner] first, then [outer]. */
        fun compose(outer: FloatArray, inner: FloatArray): FloatArray = floatArrayOf(
            outer[0] * inner[0] + outer[2] * inner[1],
            outer[1] * inner[0] + outer[3] * inner[1],
            outer[0] * inner[2] + outer[2] * inner[3],
            outer[1] * inner[2] + outer[3] * inner[3],
            outer[0] * inner[4] + outer[2] * inner[5] + outer[4],
            outer[1] * inner[4] + outer[3] * inner[5] + outer[5],
        )

        /** Flattens a quadratic TrueType contour into a closed polygon. */
        fun flatten(contour: List<OutlinePoint>): List<FlatPoint> {
            if (contour.size < 2) return emptyList()
            val n = contour.size
            val firstOn = contour.indexOfFirst { it.onCurve }
            val start: OutlinePoint
            val sequence: List<OutlinePoint>
            if (firstOn >= 0) {
                start = contour[firstOn]
                sequence = (1..n).map { contour[(firstOn + it) % n] }
            } else {
                start = midpoint(contour[n - 1], contour[0])
                sequence = contour + start
            }
            val out = ArrayList<FlatPoint>(n * 2)
            out += FlatPoint(start.x, start.y)
            var current = start
            var control: OutlinePoint? = null
            for (point in sequence) {
                val pendingControl = control
                if (point.onCurve) {
                    if (pendingControl == null) out += FlatPoint(point.x, point.y) else quadTo(out, current, pendingControl, point)
                    current = point
                    control = null
                } else {
                    if (pendingControl != null) {
                        val mid = midpoint(pendingControl, point)
                        quadTo(out, current, pendingControl, mid)
                        current = mid
                    }
                    control = point
                }
            }
            return out
        }

        fun midpoint(a: OutlinePoint, b: OutlinePoint): OutlinePoint = OutlinePoint((a.x + b.x) / 2f, (a.y + b.y) / 2f, true)

        fun quadTo(out: MutableList<FlatPoint>, from: OutlinePoint, control: OutlinePoint, to: OutlinePoint) {
            for (step in 1..CURVE_STEPS) {
                val t = step / CURVE_STEPS.toFloat()
                val u = 1f - t
                out += FlatPoint(
                    u * u * from.x + 2f * u * t * control.x + t * t * to.x,
                    u * u * from.y + 2f * u * t * control.y + t * t * to.y,
                )
            }
        }
    }
}

/**
 * Returns the filled spans where a straight line crosses [polygons], using the non-zero winding
 * rule so that overlapping contours (common in variable fonts) count once.
 *
 * @param vertical `false` casts a horizontal line at `y = position` and returns x spans; `true`
 *   casts a vertical line at `x = position` and returns y spans.
 */
internal fun inkSpans(polygons: List<List<FlatPoint>>, position: Float, vertical: Boolean): List<ClosedFloatingPointRange<Float>> {
    val crossings = ArrayList<Pair<Float, Int>>()
    for (polygon in polygons) {
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val aAlong = if (vertical) a.x else a.y
            val bAlong = if (vertical) b.x else b.y
            val aAcross = if (vertical) a.y else a.x
            val bAcross = if (vertical) b.y else b.x
            val direction = when {
                aAlong <= position && position < bAlong -> 1
                bAlong <= position && position < aAlong -> -1
                else -> continue
            }
            val t = (position - aAlong) / (bAlong - aAlong)
            crossings += (aAcross + t * (bAcross - aAcross)) to direction
        }
    }
    crossings.sortBy { it.first }
    val spans = ArrayList<ClosedFloatingPointRange<Float>>()
    var winding = 0
    var spanStart = 0f
    for ((at, direction) in crossings) {
        val before = winding
        winding += direction
        if (before == 0 && winding != 0) spanStart = at
        if (before != 0 && winding == 0 && at > spanStart) spans += spanStart..at
    }
    return spans
}
