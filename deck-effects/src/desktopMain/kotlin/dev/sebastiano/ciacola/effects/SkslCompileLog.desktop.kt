package dev.sebastiano.ciacola.effects

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.security.MessageDigest

/**
 * Writes one app-log warning when an SkSL shader fails to compile.
 *
 * A shader that fails on every frame, or that the compile cache evicts and compiles again, logs
 * only once for each distinct shader name and error. The log gets the shader name and the first
 * line of Skia's error, never the shader source: the source is deck content.
 */
internal object SkslCompileLog {
    /** Past this many distinct failures the memory starts again, so it never grows without limit. */
    private const val MAX_REMEMBERED_FAILURES = 512

    private const val SOURCE_TAG_HEX_CHARS = 12

    private val lock = Any()
    private val logged = HashSet<String>()

    /** Logs [error] for the shader called [name], unless this name and error were logged before. */
    fun failed(name: String, error: Throwable) {
        val summary = shaderErrorSummary(error)
        val isNew = synchronized(lock) {
            if (logged.size >= MAX_REMEMBERED_FAILURES) logged.clear()
            logged.add("$name\u0000$summary")
        }
        if (isNew) {
            CiacolaLoggers.Effects.warn("SkSL shader '{}' failed to compile: {}", name, summary)
        }
    }

    /**
     * A stable name for a shader that has no id: a short hash of [sksl]. The hash identifies the
     * shader across runs without putting its source in the log.
     */
    fun sourceTag(sksl: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(sksl.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "sksl#" + hex.take(SOURCE_TAG_HEX_CHARS)
    }

    fun resetForTesting() {
        synchronized(lock) { logged.clear() }
    }
}
