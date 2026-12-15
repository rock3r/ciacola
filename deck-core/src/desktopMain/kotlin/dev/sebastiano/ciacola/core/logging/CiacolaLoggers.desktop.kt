package dev.sebastiano.ciacola.core.logging

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Named loggers for the events that help diagnose a problem while presenting. Each event writes at
 * most one line, and nothing logs once per frame.
 *
 * Log ids, counts, durations, sizes and paths only. Never log slide text, speaker notes, comment
 * bodies, API keys, or file contents.
 */
object CiacolaLoggers {
    /** Deck loading, saving and file-sync reloads. */
    val Deck: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Deck")

    /** Present mode, the presenter window and slide navigation (navigation at DEBUG). */
    val Present: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Present")

    /** Video and still exports. */
    val Export: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Export")

    /** The review queue and the agent hand-off. */
    val Review: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Review")

    /** Insights checks; the full audit trail stays in `insights.log`. */
    val Insights: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Insights")

    /** Stage effects such as SkSL shaders. Never log the shader source: it is deck content. */
    val Effects: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.Effects")

    /** Milliseconds since [startNanos], a [System.nanoTime] reading. */
    fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000L
}
