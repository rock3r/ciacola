package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Frame rate of the full-frame shader slides of `shaders-quickie-2025` at rest, in a real window
 * in Present mode. The window covers most of the screen, as Present does.
 *
 * The test rests on each scene's slide, waits for the shader to draw, then records the time of
 * every frame for [RECORD_MS]. It also samples the CPU time of every thread over the same time,
 * so a slow scene shows whether a thread (for example the render thread) is busy, or the app
 * waits on the GPU. Each scene plays [PASSES] times, interleaved, so load on the machine affects
 * every scene about the same.
 *
 * It prints one `SHADER_FPS` line per scene, the busiest threads per scene (`SHADER_CPU`), and a
 * Markdown table (`SHADER_FPS_TABLE`), and writes the frame intervals as CSV to the QA evidence
 * directory. The CPU share counts JVM threads only (100% is one core); the GPU driver's native
 * threads are not included. The budget is one display refresh (8.3 ms at 120 Hz); it fails the test only with
 * `-Pciacola.enforceFrameBudgets=true`.
 *
 * ```
 * ./gradlew :deck:spectreTest --tests '*ShaderSlideFrameRateSpectreTest*'
 * ```
 */
class ShaderSlideFrameRateSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private class FrameProbe {
        @Volatile var recording = false
        val frames = ConcurrentLinkedQueue<Long>()

        @Composable
        fun Content() {
            LaunchedEffect(Unit) {
                while (true) {
                    withFrameNanos { now -> if (recording) frames += now }
                }
            }
        }

