package dev.sebastiano.ciacola.core.fonts

/**
 * Computes [FontMetrics] for a `.ttf` or `.otf` file in pure Kotlin.
 *
 * It reads the `name`, `head`, `hhea`, `maxp`, `OS/2`, `post`, `fvar`, `cmap`, `hmtx`, `loca`, and
 * `glyf` tables. When a table field is missing (for example `sxHeight` in an `OS/2` table older
 * than version 2), it measures the value from glyph outlines instead. Fonts with CFF outlines have
 * no `glyf` table, so their outline-only values (contrast and serifs) stay `null`.
 *
 * The extractor never throws on malformed input. It checks every offset against the file and table
 * bounds, skips tables that lie outside the file, and returns partial metrics with notes in
 * [FontMetrics.problems]. It returns `null` only when the bytes are not an SFNT font at all.
 */
object FontMetricsExtractor {
    private const val SFNT_TRUETYPE = 0x00010000L
    private const val SFNT_CFF = 0x4F54544FL
    private const val SFNT_APPLE = 0x74727565L
    private const val MAX_TABLES = 512

    private val LATIN_REQUIRED: List<Int> =
        (('A'..'Z') + ('a'..'z') + ('0'..'9') + ".,:;!?'\"()-&".toList()).map { it.code }

    private val SCRIPT_NAME_WORDS = setOf("script", "hand", "handwriting", "brush", "marker", "pen", "calligraphy")
    private val SYMBOL_NAME_WORDS = setOf("emoji", "symbol", "symbols", "icons", "dingbats", "ornaments")

    /** Returns the metrics of [bytes], or `null` when the bytes are not an SFNT font. */
    fun extract(bytes: ByteArray): FontMetrics? {
        val reader = SafeFontReader(bytes)
        if (!reader.has(0L, 12L)) return null
        val version = reader.u32(0L)
        if (version != SFNT_TRUETYPE && version != SFNT_CFF && version != SFNT_APPLE) return null
        val numTables = reader.u16(4L)
        if (numTables == 0 || numTables > MAX_TABLES) return null

        val problems = ArrayList<String>()
        val tables = HashMap<String, FontTableRange>()
        for (i in 0 until numTables) {
            val record = 12L + i * 16L
            if (!reader.has(record, 16L)) {
                problems += "Table directory is truncated after $i of $numTables records."
                break
            }
            val tag = reader.tag(record)
            val range = FontTableRange(reader.u32(record + 8L), reader.u32(record + 12L))
            if (!reader.has(range.offset, range.length)) {
                problems += "Table '$tag' lies outside the file and was skipped."
                continue
            }
            tables.putIfAbsent(tag, range)
        }
        if (tables.isEmpty()) return null
        return MetricsReader(reader, tables, problems).read()
    }

