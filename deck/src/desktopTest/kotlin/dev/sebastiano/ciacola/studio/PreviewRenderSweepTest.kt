package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.timeline.EffectPreviewRequest
import dev.sebastiano.ciacola.timeline.TransitionPreviewRequest
import dev.sebastiano.ciacola.timeline.allEffectPreviewRequests
import dev.sebastiano.ciacola.timeline.allTransitionPreviewRequests
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Renders the preview of EVERY effect in the standard registry and EVERY transition type, in the
 * dark and light Studio themes, at several points of its motion. Each preview must show something
 * (not only the background) and must change over its motion. Each transition must also look unlike
 * a Dissolve between the same sample slides, so a type that silently falls back to a dissolve
 * fails.
 *
 * Effects whose shader renders on the CPU in a test are much slower than the rest, so each of
 * them runs in a [HEAVY_SHARDS] test of its own with a longer time limit. The other effects split
 * into [LIGHT_PARTS] parts that keep the default limit.
 */
@OptIn(ExperimentalTestApi::class)
class PreviewRenderSweepTest {
    private val fontsDir = File("src/desktopMain/resources/fonts").takeIf { it.isDirectory }?.absolutePath
    // Off the quarter points, so a wave with whole cycles does not look still at every sample.
    private val fractions = listOf(0f, 0.2f, 0.45f, 0.7f, 1f)

    private sealed interface Subject {
        data class Effect(val request: EffectPreviewRequest) : Subject
        data class Transition(val request: TransitionPreviewRequest) : Subject
    }

    private class SweepResult(val failures: Map<String, String>, val frames: Map<String, List<BufferedImage>>)

