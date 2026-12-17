package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.logging.StartupTrace
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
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
 *   The file names carry the run number and, with `aot=compare`, the mode (see [ColdStartRunNames]).
 * - `-Pciacola.coldStart.aot=compare` measures the JDK AOT cache (JEP 483 and 514). The test packs
 *   the class path into jars, because the cache accepts only jars, and trains a cache with one run.
 *   Then it alternates a run without the cache (`-XX:AOTMode=off`) and a run with it
 *   (`-XX:AOTMode=on`, which stops the JVM if it cannot use the cache), and prints both tables.
 *   A run with the cache that prints an AOT warning fails the test.
 *
 * The child JVMs set `apple.awt.UIElement=true`, so the windows never take the focus, and they
 * never touch the user's own Studio: their home folder, decks folder and command server are their own.
 */
class ColdStartSpectreTest {

    @Test
    fun measureColdStart() {
        val runs = System.getProperty(RUNS_PROPERTY)?.toIntOrNull()
        assumeTrue("Opt-in: run with -P$RUNS_PROPERTY=5", runs != null && runs > 0)
        val classpath = System.getProperty("ciacola.spectre.childClasspath")?.takeIf { it.isNotBlank() }
            ?: fail("ciacola.spectre.childClasspath is not set: run this test with ./gradlew :deck:spectreTest")
        val budget = System.getProperty(BUDGET_PROPERTY)?.toLongOrNull()
        if (System.getProperty(AOT_PROPERTY) == "compare") {
            compareAotCache(runs!!, classpath, budget)
            return
        }
        val loadBefore = loadAverage()
        val results = (1..runs!!).map { run -> runOnce(run, classpath, ColdStartRunMode.PLAIN).also { println("cold-start run $run: $it") } }
        printTable("Cold start over $runs runs", results, loadBefore, loadAverage())
        if (budget != null) {
            val ready = median(results.map { it.getValue(READY) }.sorted())
            assertTrue(ready <= budget, "Studio was usable after a median of $ready ms, over the $budget ms budget")
        }
    }

