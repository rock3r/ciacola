package dev.sebastiano.ciacola.syntax.theme

import dev.sebastiano.ciacola.syntax.SyntaxTokenKind
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Guards the scheme importers against super-linear blow-ups, such as quadratic entity expansion or
 * string concatenation in a loop.
 *
 * Each case times an input of N entries and an input of 16N entries. Linear work makes the large
 * input about 16 times slower; quadratic work makes it about 256 times slower. The test fails above
 * [MAX_RATIO], which sits far from both, so machine load and timer noise cannot push a linear parser
 * over it, and a quadratic one cannot hide under it.
 *
 * To stay stable on busy CI runners, the test:
 * - warms the JIT up on inputs of other sizes, so neither measured size gets a head start;
 * - measures the CPU time of the test thread, so time spent waiting for a CPU core does not count;
 * - alternates the small and the large input in every round, so a slow period hits both sizes;
 * - compares the medians of many rounds, never a single minimum.
 *
 * It runs on the JVM only: the importers are common code, so their complexity is the same on every
 * target, while timings on Kotlin/JS under a busy CI runner are too noisy to compare (#382).
 */
class SyntaxSchemeImportersScalingTest {
    @Test
    fun parsersScaleLinearlyOnLargeInputs() {
        // Initialize the bundled schemes before any timing.
        assertTrue(SyntaxColorSchemes.intelliJ.isNotEmpty())
        assertTrue(SyntaxColorSchemes.gitHub.isNotEmpty())

        val cases = listOf(
            ScalingCase(name = "XML options", smallCount = 1_000, build = ::buildXml) { _, input ->
                assertNotNull(SyntaxSchemeImporters.importIntelliJXml(input))
            },
            ScalingCase(name = "JSONC token colors", smallCount = 1_000, build = ::buildJsonc) { _, input ->
                assertEquals(
                    "#FF7B72",
                    SyntaxSchemeImporters.importVsCodeJson(input).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb(),
                )
            },
            ScalingCase(name = "XML entities", smallCount = 4_000, build = ::buildEntities) { count, input ->
                assertEquals(count, SyntaxSchemeImporters.importIntelliJXml(input).name.length)
            },
            ScalingCase(name = "DOCTYPE comments", smallCount = 8_000, build = ::buildDoctypeComments) { _, input ->
                assertEquals(
                    "#CC7832",
                    SyntaxSchemeImporters.importIntelliJXml(input).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb(),
                )
            },
        )

        val results = cases.map { measure(it) }
        val clock = if (threadCpuTime) "thread CPU time" else "wall-clock time"
        val summary = results.joinToString(separator = "; ", prefix = "$clock, medians of $SAMPLE_ROUNDS: ") { it.describe() }
        println("[importer-scaling] $summary")

        for (result in results) {
            assertTrue(
                result.largeMedianMs < LARGE_BUDGET_MS,
                "${result.name}: the 16N import median ${result.largeMedianMs.format()}ms exceeded " +
                    "${LARGE_BUDGET_MS}ms ($summary)",
            )
            assertTrue(
                result.largeMedianMs <= NOISE_FLOOR_MS || result.ratio <= MAX_RATIO,
                "${result.name}: scaling is super-linear. 16N is ${result.ratio.format()}x slower than N " +
                    "(linear is about 16x, the limit is ${MAX_RATIO}x) ($summary)",
            )
        }
    }

    private class ScalingCase(
        val name: String,
        val smallCount: Int,
        val build: (Int) -> String,
        val run: (count: Int, input: String) -> Unit,
    )

    private class ScalingResult(
        val name: String,
        val smallCount: Int,
        val smallMedianMs: Double,
        val largeMedianMs: Double,
    ) {
        val ratio: Double get() = largeMedianMs / smallMedianMs.coerceAtLeast(MIN_SMALL_MS)

        fun describe(): String =
            "$name N=$smallCount: ${smallMedianMs.format()}ms, 16N: ${largeMedianMs.format()}ms, ratio ${ratio.format()}x"
    }

    private fun measure(case: ScalingCase): ScalingResult {
        val smallCount = case.smallCount
        val largeCount = smallCount * SIZE_FACTOR
        val small = case.build(smallCount)
        val large = case.build(largeCount)

        // Warm up on inputs whose sizes differ from both measured sizes, so class loading and JIT
        // compilation finish before timing starts and do not favour one of the two sizes.
        val warmUpCounts = intArrayOf(smallCount * 2, smallCount * 6)
        val warmUpInputs = warmUpCounts.map(case.build)
        repeat(WARM_UP_ROUNDS) {
            for (i in warmUpCounts.indices) case.run(warmUpCounts[i], warmUpInputs[i])
        }

        val smallSamples = DoubleArray(SAMPLE_ROUNDS)
        val largeSamples = DoubleArray(SAMPLE_ROUNDS)
        repeat(SAMPLE_ROUNDS) { round ->
            // Alternate the order, so neither size always runs right after the other.
            if (round % 2 == 0) {
                smallSamples[round] = timeMs { case.run(smallCount, small) }
                largeSamples[round] = timeMs { case.run(largeCount, large) }
            } else {
                largeSamples[round] = timeMs { case.run(largeCount, large) }
                smallSamples[round] = timeMs { case.run(smallCount, small) }
            }
        }
        return ScalingResult(case.name, smallCount, smallSamples.median(), largeSamples.median())
    }

    private inline fun timeMs(block: () -> Unit): Double {
        val start = now()
        block()
        return (now() - start) / 1_000_000.0
    }

    /** CPU time of the current thread when the JVM supports it, otherwise wall-clock time. */
    private fun now(): Long =
        if (threadCpuTime) threadMxBean.currentThreadCpuTime else System.nanoTime()

    private fun DoubleArray.median(): Double {
        val sorted = sortedArray()
        return sorted[sorted.size / 2]
    }

    private companion object {
        const val SIZE_FACTOR = 16
        const val WARM_UP_ROUNDS = 10
        const val SAMPLE_ROUNDS = 21

        /** Linear work gives about 16x, quadratic work about 256x. */
        const val MAX_RATIO = 48.0

        /** A 16N median below this is too small to judge a ratio from, and too fast to matter. */
        const val NOISE_FLOOR_MS = 1.0

        /** Keeps the ratio finite when the small input finishes within the timer resolution. */
        const val MIN_SMALL_MS = 0.05

        const val LARGE_BUDGET_MS = 500.0

        val threadMxBean = ManagementFactory.getThreadMXBean()
        val threadCpuTime: Boolean = threadMxBean.isCurrentThreadCpuTimeSupported &&
            runCatching {
                if (!threadMxBean.isThreadCpuTimeEnabled) threadMxBean.isThreadCpuTimeEnabled = true
                threadMxBean.isThreadCpuTimeEnabled
            }.getOrDefault(false)

        fun Double.format(): String = "%.2f".format(this)

        fun buildXml(count: Int): String = buildString {
            append("<scheme name=\"Large\" parent_scheme=\"Darcula\"><attributes>")
            repeat(count) { i ->
                append("<option name=\"OPT_$i\"><value><option name=\"FOREGROUND\" value=\"abcdef\"/></value></option>")
            }
            append("</attributes></scheme>")
        }

        fun buildJsonc(count: Int): String = buildString {
            append("{\n\"name\":\"LargeVS\",\n\"type\":\"dark\",\n")
            append("\"colors\":{\"editor.background\":\"#000000\",\"editor.foreground\":\"#FFFFFF\"},\n")
            append("\"tokenColors\":[\n")
            repeat(count) { i ->
                append("/* comment $i */ {\"scope\":\"meta.custom.$i\",\"settings\":{\"foreground\":\"#abcdef\"}},\n")
            }
            append("{\"scope\":\"keyword\",\"settings\":{\"foreground\":\"#ff7b72\"}}\n]}")
        }

        fun buildEntities(count: Int): String =
            "<scheme name=\"" + "&amp;".repeat(count) + "\" parent_scheme=\"Darcula\"/>"

        fun buildDoctypeComments(count: Int): String = buildString {
            append("<!DOCTYPE scheme [")
            repeat(count) { i -> append("<!-- comment $i -->") }
            append("]><scheme name=\"ManyComments\" parent_scheme=\"Darcula\"/>")
        }
    }
}
