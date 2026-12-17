package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.logging.StartupTrace
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.Assume.assumeTrue

/**
 * Measures Studio's cold start: each run starts the real application in a new JVM on a copy of the
 * `jewel-talk-2024` deck, with its own empty Ciacola home, and reads the [StartupTrace] marks.
 *
 * The test is opt-in, because the times depend on the machine and on its load. It prints the median
 * and the range of every phase, and the 1-minute load average before and after the runs:
 *
 * ```bash
 * ./gradlew :deck:spectreTest --tests '*ColdStartSpectreTest*' -Pciacola.coldStart.runs=5
 * ```
 *
 * - `-Pciacola.coldStart.budgetMs=<ms>` also fails the test when the median time to a usable
 *   Studio is over the budget.
 * - `-Pciacola.coldStart.jfrDir=<dir>` records a Java Flight Recording of each run in that folder.
 *
 * The child JVMs set `apple.awt.UIElement=true`, so the windows never take the focus, and they
 * never touch the user's own Studio: their home folder, decks folder and command server are their own.
 */
class ColdStartSpectreTest {

    @Test
    fun measureColdStart() {
        val runs = System.getProperty(RUNS_PROPERTY)?.toIntOrNull()
        assumeTrue("Opt-in: run with -P$RUNS_PROPERTY=5", runs != null && runs > 0)
        val loadBefore = loadAverage()
        val results = (1..runs!!).map { run -> runOnce(run).also { println("cold-start run $run: $it") } }
        val loadAfter = loadAverage()

        println()
        println("Cold start over $runs runs; 1-minute load average ${"%.2f".format(loadBefore)} before, ${"%.2f".format(loadAfter)} after")
        println("| Phase (ms after JVM start) | Median | Min | Max |")
        println("|---|---:|---:|---:|")
        for (phase in PHASES) {
            val values = results.mapNotNull { it[phase] }.sorted()
            if (values.isEmpty()) continue
            println("| $phase | ${median(values)} | ${values.first()} | ${values.last()} |")
        }
        val budget = System.getProperty(BUDGET_PROPERTY)?.toLongOrNull()
        if (budget != null) {
            val ready = median(results.map { it.getValue(READY) }.sorted())
            assertTrue(ready <= budget, "Studio was usable after a median of $ready ms, over the $budget ms budget")
        }
    }

    private fun runOnce(run: Int): Map<String, Long> {
        val root = Files.createTempDirectory("cold-start").toFile()
        try {
            File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
            val decks = File(root, "decks").apply { mkdirs() }
            val source = File(SAMPLE_DECKS_DIR)
            File(source, "$DECK.deck.json").copyTo(File(decks, "$DECK.deck.json"))
            File(source, "$DECK.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "$DECK.assets"))
            val output = File(root, "scenario-output.txt")
            val process = ProcessBuilder(command(root, decks, run)).directory(root)
                .redirectErrorStream(true).redirectOutput(output).start()
            try {
                val finished = process.waitFor(180L, TimeUnit.SECONDS)
                val log = output.readText()
                if (!finished) fail("Run $run did not finish.\n${log.takeLast(LOG_TAIL)}")
                val line = log.lines().firstOrNull { it.startsWith(ColdStartScenario.LINE_PREFIX) }
                    ?: fail("Run $run printed no marks (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
                val marks = line.removePrefix(ColdStartScenario.LINE_PREFIX).split(",").associate {
                    val (name, ms) = it.split("=")
                    name to ms.toLong()
                }
                return marks + (READY to ColdStartScenario.READY_MARKS.maxOf { marks.getValue(it) })
            } finally {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
                process.waitFor(10, TimeUnit.SECONDS)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun command(root: File, decks: File, run: Int): List<String> {
        val classpath = System.getProperty("ciacola.spectre.childClasspath")?.takeIf { it.isNotBlank() }
            ?: fail("ciacola.spectre.childClasspath is not set: run this test with ./gradlew :deck:spectreTest")
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        val jfr = System.getProperty(JFR_PROPERTY)?.takeIf { it.isNotBlank() }?.let { dir ->
            File(dir).mkdirs()
            "-XX:StartFlightRecording=filename=${File(dir, "cold-start-$run.jfr").absolutePath},settings=profile"
        }
        return listOfNotNull(
            java, "-Xmx3g", "-XX:+ExplicitGCInvokesConcurrent", jfr,
            "-Djava.awt.headless=false", "-Dapple.awt.UIElement=true",
            "-Duser.dir=${root.path}", "-Dciacola.home.dir=${File(root, "home").path}",
            "-Dciacola.decks.dir=${decks.path}", "-Dciacola.deck=$DECK", "-Dciacola.cli.server=false",
            "-Dciacola.log.level=DEBUG",
            "-cp", classpath, ColdStartScenario::class.java.name,
        )
    }

    private fun loadAverage(): Double = ManagementFactory.getOperatingSystemMXBean().systemLoadAverage

    private fun median(sorted: List<Long>): Long =
        if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2

    private companion object {
        const val RUNS_PROPERTY = "ciacola.coldStart.runs"
        const val BUDGET_PROPERTY = "ciacola.coldStart.budgetMs"
        const val JFR_PROPERTY = "ciacola.coldStart.jfrDir"
        const val DECK = "jewel-talk-2024"
        const val SAMPLE_DECKS_DIR = "src/desktopMain/resources/decks"
        const val READY = "studio-usable"
        const val LOG_TAIL = 6_000
        val PHASES = listOf(
            StartupTrace.MAIN,
            StartupTrace.LAUNCH_RESOLVED,
            StartupTrace.AWT_FONTS_LOADED,
            StartupTrace.CATALOG_READY,
            StartupTrace.STAGE_FIRST_FRAME,
            StartupTrace.TIMELINE_FIRST_FRAME,
            StartupTrace.INSPECTOR_FIRST_FRAME,
            StartupTrace.WINDOW_SHOWN,
            READY,
        )
    }
}
