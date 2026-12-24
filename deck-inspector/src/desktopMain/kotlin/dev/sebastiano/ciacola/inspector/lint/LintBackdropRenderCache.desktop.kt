package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import java.nio.IntBuffer

/** Default memory budget of the contrast backdrop render cache (see [LintBackdropRenderCache]). */
const val DEFAULT_LINT_RENDER_CACHE_BYTES: Long = 24L * 1024L * 1024L

/** Counters of a [DocumentDeckLintEngine]'s backdrop render cache, for benchmarks and tests. */
data class LintRenderCacheStats(
    val hits: Int,
    val misses: Int,
    val entries: Int,
    val bytes: Long,
)

/**
 * Keeps the result of each contrast backdrop render: its pixels and the glyph bounds of its text.
 *
 * The key is a SHA-256 digest of every input of a render: the masked one-slide document, the beat,
 * the render configuration (theme, asset and font folders) and the content fingerprints of the assets
 * that the slide uses. The cache holds no document, so the memory it charges is the memory it keeps.
 * Two renders with equal inputs draw the same pixels, so a hit returns exactly what a new render would
 * return. Two different inputs share a digest with a chance of about n²/2²⁵⁷ for n kept renders, which
 * is far below any hardware error rate, so a collision cannot change a finding in practice. Hits happen when one check renders the same state twice (two text nodes hidden
 * behind the same overlays), and on later checks: an edit that only recolors text, moves a slide, or
 * changes a neighbor slide changes the slide's lint result key, but not its masked backdrop.
 *
 * Pixels are stored run-length encoded, because most backdrops have large areas of one color. The
 * cache drops the least recently used entries when it holds more than [maxBytes].
 */
internal class LintBackdropRenderCache(private val maxBytes: Long) {

    class Entry(
        private val runs: IntArray,
        val width: Int,
        val height: Int,
        val glyphBoundsByNodeId: Map<String, Rect>,
        val runAreasByNodeId: Map<String, List<List<RunLineArea>>>,
    ) {
        /**
         * Pixel runs, glyph bounds (id characters, a Rect and map overhead), run areas (the same, with a
         * list for each run and an object for each area) and the entry, key and map node.
         */
        val bytes: Long = runs.size * 4L + 16L +
            glyphBoundsByNodeId.keys.sumOf { 2L * it.length + 40L + 32L + 48L } + 48L + 96L + 128L +
            runAreasByNodeId.entries.sumOf { (id, areas) ->
                2L * id.length + 40L + 48L + 48L + areas.sumOf { 56L + it.size * 48L }
            } + 48L

        /** Writes the pixels, as the renderer's bitmap held them, to [target] from its index 0. */
        fun decodeInto(target: IntBuffer) {
            var at = 0
            var i = 0
            while (i < runs.size) {
                val count = runs[i]
                if (count < 0) {
                    // A literal block: the next -count values are single pixels.
                    target.put(at, runs, i + 1, -count)
                    at -= count
                    i += 1 - count
                } else {
                    val value = runs[i + 1]
                    for (k in at until at + count) target.put(k, value)
                    at += count
                    i += 2
                }
            }
        }
    }

    private val entries = LinkedHashMap<RenderInputDigest, Entry>(64, 0.75f, true)
    private var storedBytes = 0L
    private var hits = 0
    private var misses = 0

    @Synchronized
    fun get(key: RenderInputDigest): Entry? {
        val entry = entries[key]
        if (entry != null) hits++ else misses++
        return entry
    }

    /** Stores [pixels] (one value per pixel, rows without padding, read from index 0). */
    @Synchronized
    fun put(
        key: RenderInputDigest,
        pixels: IntBuffer,
        width: Int,
        height: Int,
        glyphBoundsByNodeId: Map<String, Rect>,
        runAreasByNodeId: Map<String, List<List<RunLineArea>>> = emptyMap(),
    ) {
        val entry = Entry(encodeRuns(pixels, width * height), width, height, HashMap(glyphBoundsByNodeId), HashMap(runAreasByNodeId))
        if (entry.bytes > maxBytes) return
        entries.remove(key)?.let { storedBytes -= it.bytes }
        entries[key] = entry
        storedBytes += entry.bytes
        val oldest = entries.iterator()
        while (storedBytes > maxBytes && oldest.hasNext()) {
            storedBytes -= oldest.next().value.bytes
            oldest.remove()
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        storedBytes = 0L
    }

    @Synchronized
    fun stats(): LintRenderCacheStats = LintRenderCacheStats(hits, misses, entries.size, storedBytes)

    private fun encodeRuns(pixels: IntBuffer, pixelCount: Int): IntArray {
        // Runs of 3 or more equal pixels become (count, value). Other pixels go into literal blocks,
        // written as (-count, values...), so a backdrop without runs costs only a little more than raw.
        val out = IntArrayBuilder(pixelCount / 8 + 16)
        var literalStart = -1
        var i = 0
        while (i < pixelCount) {
            var end = i + 1
            val value = pixels[i]
            while (end < pixelCount && pixels[end] == value) end++
            if (end - i >= 3) {
                if (literalStart >= 0) {
                    out.literal(pixels, literalStart, i)
                    literalStart = -1
                }
                out.add(end - i)
                out.add(value)
            } else if (literalStart < 0) {
                literalStart = i
            }
            i = end
        }
        if (literalStart >= 0) out.literal(pixels, literalStart, pixelCount)
        return out.toArray()
    }

    private class IntArrayBuilder(capacity: Int) {
        private var data = IntArray(capacity)
        private var size = 0

        fun add(value: Int) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun literal(source: IntBuffer, from: Int, to: Int) {
            add(-(to - from))
            for (k in from until to) add(source[k])
        }

        fun toArray(): IntArray = data.copyOf(size)
    }
}
