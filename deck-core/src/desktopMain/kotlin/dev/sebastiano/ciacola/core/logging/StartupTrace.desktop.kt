package dev.sebastiano.ciacola.core.logging

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Timing marks for Studio's cold start. Each mark records the first time it is reached, in
 * milliseconds after the JVM process started, and logs one DEBUG line on the
 * `dev.sebastiano.ciacola.Startup` logger. Later calls for the same mark do nothing.
 *
 * Run Studio with `-Dciacola.log.level=DEBUG` to see the marks. `ColdStartSpectreTest` reads them
 * from [marks] to measure the cold start. Marks carry only a phase name and a time: never slide text,
 * notes, or file contents.
 */
object StartupTrace {
    /** `main()` was entered. */
    const val MAIN: String = "main"

    /** The initial deck was decoded and locked, before any window exists. */
    const val LAUNCH_RESOLVED: String = "launch-resolved"

    /** AWT finished loading the system font list on its background thread. */
    const val AWT_FONTS_LOADED: String = "awt-fonts-loaded"

    /** The first Studio window is on screen. */
    const val WINDOW_SHOWN: String = "window-shown"

    /** The stage drew its first frame. */
    const val STAGE_FIRST_FRAME: String = "stage-first-frame"

    /** The inspector pane drew its first frame. */
    const val INSPECTOR_FIRST_FRAME: String = "inspector-first-frame"

    /** The timeline header band drew its first frame. */
    const val TIMELINE_FIRST_FRAME: String = "timeline-first-frame"

    /** The deck catalog finished its first background scan. */
    const val CATALOG_READY: String = "catalog-ready"

    private val logger: Logger by lazy { LoggerFactory.getLogger("dev.sebastiano.ciacola.Startup") }

    private val processStartEpochMs: Long? by lazy {
        ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(null)
    }

    private val recorded = ConcurrentHashMap<String, Long>()

    /** The marks reached so far, in milliseconds after the JVM start. */
    val marks: Map<String, Long> get() = recorded.toMap()

    /**
     * Records [name] at [atEpochMs] (a [System.currentTimeMillis] reading) unless it was already
     * recorded. Cheap after the first call for a name: one map lookup.
     */
    fun mark(name: String, atEpochMs: Long = System.currentTimeMillis()) {
        if (recorded.containsKey(name)) return
        val start = processStartEpochMs ?: return
        val sinceStart = atEpochMs - start
        if (recorded.putIfAbsent(name, sinceStart) != null) return
        if (logger.isDebugEnabled) logger.debug("Startup: {} at {} ms after the JVM start", name, sinceStart)
    }

    /** Marks [name] after the first frame the modified element draws. */
    fun Modifier.markFirstDraw(name: String): Modifier = drawWithContent {
        drawContent()
        if (!recorded.containsKey(name)) mark(name)
    }
}
