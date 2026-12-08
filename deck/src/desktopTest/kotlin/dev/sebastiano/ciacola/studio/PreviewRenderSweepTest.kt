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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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

/**
 * Renders the preview of EVERY effect in the standard registry and EVERY transition type, in the
 * dark and light Studio themes, at several points of its motion. Each preview must show something
 * (not only the background) and must change over its motion. Split into parts so each test stays
 * inside the per-test time limit.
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

    private fun ComposeUiTest.sweep(subjects: Map<String, (Float) -> Subject>, dark: Boolean): Map<String, String> {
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
        for ((name, at) in subjects) {
            val frames = fractions.map { fraction ->
                current = at(fraction)
                waitForIdle()
                mainClock.advanceTimeBy(64)
                waitForIdle()
                onNodeWithTag(TAG).captureToImage().toAwtImage()
            }
            val drawn = frames.map(::drawnShare)
            val distinct = frames.map(::signature).toSet().size
            when {
                drawn.all { it < MIN_DRAWN } -> failures[name] = "blank at every point (drawn ${drawn.map { "%.3f".format(it) }})"
                distinct < 2 -> failures[name] = "does not change over its motion"
            }
        }
        current = null
        return failures
    }

    private val effects: Map<String, (Float) -> Subject> = allEffectPreviewRequests().mapValues { (_, request) ->
        { f: Float -> Subject.Effect(request.copy(stillFraction = f)) }
    }
    private val transitions: Map<String, (Float) -> Subject> = allTransitionPreviewRequests().mapValues { (_, request) ->
        { f: Float -> Subject.Transition(request.copy(stillFraction = f)) }
    }

    /** Every [PARTS]th effect from [part] on, so slow effects spread out and each test stays well inside the time limit. */
    private fun effectsPart(part: Int): Map<String, (Float) -> Subject> =
        effects.keys.sorted().filterIndexed { i, _ -> i % PARTS == part }.associateWith { effects.getValue(it) }

    private fun check(kind: String, subjects: Map<String, (Float) -> Subject>, dark: Boolean) {
        var failures: Map<String, String> = emptyMap()
        runComposeUiTest { failures = sweep(subjects, dark) }
        val theme = if (dark) "dark" else "light"
        println("[$theme] $kind: ${subjects.size - failures.size}/${subjects.size} pass")
        failures.forEach { (k, v) -> println("  $kind $k: $v") }
        assertTrue(subjects.isNotEmpty())
        assertTrue(failures.isEmpty(), "[$theme] $kind previews that do not work:\n" + failures.entries.joinToString("\n") { "${it.key}: ${it.value}" })
    }

    @Test fun `effects, part 1 of 4, preview something that moves, dark`() = check("effects", effectsPart(0), dark = true)

    @Test fun `effects, part 2 of 4, preview something that moves, dark`() = check("effects", effectsPart(1), dark = true)

    @Test fun `effects, part 3 of 4, preview something that moves, dark`() = check("effects", effectsPart(2), dark = true)

    @Test fun `effects, part 4 of 4, preview something that moves, dark`() = check("effects", effectsPart(3), dark = true)

    @Test fun `effects, part 1 of 4, preview something that moves, light`() = check("effects", effectsPart(0), dark = false)

    @Test fun `effects, part 2 of 4, preview something that moves, light`() = check("effects", effectsPart(1), dark = false)

    @Test fun `effects, part 3 of 4, preview something that moves, light`() = check("effects", effectsPart(2), dark = false)

    @Test fun `effects, part 4 of 4, preview something that moves, light`() = check("effects", effectsPart(3), dark = false)

    @Test fun `every transition previews something that moves, dark`() = check("transitions", transitions, dark = true)

    @Test fun `every transition previews something that moves, light`() = check("transitions", transitions, dark = false)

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

    private fun distance(a: Int, b: Int): Int =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) +
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) +
            abs((a and 0xFF) - (b and 0xFF))

    private companion object {
        const val TAG = "preview-sweep"
        const val MIN_DRAWN = 0.004
        const val PARTS = 4
    }
}