    private fun ComposeUiTest.sweep(subjects: Map<String, (Float) -> Subject>, dark: Boolean): SweepResult {
        val renderer = StudioEffectPreviewRenderer().also { it.config = EffectPreviewDocuments.config(fontsDir) }
        var current: Subject? by mutableStateOf(null)
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(320.dp, 180.dp).testTag(TAG)) {
                    when (val subject = current) {
                        is Subject.Effect -> renderer.Preview(subject.request, playing = false, modifier = Modifier.size(320.dp, 180.dp))
                        is Subject.Transition -> renderer.TransitionPreview(subject.request, playing = false, modifier = Modifier.size(320.dp, 180.dp))
                        null -> Unit
                    }
                }
            }
        }
        val failures = linkedMapOf<String, String>()
        val allFrames = linkedMapOf<String, List<BufferedImage>>()
        for ((name, at) in subjects) {
            val t0 = System.nanoTime()
            val frames = fractions.map { fraction ->
                current = at(fraction)
                waitForIdle()
                // One frame draws the still preview. Four more frames draw the same pixels (checked for every
                // subject), and each costs a full CPU render of the effect's shader in a test.
                mainClock.advanceTimeByFrame()
                waitForIdle()
                onNodeWithTag(TAG).captureToImage().toAwtImage()
            }
            allFrames[name] = frames
            println("  $name rendered in ${(System.nanoTime() - t0) / 1_000_000} ms")
            val drawn = frames.map(::drawnShare)
            val distinct = frames.map(::signature).toSet().size
            when {
                drawn.all { it < MIN_DRAWN } -> failures[name] = "blank at every point (drawn ${drawn.map { "%.3f".format(it) }})"
                distinct < 2 -> failures[name] = "does not change over its motion"
            }
        }
        current = null
        return SweepResult(failures, allFrames)
    }

    private val effects: Map<String, (Float) -> Subject> = allEffectPreviewRequests().mapValues { (_, request) ->
        { f: Float -> Subject.Effect(request.copy(stillFraction = f)) }
    }
    private val transitions: Map<String, (Float) -> Subject> = allTransitionPreviewRequests().mapValues { (_, request) ->
        { f: Float -> Subject.Transition(request.copy(stillFraction = f)) }
    }

    /** Every [LIGHT_PARTS]th effect from [part] on, leaving out the effects in [HEAVY_SHARDS]. */
    private fun lightPart(part: Int): Map<String, (Float) -> Subject> {
        val heavy = HEAVY_SHARDS.flatten().toSet()
        return effects.keys.filter { it !in heavy }.sorted().filterIndexed { i, _ -> i % LIGHT_PARTS == part }.associateWith { effects.getValue(it) }
    }

    /** The effects of heavy shard [shard]. A renamed or removed effect fails here instead of losing its check. */
    private fun heavyShard(shard: Int): Map<String, (Float) -> Subject> =
        HEAVY_SHARDS[shard].associateWith { name -> effects[name] ?: error("No effect $name in the registry; update HEAVY_SHARDS") }

    /**
     * For every transition type but Dissolve, the same request as a Dissolve: the same sample
     * slides (a `via` keeps the zoom thumbnail), so only the transition differs.
     */
    private val dissolveTwins: Map<String, (Float) -> Subject> =
        allTransitionPreviewRequests().filterKeys { it != TransitionType.Dissolve.name }.entries.associate { (name, request) ->
            val twin = request.copy(transition = request.transition.copy(type = TransitionType.Dissolve))
            "$name$TWIN" to { f: Float -> Subject.Transition(twin.copy(stillFraction = f)) }
        }

    private fun check(
        kind: String,
        subjects: Map<String, (Float) -> Subject>,
        dark: Boolean,
        twins: Map<String, (Float) -> Subject> = emptyMap(),
        timeout: Duration = DEFAULT_TIMEOUT,
    ) {
        var result = SweepResult(emptyMap(), emptyMap())
        runComposeUiTest(ComposeUiTestConfig(testTimeout = timeout)) { result = sweep(subjects + twins, dark) }
        val failures = result.failures.filterKeys { it in subjects }.toMutableMap()
        for (name in subjects.keys) {
            val twin = result.frames["$name$TWIN"] ?: continue
            val own = result.frames.getValue(name)
            // The ends are the two slides for every type; the transition shows between them.
            val difference = fractions.indices.filter { fractions[it] > 0f && fractions[it] < 1f }.maxOf { meanDistance(own[it], twin[it]) }
            println("  $kind $name: differs from Dissolve by %.1f".format(difference))
            if (difference < MIN_DISSOLVE_DIFFERENCE) failures[name] = "looks like a Dissolve (difference %.1f)".format(difference)
        }
        val theme = if (dark) "dark" else "light"
        println("[$theme] $kind: ${subjects.size - failures.size}/${subjects.size} pass")
        failures.forEach { (k, v) -> println("  $kind $k: $v") }
        assertTrue(subjects.isNotEmpty())
        assertTrue(failures.isEmpty(), "[$theme] $kind previews that do not work:\n" + failures.entries.joinToString("\n") { "${it.key}: ${it.value}" })
    }

    @Test fun `effects, part 1 of 2, preview something that moves, dark`() = check("effects", lightPart(0), dark = true)

    @Test fun `effects, part 2 of 2, preview something that moves, dark`() = check("effects", lightPart(1), dark = true)

    @Test fun `effects, part 1 of 2, preview something that moves, light`() = check("effects", lightPart(0), dark = false)

    @Test fun `effects, part 2 of 2, preview something that moves, light`() = check("effects", lightPart(1), dark = false)

    @Test fun `heavy effects, shard 1 of 6, preview something that moves, dark`() = check("effects", heavyShard(0), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 2 of 6, preview something that moves, dark`() = check("effects", heavyShard(1), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 3 of 6, preview something that moves, dark`() = check("effects", heavyShard(2), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 4 of 6, preview something that moves, dark`() = check("effects", heavyShard(3), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 5 of 6, preview something that moves, dark`() = check("effects", heavyShard(4), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 6 of 6, preview something that moves, dark`() = check("effects", heavyShard(5), dark = true, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 1 of 6, preview something that moves, light`() = check("effects", heavyShard(0), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 2 of 6, preview something that moves, light`() = check("effects", heavyShard(1), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 3 of 6, preview something that moves, light`() = check("effects", heavyShard(2), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 4 of 6, preview something that moves, light`() = check("effects", heavyShard(3), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 5 of 6, preview something that moves, light`() = check("effects", heavyShard(4), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `heavy effects, shard 6 of 6, preview something that moves, light`() = check("effects", heavyShard(5), dark = false, timeout = HEAVY_TIMEOUT)

    @Test fun `every transition previews something that moves and is not a Dissolve, dark`() = check("transitions", transitions, dark = true, twins = dissolveTwins)

    @Test fun `every transition previews something that moves and is not a Dissolve, light`() = check("transitions", transitions, dark = false, twins = dissolveTwins)

    /** Share of pixels that differ clearly from the background (the top-left corner). */
    private fun drawnShare(image: BufferedImage): Double {
        val bg = image.getRGB(0, 0)
        var drawn = 0
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (distance(image.getRGB(x, y), bg) > 48) drawn++
        }
        return drawn.toDouble() / (image.width * image.height)
    }

    /** A coarse fingerprint, so antialiasing noise does not count as motion. */
    private fun signature(image: BufferedImage): List<Int> {
        val cells = 16
        return buildList {
            for (cy in 0 until cells) for (cx in 0 until cells) {
                var sum = 0L
                var n = 0
                for (y in cy * image.height / cells until (cy + 1) * image.height / cells) {
                    for (x in cx * image.width / cells until (cx + 1) * image.width / cells) {
                        val c = image.getRGB(x, y)
                        sum += ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)
                        n++
                    }
                }
                add(if (n == 0) 0 else (sum / n / 24).toInt())
            }
        }
    }

    /** Mean colour distance of two same-size frames, per pixel, from 0 to 765. */
    private fun meanDistance(a: BufferedImage, b: BufferedImage): Double {
        var sum = 0L
        for (y in 0 until a.height) for (x in 0 until a.width) sum += distance(a.getRGB(x, y), b.getRGB(x, y))
        return sum.toDouble() / (a.width * a.height)
    }

    private fun distance(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    private companion object {
        const val TAG = "preview-sweep"
        const val MIN_DRAWN = 0.004
        const val LIGHT_PARTS = 2
        const val TWIN = " as Dissolve"

        /** Below this mean difference a transition looks like a Dissolve. */
        const val MIN_DISSOLVE_DIFFERENCE = 8.0

        /**
         * The effects whose preview renders a full-frame shader on the CPU in every frame. Each shard
         * gets its own test with [HEAVY_TIMEOUT]. Worst times per effect, measured at a load average
         * of 260 to 300 with 40 extra busy loops: exit-sparkle 90 s, enter-sparkle 55 s, trace 32 s
         * each, shimmer 22 s each. Every other effect takes at most about 1 s. Neither the preview's
         * size nor the density changes these times, because the effect layer renders at stage
         * resolution. The virtual clock moves 16 ms per frame, so the time is real rendering work.
         */
        val HEAVY_SHARDS: List<List<String>> = listOf(
            listOf("enter-sparkle"),
            listOf("exit-sparkle"),
            listOf("enter-trace", "exit-trace"),
            listOf("exit-melt", "emphasis-sheen"),
            listOf("enter-shimmer", "exit-shimmer"),
            listOf("enter-emerge", "enter-liquid", "exit-liquid"),
        )

        /** The default `runTest` limit, for the light parts and the transitions. */
        val DEFAULT_TIMEOUT: Duration = 60.seconds

        /**
         * For one heavy shard. The worst measured shard took 90 s (one exit-sparkle, see
         * [HEAVY_SHARDS]), which is 60% of this limit; at a load average of about 270 without the
         * extra busy loops it took 54 s (36%). The limit stays under the build's 180 s kill of a hung
         * test, so a real hang still fails as a timeout with its own message.
         */
        val HEAVY_TIMEOUT: Duration = 150.seconds
    }
}