    private class MetricsReader(
        private val reader: SafeFontReader,
        private val tables: Map<String, FontTableRange>,
        private val problems: MutableList<String>,
    ) {
        private val measured = LinkedHashSet<String>()

        private fun table(tag: String, minLength: Long): FontTableRange? {
            val range = tables[tag] ?: return null
            if (range.length < minLength) {
                problems += "Table '$tag' is too short (${range.length} bytes)."
                return null
            }
            return range
        }

        private val head = table("head", 54L)
        private val unitsPerEm: Int? = head?.let { reader.u16(it.offset + 18L) }?.takeIf { it in 16..16384 }
        private val longLoca: Boolean? = head?.let { reader.i16(it.offset + 50L) }?.let {
            when (it) {
                0 -> false
                1 -> true
                else -> null
            }
        }
        private val numGlyphs: Int = table("maxp", 6L)?.let { reader.u16(it.offset + 4L) } ?: 0
        private val numberOfHMetrics: Int = table("hhea", 36L)?.let { reader.u16(it.offset + 34L) } ?: 0
        private val hmtx = tables["hmtx"]
        private val os2 = table("OS/2", 6L)
        private val cmap = CmapLookup.open(reader, tables["cmap"])
        private val outlines: GlyfOutlineReader? = run {
            val loca = tables["loca"]
            val glyf = tables["glyf"]
            if (loca != null && glyf != null && longLoca != null && numGlyphs > 0) {
                GlyfOutlineReader(reader, loca, glyf, longLoca, numGlyphs)
            } else {
                null
            }
        }

        fun read(): FontMetrics {
            if (head == null) problems += "Missing or short 'head' table."
            if (cmap == null) problems += "No usable Unicode 'cmap' subtable."
            if (outlines == null && tables["CFF "] == null) problems += "No usable 'glyf' outlines."

            val names = readNames()
            val axes = readAxes()
            val weightClass = os2?.let { reader.u16(it.offset + 4L) }?.takeIf { it in 1..1000 }
            val fsSelection = os2?.takeIf { it.length >= 64L }?.let { reader.u16(it.offset + 62L) }
            val panose = os2?.takeIf { it.length >= 42L }?.let { range -> IntArray(10) { reader.u8(range.offset + 32L + it) } }

            val capHeight = os2Height(88L) ?: glyphTop('H')?.also { measured += "capHeight" }
            val xHeight = os2Height(86L) ?: glyphTop('x')?.also { measured += "xHeight" }
            val xHeightRatio = if (capHeight != null && xHeight != null && capHeight > 0) xHeight / capHeight.toFloat() else null
            val capWidthRatio = capHeight?.takeIf { it > 0 }?.let { cap ->
                val advances = ('A'..'Z').mapNotNull { advanceOf(it) }.filter { it > 0 }
                if (advances.isEmpty()) null else advances.average().toFloat() / cap
            }
            val contrast = measureContrast()?.also { measured += "contrastRatio" }
            val serif = measureSerifScore()?.also { measured += "serifScore" }
            val isMono = readIsMono()
            val hasLatin = cmap?.let { lookup -> LATIN_REQUIRED.all { lookup.glyphId(it) != 0 } }
            val family = names[16] ?: names[1]

            return FontMetrics(
                familyName = family,
                subfamilyName = names[17] ?: names[2],
                unitsPerEm = unitsPerEm,
                weightClass = weightClass,
                isItalic = fsSelection?.let { (it and 0x0001) != 0 },
                xHeightRatio = xHeightRatio,
                capWidthRatio = capWidthRatio,
                contrastRatio = contrast,
                serifScore = serif,
                isMono = isMono,
                subStyle = classify(listOfNotNull(names[16], names[1]), panose, isMono, serif, contrast),
                variationAxes = axes,
                hasLatinCoverage = hasLatin,
                measuredFromOutlines = measured,
                problems = problems.toList(),
            )
        }

        /** Reads `sxHeight` (86) or `sCapHeight` (88) from an `OS/2` table of version 2 or later. */
        private fun os2Height(fieldOffset: Long): Int? {
            val range = os2 ?: return null
            if (range.length < 90L || reader.u16(range.offset) < 2) return null
            return reader.i16(range.offset + fieldOffset).takeIf { it > 0 }
        }

        private fun glyphOf(char: Char): Int? = cmap?.glyphId(char.code)?.takeIf { it != 0 }

        private fun glyphTop(char: Char): Int? = glyphOf(char)?.let { outlines?.box(it) }?.yMax?.takeIf { it > 0 }

        private fun advanceOf(char: Char): Int? {
            val glyphId = glyphOf(char) ?: return null
            val range = hmtx ?: return null
            if (numberOfHMetrics <= 0 || glyphId >= numGlyphs.coerceAtLeast(numberOfHMetrics)) return null
            val pos = range.offset + minOf(glyphId, numberOfHMetrics - 1) * 4L
            if (pos + 2L > range.end) return null
            return reader.u16(pos)
        }

        private fun readIsMono(): Boolean? {
            val declared = table("post", 16L)?.let { reader.u32(it.offset + 12L) != 0L }
            val advances = ('!'..'~').mapNotNull { advanceOf(it) }.filter { it > 0 }
            val measuredMono = if (advances.size >= 40) advances.distinct().size == 1 else null
            return when {
                declared == true -> true
                measuredMono != null -> measuredMono
                else -> declared
            }
        }

        /** Stroke contrast of `o` (or `O`): horizontal thickness of the sides against the top and bottom. */
        private fun measureContrast(): Float? {
            for (char in listOf('o', 'O')) {
                val glyphId = glyphOf(char) ?: continue
                val reader = outlines ?: return null
                val box = reader.box(glyphId) ?: continue
                val polygons = reader.polygons(glyphId) ?: continue
                val sides = inkSpans(polygons, (box.yMin + box.yMax) / 2f, vertical = false)
                val caps = inkSpans(polygons, (box.xMin + box.xMax) / 2f, vertical = true)
                if (sides.size != 2 || caps.size != 2) continue
                val sideStroke = sides.map { it.endInclusive - it.start }.average().toFloat()
                val capStroke = caps.map { it.endInclusive - it.start }.average().toFloat()
                val thick = maxOf(sideStroke, capStroke)
                val thin = minOf(sideStroke, capStroke)
                if (thick <= 0f) continue
                return (1f - thin / thick).coerceIn(0f, 1f)
            }
            return null
        }

        /**
         * Compares the stem width just above the baseline with the stem width in the lower part of
         * `H` and `n`. Serifs make the stems much wider at the baseline.
         */
        private fun measureSerifScore(): Float? {
            val outlineReader = outlines ?: return null
            val ratios = ArrayList<Float>()
            for ((char, stemHeight) in listOf('H' to 0.25f, 'n' to 0.3f)) {
                val glyphId = glyphOf(char) ?: continue
                val box = outlineReader.box(glyphId) ?: continue
                if (box.height <= 0) continue
                val polygons = outlineReader.polygons(glyphId) ?: continue
                val stems = inkSpans(polygons, box.yMin + box.height * stemHeight, vertical = false)
                val feet = inkSpans(polygons, box.yMin + box.height * 0.02f, vertical = false)
                if (stems.size != 2 || feet.isEmpty()) continue
                val stem = stems.map { it.endInclusive - it.start }.average().toFloat()
                // Two feet can merge into one span; compare total ink per stem.
                val foot = feet.sumOf { (it.endInclusive - it.start).toDouble() }.toFloat() / 2f
                if (stem > 0f) ratios += foot / stem
            }
            if (ratios.isEmpty()) return null
            return ((ratios.average().toFloat() - 1.05f) / 0.8f).coerceIn(0f, 1f)
        }

        private fun classify(
            familyNames: List<String>,
            panose: IntArray?,
            isMono: Boolean?,
            serif: Float?,
            contrast: Float?,
        ): FontSubStyle? {
            val words = familyNames.flatMap { it.lowercase().split(' ', '-', '_') }.toSet()
            val familyKind = panose?.get(0) ?: 0
            val serifStyle = panose?.get(1) ?: 0
            return when {
                familyKind == 5 || words.any { it in SYMBOL_NAME_WORDS } -> FontSubStyle.Symbol
                familyKind == 3 || words.any { it in SCRIPT_NAME_WORDS } -> FontSubStyle.Script
                familyKind == 4 -> FontSubStyle.Decorative
                isMono == true -> FontSubStyle.Mono
                serif != null -> when {
                    serif < 0.3f -> FontSubStyle.Sans
                    (contrast ?: 0f) < 0.3f -> FontSubStyle.Slab
                    else -> FontSubStyle.Serif
                }
                familyKind == 2 && serifStyle in 11..15 -> FontSubStyle.Sans
                familyKind == 2 && serifStyle == 6 -> FontSubStyle.Slab
                familyKind == 2 && serifStyle in 2..10 -> FontSubStyle.Serif
                else -> null
            }
        }

        private fun readNames(): Map<Int, String> {
            val range = table("name", 6L) ?: return emptyMap()
            val wanted = setOf(1, 2, 16, 17)
            val count = reader.u16(range.offset + 2L)
            val storage = range.offset + reader.u16(range.offset + 4L)
            val best = HashMap<Int, Pair<Int, String>>()
            for (i in 0 until count) {
                val record = range.offset + 6L + i * 12L
                if (record + 12L > range.end) {
                    problems += "Table 'name' is truncated."
                    break
                }
                val nameId = reader.u16(record + 6L)
                if (nameId !in wanted) continue
                val platform = reader.u16(record)
                val encoding = reader.u16(record + 2L)
                val language = reader.u16(record + 4L)
                val rank = when {
                    platform == 3 && (encoding == 1 || encoding == 10) && language == 0x0409 -> 0
                    platform == 0 -> 1
                    platform == 3 && (encoding == 1 || encoding == 10) -> 2
                    platform == 1 && encoding == 0 && language == 0 -> 3
                    else -> continue
                }
                if ((best[nameId]?.first ?: Int.MAX_VALUE) <= rank) continue
                val length = reader.u16(record + 8L)
                val start = storage + reader.u16(record + 10L)
                if (start < range.offset || start + length > range.end) continue
                val value = reader.string(start, length, utf16 = platform != 1)?.trim()
                if (!value.isNullOrEmpty()) best[nameId] = rank to value
            }
            return best.mapValues { it.value.second }
        }

        private fun readAxes(): List<VariationAxisRange> {
            val range = table("fvar", 16L) ?: return emptyList()
            val base = range.offset
            if (reader.u16(base) != 1) {
                problems += "Unsupported 'fvar' version."
                return emptyList()
            }
            val axesOffset = reader.u16(base + 4L).toLong()
            val axisCount = reader.u16(base + 8L)
            val axisSize = reader.u16(base + 10L).toLong()
            if (axisCount == 0) return emptyList()
            if (axisSize < 20L || axesOffset + axisCount * axisSize > range.length) {
                problems += "Table 'fvar' axis records are out of bounds."
                return emptyList()
            }
            return (0 until axisCount).mapNotNull { i ->
                val pos = base + axesOffset + i * axisSize
                val min = reader.fixed1616(pos + 4L)
                val default = reader.fixed1616(pos + 8L)
                val max = reader.fixed1616(pos + 12L)
                if (min > default || default > max) {
                    null
                } else {
                    VariationAxisRange(
                        tag = reader.tag(pos),
                        minValue = min,
                        defaultValue = default,
                        maxValue = max,
                        flags = reader.u16(pos + 16L),
                        nameId = reader.u16(pos + 18L),
                    )
                }
            }
        }
    }