        fun take(): List<Long> = frames.toList().also { frames.clear() }
    }

    private data class Scene(val name: String, val slide: Int)

    private val scenes = listOf(
        Scene("s05 kaleidoscope (control)", slide = 4),
        Scene("s09 raindrops (control)", slide = 8),
        Scene("s45 plaid starfield", slide = 44),
        Scene("s46 plaid starfield", slide = 45),
    )

    @Test
    fun shaderSlidesAtRest(): Unit = runSpectreTest(timeout = 600.seconds) {
        val probe = FrameProbe()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1720.dp, 1080.dp),
            windowPosition = WindowPosition(0.dp, 30.dp),
            timelineDocked = false,
            initialMode = StudioMode.Present,
            deckId = "shaders-quickie-2025",
            worker = "shader-slide-frame-rate",
            storyWindowOverlay = { probe.Content() },
        )
        val intervals = scenes.associate { it.name to mutableListOf<Double>() }
        val cpu = scenes.associate { it.name to HashMap<String, Long>() }
        val wallNanos = scenes.associate { it.name to LongArray(1) }
        val loadBefore = loadAverage()
        with(studio) {
            settle()
            for (pass in 0..PASSES) {
                for (scene in scenes) {
                    restOnBeat(sceneIndex = scene.slide, frameIndex = 0)
                    delay(SETTLE_MS)
                    probe.take()
                    val cpuStart = threadCpuNanos()
                    val start = System.nanoTime()
                    probe.recording = true
                    delay(RECORD_MS)
                    probe.recording = false
                    val wall = System.nanoTime() - start
                    val cpuEnd = threadCpuNanos()
                    val frames = probe.take()
                    if (pass == 0) {
                        if (scene.slide >= 44) saveScreenshot("shader-slide-${scene.slide + 1}")
                        continue
                    }
                    intervals.getValue(scene.name) += frames.zipWithNext { a, b -> (b - a) / 1e6 }
                    wallNanos.getValue(scene.name)[0] += wall
                    val perThread = cpu.getValue(scene.name)
                    for ((id, end) in cpuEnd) {
                        val delta = end.nanos - (cpuStart[id]?.nanos ?: 0L)
                        if (delta > 0) perThread.merge(end.name, delta, Long::plus)
                    }
                }
            }
        }
        val loadAfter = loadAverage()

        val reports = scenes.map { it.name to FrameReport(intervals.getValue(it.name)) }
        val csv = File(studio.evidenceDir.apply { mkdirs() }, "shader-slide-frame-intervals.csv")
        csv.writeText(
            buildString {
                appendLine("scene,intervalMs")
                for ((name, r) in reports) r.intervalsMs.forEach { appendLine(String.format(Locale.ROOT, "\"%s\",%.3f", name, it)) }
            },
        )
        println(String.format(Locale.ROOT, "SHADER_FPS_ENV load1 before=%.1f after=%.1f passes=%d csv=%s", loadBefore, loadAfter, PASSES, csv.absolutePath))
        for ((name, r) in reports) {
            println("SHADER_FPS $name ${r.summary()}")
            val wall = wallNanos.getValue(name)[0].coerceAtLeast(1L).toDouble()
            val busiest = cpu.getValue(name).entries.sortedByDescending { it.value }.take(TOP_THREADS)
            println(
                "SHADER_CPU $name " + busiest.joinToString { (thread, nanos) ->
                    String.format(Locale.ROOT, "%s=%.0f%%", thread, 100.0 * nanos / wall)
                },
            )
        }
        println(
            buildString {
                appendLine("SHADER_FPS_TABLE")
                appendLine("| Scene | Frames | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) | Over 8.3 ms | Over 12.5 ms |")
                appendLine("|---|---|---|---|---|---|---|---|")
                for ((name, r) in reports) {
                    appendLine(
                        String.format(
                            Locale.ROOT,
                            "| %s | %d | %.1f | %.1f | %.1f | %.1f | %d | %d |",
                            name,
                            r.intervalsMs.size,
                            r.percentile(0.50),
                            r.percentile(0.95),
                            r.percentile(0.99),
                            r.max,
                            r.over(BUDGET_MS),
                            r.over(MISSED_REFRESH_MS),
                        ),
                    )
                }
            },
        )

        reports.forEach { (name, r) -> assertTrue(r.intervalsMs.size >= PASSES, "scene '$name' drew frames while it played") }
        val over = reports.filter { it.second.percentile(0.95) > BUDGET_MS * 1.5 }
        if (over.isNotEmpty() && System.getProperty(ENFORCE_PROPERTY)?.toBooleanStrictOrNull() == true) {
            fail("Under the display rate: " + over.joinToString { "${it.first} p95=%.1f ms".format(Locale.ROOT, it.second.percentile(0.95)) })
        }
    }

    /** CPU time of one live thread, with its name without the coroutine suffix. */
    private data class ThreadCpu(val name: String, val nanos: Long)

    /** CPU time of every live JVM thread, keyed by thread id. Native GPU driver threads are not included. */
    private fun threadCpuNanos(): Map<Long, ThreadCpu> {
        val bean = ManagementFactory.getThreadMXBean()
        val result = HashMap<Long, ThreadCpu>()
        for (info in bean.getThreadInfo(bean.allThreadIds)) {
            if (info == null) continue
            val nanos = bean.getThreadCpuTime(info.threadId)
            if (nanos > 0) result[info.threadId] = ThreadCpu(info.threadName.substringBefore(" @"), nanos)
        }
        return result
    }

    private fun loadAverage(): Double = ManagementFactory.getOperatingSystemMXBean().systemLoadAverage

    private class FrameReport(val intervalsMs: List<Double>) {
        val max: Double = intervalsMs.maxOrNull() ?: 0.0

        fun over(ms: Double): Int = intervalsMs.count { it > ms }

        fun percentile(p: Double): Double {
            if (intervalsMs.isEmpty()) return 0.0
            val sorted = intervalsMs.sorted()
            return sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        }

        fun summary(): String = String.format(
            Locale.ROOT,
            "frames=%d p50=%.1fms p95=%.1fms p99=%.1fms max=%.1fms over8.3ms=%d over12.5ms=%d",
            intervalsMs.size,
            percentile(0.50),
            percentile(0.95),
            percentile(0.99),
            max,
            over(BUDGET_MS),
            over(MISSED_REFRESH_MS),
        )
    }

    private companion object {
        /** Measured passes after the warm-up pass. */
        const val PASSES = 3
        const val SETTLE_MS = 700L
        const val RECORD_MS = 3_000L
        const val TOP_THREADS = 4

        /** One frame at 120 Hz. */
        const val BUDGET_MS = 8.333

        /**
         * Intervals jitter around one refresh, so many land just over [BUDGET_MS]. An interval
         * over one and a half refreshes means the window missed a refresh.
         */
        const val MISSED_REFRESH_MS = 12.5

        const val ENFORCE_PROPERTY = "ciacola.enforceFrameBudgets"
    }
}
