package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextPayload
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Measures a timeline re-plan after reloads from disk on a large synthetic deck: 80 slides, about
 * 200 beats, more than 400 build steps, and nodes with large JSON payloads (specimen parameters and
 * code). A reload decodes the file again, so every node is a new object with the same content.
 *
 * It reports, in `build/reports/timeline-replan-benchmark.txt`:
 * - the cost of the beat-resolution cache traffic of one reload, with the previous cache (a key that
 *   re-hashes the whole node on every lookup, and a remove-then-insert LRU) and with the current one;
 * - a full re-plan of the reloaded deck;
 * - a burst of 20 reloads that each change one slide.
 *
 * The budgets are loose: they catch a return of the multi-second re-plans, not small regressions.
 */
class TimelineReplanBenchmarkTest {

    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = false
        explicitNulls = false
    }

    private val longCode: String = (0 until 120).joinToString("\n") { line ->
        "    val value$line = compute(\"line $line\", listOf(${(0 until 6).joinToString { "$it" }})) // step $line"
    }

    private fun bigParams(slide: Int): Map<String, kotlinx.serialization.json.JsonElement> = mapOf(
        "series" to JsonArray(List(600) { JsonPrimitive((it * 37 + slide) % 1000 / 10.0) }),
        "config" to buildJsonObject {
            for (k in 0 until 80) {
                putJsonObject("entry$k") {
                    put("label", "Entry $k on slide $slide")
                    put("weight", k * 0.5)
                    putJsonArray("tags") { repeat(4) { add(JsonPrimitive("tag$it")) } }
                }
            }
        },
    )

    private fun syntheticDeck(): DeckDocument {
        val slides = (0 until SLIDES).map { s ->
            val beatCount = if (s % 2 == 0) 3 else 2
            val lastBeat = beatCount - 1
            val children = buildList {
                for (t in 0 until 3) {
                    add(
                        NodeSpec(
                            id = "s$s-text$t",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Point $t on slide $s, written out at some length")),
                            builds = listOf(
                                Build.Enter(beat = 1, effect = "dissolve", durationMs = 300 + t * 20),
                                Build.Change(
                                    beat = lastBeat,
                                    set = buildJsonObject {
                                        put("opacity", 0.6)
                                        putJsonObject("text") { put("value", "Point $t on slide $s, changed") }
                                    },
                                ),
                            ),
                        ),
                    )
                }
                add(
                    NodeSpec(
                        id = "s$s-specimen",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 400.0),
                        specimen = SpecimenPayload(ref = "bench.chart", params = bigParams(s)),
                        builds = listOf(
                            Build.Change(beat = 1, set = buildJsonObject { putJsonObject("specimen") { putJsonObject("params") { put("seed", s) } } }),
                        ),
                    ),
                )
                add(
                    NodeSpec(
                        id = "s$s-code",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 900.0, h = 500.0),
                        code = CodePayload(value = longCode, language = "kotlin"),
                        builds = listOf(
                            Build.Change(beat = lastBeat, set = buildJsonObject { putJsonObject("code") { putJsonArray("highlightLines") { add(JsonPrimitive(s % 120 + 1)) } } }),
                        ),
                    ),
                )
            }
            SlideSpec(
                id = "slide-$s",
                title = "Slide $s",
                beats = List(beatCount) { b -> BeatSpec(stagger = if (b > 0) Stagger(ms = 40, order = StaggerOrder.TopToBottom) else null) },
                nodes = listOf(
                    NodeSpec(
                        id = "s$s-column",
                        frame = FrameSpec(x = 80.0, y = 60.0, w = 1000.0, h = 900.0),
                        column = ContainerPayload(children = children, gap = 12.0),
                    ),
                ),
            )
        }
        return DeckDocument(
            id = "replan-benchmark",
            title = "Re-plan benchmark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = slides,
        )
    }

    private fun reload(text: String): DeckDocument = json.decodeFromString(DeckDocument.serializer(), text)

    private fun withSlideRetitled(doc: DeckDocument, index: Int, salt: Int): DeckDocument =
        doc.copy(slides = doc.slides.mapIndexed { i, slide -> if (i == index) slide.copy(title = "${slide.title} ($salt)") else slide })

    /** The previous cache: a key whose hash walks the whole value, and an LRU that removes and re-inserts. */
    private data class LegacyKey<T>(val value: T, val index: Int)

    private class LegacyLru<K : Any, V : Any>(private val maxEntries: Int) {
        private val entries = LinkedHashMap<K, V>(64)

        fun get(key: K): V? = synchronized(this) {
            val value = entries.remove(key) ?: return@synchronized null
            entries[key] = value
            value
        }

        fun put(key: K, value: V) = synchronized(this) {
            entries.remove(key)
            entries[key] = value
            while (entries.size > maxEntries) {
                entries.remove(entries.keys.iterator().next())
            }
        }
    }

    private class CurrentLru<K : Any, V : Any>(maxEntries: Int) {
        private val entries = object : java.util.LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
        }

        fun get(key: K): V? = synchronized(this) { entries[key] }

        fun put(key: K, value: V) {
            synchronized(this) { entries[key] = value }
        }
    }

    /** A key like `StructuralIntKey`: the value's hash is computed once, when the key is created. */
    private class MemoKey(val value: Any, val index: Int) {
        private val hash = 31 * value.hashCode() + index

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean =
            other is MemoKey && hash == other.hash && index == other.index && (value === other.value || value == other.value)
    }

    private fun resolvedPairs(doc: DeckDocument): List<Pair<NodeSpec, Int>> = buildList {
        for (slide in doc.slides) {
            fun visit(nodes: List<NodeSpec>) {
                for (n in nodes) {
                    for (beat in slide.beats.indices) add(n to beat)
                    visit(n.children)
                }
            }
            visit(slide.nodes)
        }
    }

    private fun cacheTrafficNanos(reloads: List<DeckDocument>, legacy: Boolean): Long {
        val t0 = System.nanoTime()
        if (legacy) {
            val cache = LegacyLru<LegacyKey<NodeSpec>, NodeSpec>(STRUCTURAL_ENTRIES)
            for (doc in reloads) for ((node, beat) in resolvedPairs(doc)) {
                val key = LegacyKey(node, beat)
                if (cache.get(key) == null) cache.put(key, node)
            }
        } else {
            val cache = CurrentLru<MemoKey, NodeSpec>(STRUCTURAL_ENTRIES)
            for (doc in reloads) for ((node, beat) in resolvedPairs(doc)) {
                val key = MemoKey(node, beat)
                if (cache.get(key) == null) cache.put(key, node)
            }
        }
        return System.nanoTime() - t0
    }

    private fun ms(nanos: Long): String = String.format(Locale.US, "%.1f ms", nanos / 1_000_000.0)

    @Test
    fun reloadsOfALargeDeckReplanQuickly() {
        val deck = syntheticDeck()
        val text = json.encodeToString(DeckDocument.serializer(), deck)
        val beats = deck.slides.sumOf { it.beats.size }
        var builds = 0
        fun countBuilds(nodes: List<NodeSpec>) {
            for (n in nodes) {
                builds += n.builds.size
                countBuilds(n.children)
            }
        }
        deck.slides.forEach { countBuilds(it.nodes) }
        assertTrue(beats in 180..220 && builds >= 400, "Synthetic deck has $beats beats and $builds builds")

        // 1. The cache traffic of resolving every node at every beat after a reload, best of 3.
        val trafficReloads = List(4) { reload(text) }
        cacheTrafficNanos(trafficReloads, legacy = true)
        cacheTrafficNanos(trafficReloads, legacy = false)
        val legacyNanos = (0 until 3).minOf { cacheTrafficNanos(trafficReloads, legacy = true) }
        val currentNanos = (0 until 3).minOf { cacheTrafficNanos(trafficReloads, legacy = false) }

        // 2. A full re-plan of a reloaded deck (a new planner, as after a theme change), median of 5.
        DocumentTimelinePlannerCache().buildSnapshot(reload(text))
        val fullReplans = List(5) {
            val doc = reload(text)
            val t0 = System.nanoTime()
            DocumentTimelinePlannerCache().buildSnapshot(doc)
            System.nanoTime() - t0
        }.sorted()
        val fullReplanMedian = fullReplans[fullReplans.size / 2]

        // 3. A burst of 20 reloads, each changing one slide, on a warm planner.
        val planner = DocumentTimelinePlannerCache()
        planner.buildSnapshot(reload(text))
        val burstTexts = List(20) { i -> json.encodeToString(DeckDocument.serializer(), withSlideRetitled(deck, (i * 7) % SLIDES, i)) }
        val burstDocs = burstTexts.map(::reload)
        var burstTotal = 0L
        var burstMax = 0L
        for (doc in burstDocs) {
            val t0 = System.nanoTime()
            planner.buildSnapshot(doc)
            val took = System.nanoTime() - t0
            burstTotal += took
            burstMax = maxOf(burstMax, took)
        }

        val report = """
            |Timeline re-plan benchmark: ${deck.slides.size} slides, $beats beats, $builds builds, ${text.length / 1024} KB of JSON
            |Beat-resolution cache traffic of 4 reloads: previous ${ms(legacyNanos)}, current ${ms(currentNanos)}
            |Full re-plan of a reloaded deck (median of 5): ${ms(fullReplanMedian)}
            |20 one-slide reloads on a warm planner: total ${ms(burstTotal)}, slowest ${ms(burstMax)}
            """.trimMargin()
        println(report)
        File("build/reports").apply { mkdirs() }.resolve("timeline-replan-benchmark.txt").writeText(report + "\n")

        assertTrue(currentNanos < legacyNanos, "The current cache must beat the previous one:\n$report")
        assertTrue(fullReplanMedian < 5_000_000_000L, "A full re-plan took too long:\n$report")
        assertTrue(burstTotal < 10_000_000_000L, "The reload burst took too long:\n$report")
    }

    private companion object {
        const val SLIDES = 80
        const val STRUCTURAL_ENTRIES = 512
    }
}
