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
 * (not only the background) and must change over its motion. Writes a summary to
 * `build/preview-sweep.txt`.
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

    @Test
    fun `every effect and every transition previews something that moves, in both themes`() {
        val effects = allEffectPreviewRequests().mapValues { (_, request) ->
            { f: Float -> Subject.Effect(request.copy(stillFraction = f)) }
        }
        val transitions = allTransitionPreviewRequests().mapValues { (_, request) ->
            { f: Float -> Subject.Transition(request.copy(stillFraction = f)) }
        }
        val report = StringBuilder()
        val all = linkedMapOf<String, String>()
        for (dark in listOf(true, false)) {
            val theme = if (dark) "dark" else "light"
            var effectFailures: Map<String, String> = emptyMap()
            var transitionFailures: Map<String, String> = emptyMap()
            runComposeUiTest { effectFailures = sweep(effects, dark) }
            runComposeUiTest { transitionFailures = sweep(transitions, dark) }
            report.appendLine("[$theme] effects: ${effects.size - effectFailures.size}/${effects.size} pass")
            effectFailures.forEach { (k, v) -> report.appendLine("  effect $k: $v").also { all["$theme effect $k"] = v } }
            report.appendLine("[$theme] transitions: ${transitions.size - transitionFailures.size}/${transitions.size} pass")
            transitionFailures.forEach { (k, v) -> report.appendLine("  transition $k: $v").also { all["$theme transition $k"] = v } }
        }
        File("build").mkdirs()
        File("build/preview-sweep.txt").writeText(report.toString())
        println(report)
        val unexpected = all.filterKeys { key -> EXPECTED.none { key.endsWith(it) } }
        assertTrue(unexpected.isEmpty(), "previews that do not work:\n" + unexpected.entries.joinToString("\n") { "${it.key}: ${it.value}" })
    }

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

        /** Previews known not to pass, each with its reason (kept empty when all pass). */
        val EXPECTED: Set<String> = emptySet()
    }
}
