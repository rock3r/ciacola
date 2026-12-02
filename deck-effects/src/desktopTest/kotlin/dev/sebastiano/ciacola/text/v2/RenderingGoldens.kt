package dev.sebastiano.ciacola.text.v2

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.fail

/**
 * Per-OS overrides for rendering metrics that a platform's text rasteriser keeps outside their
 * strict limits.
 *
 * The strict limits in the tests are the baseline for every OS. Where one OS draws differently
 * for a reason we understand and accept, that OS gets an override: the value recorded for the
 * metric in `golden/rendering/<os>.properties` (`macos`, `windows` or `linux`). A metric checked
 * here passes when it meets its strict limit or, on an OS with an override for it, when it is no
 * worse than the override (within a small tolerance). Doing better always passes.
 *
 * Every override file starts with a comment saying why that OS differs. Known reasons:
 * - macOS: Compose draws text with Normal hinting, and Skia's CoreText backend lets CoreGraphics
 *   embolden glyphs at any hinting level but none. The vector size-morph draws plain outlines,
 *   so it cannot match the emboldened still text as closely as where FreeType draws it.
 *
 * To record or refresh the current OS's overrides:
 * `./gradlew :deck-effects:desktopTest --tests '<test>' --rerun -Pciacola.recordRenderingGoldens=true`,
 * then review the diff of its properties file like any other golden. Recording writes only the
 * metrics that miss their strict limit, and never on CI.
 */
internal object RenderingGoldens {
    /** Override file name for the current OS. */
    val os: String = System.getProperty("os.name").orEmpty().lowercase().let {
        when {
            it.contains("mac") -> "macos"
            it.contains("windows") -> "windows"
            else -> "linux"
        }
    }

    private val isCi = System.getenv("CI").equals("true", ignoreCase = true) ||
        System.getenv("GITHUB_ACTIONS").equals("true", ignoreCase = true)
    private val recording = !isCi && System.getProperty("ciacola.recordRenderingGoldens").toBoolean()
    private val file: Path? = System.getProperty("ciacola.renderingGoldensDir")?.let { Paths.get(it, "$os.properties") }

    /** Tolerance for metrics in pixels. */
    const val PX_TOLERANCE = 0.1

    /** Tolerance for metrics in 8-bit channel levels. */
    const val LEVEL_TOLERANCE = 1.0

    /** Asserts `measured <= limit`, or `measured <= override + tolerance` where this OS has one. */
    fun assertAtMost(key: String, measured: Double, limit: Double, tolerance: Double, message: () -> String) {
        if (measured <= limit) return
        checkOverride(key, measured, tolerance, message) { override -> measured <= override + tolerance }
    }

    /** Asserts `measured >= limit`, or `measured >= override - tolerance` where this OS has one. */
    fun assertAtLeast(key: String, measured: Double, limit: Double, tolerance: Double, message: () -> String) {
        if (measured >= limit) return
        checkOverride(key, measured, tolerance, message) { override -> measured >= override - tolerance }
    }

    private fun checkOverride(
        key: String,
        measured: Double,
        tolerance: Double,
        message: () -> String,
        withinOverride: (Double) -> Boolean,
    ) {
        require('=' !in key && '#' !in key) { "Rendering golden keys cannot contain '=' or '#': $key" }
        if (recording) {
            record(key, measured)
            println("Recorded $os rendering golden $key=$measured")
            return
        }
        val override = load()[key]
            ?: fail("${message()}\nNo $os override for '$key'. If the difference is understood, record one with -Pciacola.recordRenderingGoldens=true and review it.")
        if (!withinOverride(override)) {
            fail("${message()}\nAlso outside the $os override for '$key': $measured vs $override (tolerance $tolerance).")
        }
    }

    @Synchronized
    private fun load(): Map<String, Double> {
        val path = file ?: return emptyMap()
        if (!Files.exists(path)) return emptyMap()
        return Files.readAllLines(path)
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val (k, v) = line.split('=', limit = 2)
                k.trim() to v.trim().toDouble()
            }
    }

    @Synchronized
    private fun record(key: String, measured: Double) {
        val path = file ?: fail("ciacola.renderingGoldensDir is not set; run through Gradle to record goldens")
        val header = if (Files.exists(path)) {
            Files.readAllLines(path).takeWhile { it.startsWith("#") || it.isBlank() }
        } else {
            listOf("# $os overrides for RenderingGoldens. Say here why $os differs before committing.", "")
        }
        val entries = (load() + (key to Math.round(measured * 1000.0) / 1000.0)).toSortedMap()
        Files.createDirectories(path.parent)
        Files.write(path, header + entries.map { (k, v) -> "$k=$v" })
    }
}
