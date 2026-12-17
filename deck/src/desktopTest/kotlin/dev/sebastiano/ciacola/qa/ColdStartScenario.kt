package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.logging.StartupTrace
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The scenario of [ColdStartSpectreTest], in its own JVM so that every run is a real cold start. It
 * starts the real application, waits until every [ColdStartScenario.READY_MARKS] mark is reached,
 * prints one `cold-start:` line with every [StartupTrace] mark, and exits.
 */
object ColdStartScenario {

    /**
     * The marks that make Studio usable: the window on screen, the stage, inspector and timeline
     * drawn, and the deck catalog scanned. Compose shows the window only after its first frame.
     */
    val READY_MARKS: List<String> = listOf(
        StartupTrace.WINDOW_SHOWN,
        StartupTrace.STAGE_FIRST_FRAME,
        StartupTrace.INSPECTOR_FIRST_FRAME,
        StartupTrace.TIMELINE_FIRST_FRAME,
        StartupTrace.CATALOG_READY,
    )

    const val LINE_PREFIX: String = "cold-start: "

    @JvmStatic
    fun main(args: Array<String>) {
        thread(name = "ciacola-main", isDaemon = true) { dev.sebastiano.ciacola.main(emptyArray()) }
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val marks = StartupTrace.marks
            if (READY_MARKS.all { it in marks }) {
                // Let the frame that drew the last mark reach the screen before the process ends.
                Thread.sleep(200)
                println(LINE_PREFIX + marks.entries.sortedBy { it.value }.joinToString(",") { "${it.key}=${it.value}" })
                System.out.flush()
                // halt() skips the shutdown hooks, so write any flight recording first.
                if (jdk.jfr.FlightRecorder.isInitialized()) {
                    jdk.jfr.FlightRecorder.getFlightRecorder().recordings.forEach { runCatching { it.stop() } }
                }
                Runtime.getRuntime().halt(0)
            }
            Thread.sleep(5)
        }
        println("cold-start-timeout: " + StartupTrace.marks)
        exitProcess(1)
    }

    private const val TIMEOUT_MS = 120_000L
}