    /** Looks up glyph IDs directly in a Unicode `cmap` subtable (format 4 or 12), with bounds checks. */
    private class CmapLookup(
        private val reader: SafeFontReader,
        private val format: Int,
        private val start: Long,
        private val end: Long,
    ) {
        fun glyphId(codePoint: Int): Int = if (format == 12) format12(codePoint) else format4(codePoint)

        private fun format4(codePoint: Int): Int {
            if (codePoint !in 0..0xFFFF || start + 14L > end) return 0
            val segX2 = reader.u16(start + 6L)
            if (segX2 < 2 || segX2 % 2 != 0) return 0
            val segCount = segX2 / 2
            val endCodes = start + 14L
            val startCodes = endCodes + segX2 + 2L
            val deltas = startCodes + segX2
            val rangeOffsets = deltas + segX2
            if (rangeOffsets + segX2 > end) return 0
            for (i in 0 until segCount) {
                if (reader.u16(endCodes + i * 2L) < codePoint) continue
                val first = reader.u16(startCodes + i * 2L)
                if (codePoint < first) return 0
                val delta = reader.i16(deltas + i * 2L)
                val rangeOffset = reader.u16(rangeOffsets + i * 2L)
                if (rangeOffset == 0) return (codePoint + delta) and 0xFFFF
                val address = rangeOffsets + i * 2L + rangeOffset + (codePoint - first) * 2L
                if (address + 2L > end) return 0
                val glyph = reader.u16(address)
                return if (glyph == 0) 0 else (glyph + delta) and 0xFFFF
            }
            return 0
        }

        private fun format12(codePoint: Int): Int {
            val groups = reader.u32(start + 12L)
            if (16L + groups * 12L > end - start) return 0
            for (i in 0L until groups) {
                val pos = start + 16L + i * 12L
                val first = reader.u32(pos)
                val last = reader.u32(pos + 4L)
                if (codePoint < first) return 0
                if (codePoint <= last) {
                    val glyph = reader.u32(pos + 8L) + (codePoint - first)
                    return if (glyph > 0xFFFFL) 0 else glyph.toInt()
                }
            }
            return 0
        }

        companion object {
            fun open(reader: SafeFontReader, table: FontTableRange?): CmapLookup? {
                if (table == null || table.length < 4L) return null
                val count = reader.u16(table.offset + 2L)
                var best: CmapLookup? = null
                var bestRank = Int.MAX_VALUE
                for (i in 0 until count) {
                    val record = table.offset + 4L + i * 8L
                    if (record + 8L > table.end) break
                    val platform = reader.u16(record)
                    val encoding = reader.u16(record + 2L)
                    val subStart = table.offset + reader.u32(record + 4L)
                    if (subStart + 8L > table.end) continue
                    val unicode = platform == 0 || (platform == 3 && (encoding == 1 || encoding == 10))
                    if (!unicode) continue
                    val format = reader.u16(subStart)
                    val (length, rank) = when (format) {
                        12 -> reader.u32(subStart + 4L) to 0
                        4 -> reader.u16(subStart + 2L).toLong() to 1
                        else -> continue
                    }
                    // Some fonts declare a format 4 length past the table end; clamp instead of failing.
                    val subEnd = minOf(subStart + length, table.end)
                    if (rank < bestRank && subEnd > subStart) {
                        best = CmapLookup(reader, format, subStart, subEnd)
                        bestRank = rank
                    }
                }
                return best
            }
        }
    }
}