    private fun compareAotCache(runs: Int, classpath: String, budget: Long?) {
        val work = Files.createTempDirectory("cold-start-aot").toFile()
        try {
            val jars = jarOnlyClasspath(classpath, File(work, "jars"))
            val cache = File(work, "cold-start.aot")
            // Adapter and stub caching stay off, as in deck/packaging/train-aot-cache.sh: with
            // JetBrains Runtime 25 the cached adapters print link warnings on every launch.
            val training = listOf(
                "-XX:AOTCacheOutput=${cache.path}", "-XX:+UnlockDiagnosticVMOptions",
                "-XX:-AOTAdapterCaching", "-XX:-AOTStubCaching",
            )
            val trainingStart = System.nanoTime()
            // The training run prints "Skipping" warnings for the classes the cache cannot hold
            // (JFR events, proxies, classes that fail verification): those are expected.
            runOnce(0, jars, ColdStartRunMode.AOT_TRAINING, training)
            assertTrue(cache.isFile && cache.length() > 0, "The training run did not write $cache")
            println(
                "AOT cache trained in ${(System.nanoTime() - trainingStart) / 1_000_000} ms: " +
                    "${cache.length() / (1024 * 1024)} MiB",
            )
            val loadBefore = loadAverage()
            val off = mutableListOf<Map<String, Long>>()
            val on = mutableListOf<Map<String, Long>>()
            for (run in 1..runs) {
                off += runOnce(run, jars, ColdStartRunMode.NO_AOT, listOf("-XX:AOTMode=off")).also { println("cold-start run $run, no cache: $it") }
                on += runOnce(run, jars, ColdStartRunMode.AOT, listOf("-XX:AOTCache=${cache.path}", "-XX:AOTMode=on"), failOnAotWarning = true)
                    .also { println("cold-start run $run, AOT cache: $it") }
            }
            val loadAfter = loadAverage()
            printTable("Without the AOT cache, $runs runs", off, loadBefore, loadAfter)
            printTable("With the AOT cache, $runs runs", on, loadBefore, loadAfter)
            println()
            println("| Phase (ms after JVM start) | Median, no cache | Median, AOT cache | Change |")
            println("|---|---:|---:|---:|")
            for (phase in PHASES) {
                val before = off.mapNotNull { it[phase] }.sorted().takeIf { it.isNotEmpty() }?.let(::median) ?: continue
                val after = on.mapNotNull { it[phase] }.sorted().takeIf { it.isNotEmpty() }?.let(::median) ?: continue
                val change = if (before == 0L) "" else "%+.1f%%".format(100.0 * (after - before) / before)
                println("| $phase | $before | $after | $change |")
            }
            if (budget != null) {
                val ready = median(on.map { it.getValue(READY) }.sorted())
                assertTrue(ready <= budget, "Studio was usable after a median of $ready ms with the cache, over the $budget ms budget")
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun printTable(title: String, results: List<Map<String, Long>>, loadBefore: Double, loadAfter: Double) {
        println()
        println("$title; 1-minute load average ${"%.2f".format(loadBefore)} before, ${"%.2f".format(loadAfter)} after")
        println("| Phase (ms after JVM start) | Median | Min | Max |")
        println("|---|---:|---:|---:|")
        for (phase in PHASES) {
            val values = results.mapNotNull { it[phase] }.sorted()
            if (values.isEmpty()) continue
            println("| $phase | ${median(values)} | ${values.first()} | ${values.last()} |")
        }
    }

    /** The JDK AOT cache accepts only jars on the class path, so this packs each folder into a jar. */
    private fun jarOnlyClasspath(classpath: String, dir: File): String {
        dir.mkdirs()
        return classpath.split(File.pathSeparator).filter { it.isNotBlank() }.mapIndexedNotNull { index, entry ->
            val file = File(entry)
            when {
                file.isDirectory -> {
                    val files = file.walkTopDown().filter { it.isFile }.toList()
                    if (files.isEmpty()) return@mapIndexedNotNull null
                    val jar = File(dir, "$index-${file.name}.jar")
                    JarOutputStream(jar.outputStream().buffered()).use { out ->
                        for (child in files) {
                            out.putNextEntry(JarEntry(child.relativeTo(file).invariantSeparatorsPath))
                            child.inputStream().use { it.copyTo(out) }
                            out.closeEntry()
                        }
                    }
                    jar.path
                }
                file.isFile -> file.path
                else -> null
            }
        }.joinToString(File.pathSeparator)
    }

    private fun runOnce(
        run: Int,
        classpath: String,
        mode: ColdStartRunMode,
        extraJvmArgs: List<String> = emptyList(),
        failOnAotWarning: Boolean = false,
    ): Map<String, Long> {
        val root = Files.createTempDirectory("cold-start").toFile()
        try {
            File(root, "settings.gradle.kts").writeText("// Marks the workspace root.\n")
            val decks = File(root, "decks").apply { mkdirs() }
            val source = File(SAMPLE_DECKS_DIR)
            File(source, "$DECK.deck.json").copyTo(File(decks, "$DECK.deck.json"))
            File(source, "$DECK.assets").takeIf { it.isDirectory }?.copyRecursively(File(decks, "$DECK.assets"))
            val output = File(root, "scenario-output.txt")
            val process = ProcessBuilder(command(root, decks, run, mode, classpath, extraJvmArgs)).directory(root)
                .redirectErrorStream(true).redirectOutput(output).start()
            try {
                val finished = process.waitFor(180L, TimeUnit.SECONDS)
                val log = output.readText()
                if (!finished) fail("Run $run did not finish.\n${log.takeLast(LOG_TAIL)}")
                val line = log.lines().firstOrNull { it.startsWith(ColdStartScenario.LINE_PREFIX) }
                    ?: fail("Run $run printed no marks (exit ${process.exitValue()}).\n${log.takeLast(LOG_TAIL)}")
                if (failOnAotWarning) {
                    val warnings = log.lines().filter { AOT_WARNING.containsMatchIn(it) }
                    if (warnings.isNotEmpty()) fail("Run $run printed AOT warnings:\n${warnings.take(20).joinToString("\n")}")
                }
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

    private fun command(
        root: File,
        decks: File,
        run: Int,
        mode: ColdStartRunMode,
        classpath: String,
        extraJvmArgs: List<String>,
    ): List<String> {
        val java = ProcessHandle.current().info().command().orElseGet { File(System.getProperty("java.home"), "bin/java").path }
        val jfr = System.getProperty(JFR_PROPERTY)?.takeIf { it.isNotBlank() }?.let { dir ->
            File(dir).mkdirs()
            "-XX:StartFlightRecording=filename=${File(dir, ColdStartRunNames.jfrFileName(run, mode)).absolutePath},settings=profile"
        }
        return listOfNotNull(
            java, "-Xmx3g", "-XX:+ExplicitGCInvokesConcurrent", jfr,
            *extraJvmArgs.toTypedArray(),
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
        const val AOT_PROPERTY = "ciacola.coldStart.aot"
        val AOT_WARNING = Regex("""\[(warning|error)\]\[(aot|cds)""")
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
