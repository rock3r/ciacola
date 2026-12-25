package dev.sebastiano.ciacola.text.v2

/** What a rendered frame's ink looks like: how much it leans ([slant]) and how much there is ([sum]). */
internal class TextInk(val slant: Double, val sum: Long) {

    companion object {
        private const val ROW_INK = 32

        /**
         * The slant is how far the ink centre moves right per pixel up, from the bottom quarter of
         * the ink rows to the top quarter. Upright "l" stems give about 0, a -1/4 skew about 0.25.
         * Only the ink from [left] to the right edge counts.
         */
        fun of(rgba: ByteArray, w: Int, h: Int, left: Int = 0): TextInk {
            fun alpha(x: Int, y: Int) = rgba[(y * w + x) * 4 + 3].toInt() and 0xFF
            var top = -1
            var bottom = -1
            var sum = 0L
            for (y in 0 until h) {
                var rowHasInk = false
                for (x in left until w) {
                    val a = alpha(x, y)
                    sum += a
                    if (a >= ROW_INK) rowHasInk = true
                }
                if (rowHasInk) {
                    if (top < 0) top = y
                    bottom = y
                }
            }
            check(top >= 0) { "No ink right of x = $left" }
            val band = ((bottom - top + 1) / 4).coerceAtLeast(1)

            fun centre(y0: Int, y1: Int): Pair<Double, Double> {
                var sx = 0.0
                var sy = 0.0
                var total = 0.0
                for (y in y0..y1) {
                    for (x in left until w) {
                        val a = alpha(x, y).toDouble()
                        sx += a * x
                        sy += a * y
                        total += a
                    }
                }
                return sx / total to sy / total
            }
            val (topX, topY) = centre(top, top + band - 1)
            val (bottomX, bottomY) = centre(bottom - band + 1, bottom)
            return TextInk(slant = (topX - bottomX) / (bottomY - topY), sum = sum)
        }
    }
}
