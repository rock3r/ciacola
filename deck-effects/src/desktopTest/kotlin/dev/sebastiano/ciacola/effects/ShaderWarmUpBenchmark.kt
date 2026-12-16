package dev.sebastiano.ciacola.effects

import dev.sebastiano.ciacola.effects.v2.ContentEffectShaders
import dev.sebastiano.ciacola.effects.v2.LiquidDistortionFilter
import dev.sebastiano.ciacola.text.v2.AuroraShader
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/**
 * Measures how much the first use of each of the app's Skia runtime effects costs, against a warm
 * use of the same effect. Issue #430 asks whether a disk-backed Skia shader cache would pay off;
 * these numbers answer it. See `docs/SHADER-WARMUP-MEASUREMENTS.md` for the method and results.
 *
 * This is not a test and the `check` gate does not run it: its numbers depend on the machine and on
 * what the OS has already cached. Run it with
 *
 * ```
 * ./gradlew :deck-effects:shaderWarmUpBenchmark                 # 3 fresh processes
 * ./gradlew :deck-effects:shaderWarmUpBenchmark -PshaderWarmUp.runs=5 -PshaderWarmUp.csv=/tmp/warmup.csv
 * ./gradlew :deck-effects:shaderWarmUpBenchmark -PshaderWarmUp.java=/path/to/bin/java
 * ```
 *
 * Each run is a fresh JVM, so the first run shows a cold process and the later runs show what the
 * OS kept between processes. Inside each run, for every effect, it times:
 *
 * - **parse first / parse warm**: `RuntimeEffect.makeForShader` on the source. Skia keeps no cache
 *   for this call, so the warm time is a full parse with warm code. A persistent shader cache
 *   cannot save this step.
 * - **salted**: the first draw of a variant of the effect whose generated GPU code is new to the
 *   machine (a random salt, unique per run). Nothing can come from any cache, so this is the cost
 *   of a shader the OS has never compiled.
 * - **first A**: the first draw of the real effect in a fresh GPU context. Skia must translate the
 *   program for the GPU and build its pipeline. The OS may still return a compiled shader that an
 *   earlier process stored.
 * - **first B**: the first draw of the real effect in a second fresh GPU context in the same
 *   process. Skia's per-context cache is empty again, but the GPU driver has just seen the same
 *   shader. This is the floor for a first draw without a persistent Skia cache.
 * - **warm**: the median of later draws, with the pipeline cached.
 *
 * What a persistent cache could save on a first draw is at most `first - warm`. On Metal, Skia's
 * cache holds generated shader source, not GPU binaries, so it saves only part of that.
 *
 * The draws use a 512x512 GPU render target and the host's offscreen backend (Metal on macOS,
 * Direct3D on Windows, OpenGL elsewhere), as the frame-budget benchmarks do. The report names
 * effects only: no deck content is read or printed.
 */
fun main(args: Array<String>) {
    val options = args.associate { arg ->
        val trimmed = arg.removePrefix("--")
        trimmed.substringBefore('=') to trimmed.substringAfter('=', "true")
    }
    if (options["child"] == "true") {
        val salt = options["salt"]?.toLongOrNull() ?: ShaderWarmUpBenchmark.UniqueSalts().next()
        ShaderWarmUpBenchmark.runChild(salt).forEach { println(it.toCsvLine()) }
        exitProcess(0)
    }
    val runs = options["runs"]?.toIntOrNull()?.coerceIn(1, 50) ?: 3
    val rows = mutableListOf<ShaderWarmUpBenchmark.Row>()
    val java = options["java"]?.takeIf { it.isNotBlank() && it != "true" }
    val salts = ShaderWarmUpBenchmark.UniqueSalts()
    repeat(runs) { index -> rows += ShaderWarmUpBenchmark.runInFreshProcess(index + 1, salts.next(), java) }
    println(ShaderWarmUpBenchmark.report(rows))
    options["csv"]?.takeIf { it.isNotBlank() && it != "true" }?.let { path ->
        File(path).writeText(
            (listOf(ShaderWarmUpBenchmark.Row.CSV_HEADER) + rows.map { it.toCsvLine() }).joinToString("\n") + "\n",
        )
        println("CSV written to $path")
    }
}

internal object ShaderWarmUpBenchmark {
    private const val SIZE = 512
    private const val PARSE_REPEATS = 5
    private const val WARM_DRAWS = 10
    private const val ROW_PREFIX = "ROW,"
    private const val SALT_CHUNK_BITS = 22
    private const val CHILD_TIMEOUT_MINUTES = 5L
    private const val KILL_WAIT_SECONDS = 30L

    /** A Skia runtime effect the app uses, by the name the app logs it under. */
    data class Effect(val name: String, val sksl: String) {
        /** Uniform and child names the source declares. Skiko offers no public reflection for them. */
        val declared: Set<String> = parseDeclaredSkslUniformNames(sksl)
    }

    /** The runtime effects of `deck-effects`, in a fixed order. */
    val effects: List<Effect> = listOf(
        Effect("trace", ContentEffectShaders.TRACE_SKSL),
        Effect("sparkle", ContentEffectShaders.SPARKLE_SKSL),
        Effect("shimmer/sheen", ContentEffectShaders.SHIMMER_SKSL),
        Effect("GlassLens", GlassLensSksl),
        Effect("LiquidDistortion", LiquidDistortionFilter.SKSL),
        Effect("TextGlyphAurora", AuroraShader.SKSL),
    )

    /** Skia's own blur, as a reference for a built-in effect that also needs a pipeline. */
    const val BLUR = "blur (Skia built-in)"

    data class Row(
        val run: Int,
        val backend: String,
        val effect: String,
        val parseFirstMs: Double,
        val parseWarmMs: Double,
        val saltedMs: Double,
        val firstAMs: Double,
        val firstBMs: Double,
        val warmMs: Double,
    ) {
        fun toCsvLine(): String = ROW_PREFIX + listOf(
            run.toString(),
            backend,
            effect,
            parseFirstMs.fmt(),
            parseWarmMs.fmt(),
            saltedMs.fmt(),
            firstAMs.fmt(),
            firstBMs.fmt(),
            warmMs.fmt(),
        ).joinToString(",")

        companion object {
            const val CSV_HEADER = "row,run,backend,effect,parseFirstMs,parseWarmMs,saltedMs,firstAMs,firstBMs,warmMs"

            fun parse(line: String): Row? {
                if (!line.startsWith(ROW_PREFIX)) return null
                val p = line.removePrefix(ROW_PREFIX).split(',')
                if (p.size != 9) return null
                return Row(
                    run = p[0].toInt(),
                    backend = p[1],
                    effect = p[2],
                    parseFirstMs = p[3].toDouble(),
                    parseWarmMs = p[4].toDouble(),
                    saltedMs = p[5].toDouble(),
                    firstAMs = p[6].toDouble(),
                    firstBMs = p[7].toDouble(),
                    warmMs = p[8].toDouble(),
                )
            }
        }
    }

    /**
     * Hands out random 64-bit salts and never returns the same salt twice. One instance covers one
     * benchmark invocation, so no two runs of it share a salted variant.
     */
    class UniqueSalts(private val random: java.util.Random = SecureRandom()) {
        private val used = HashSet<Long>()

        fun next(): Long {
            while (true) {
                val salt = random.nextLong()
                if (used.add(salt)) return salt
            }
        }
    }

    /**
     * Returns [sksl] with its `main` wrapped so the generated GPU code holds constants derived from
     * all 64 bits of [salt]. Different salts always give different sources.
     *
     * The salt is split into three 22-bit chunks. Each chunk becomes the literal of a branch that never
     * runs: `p.x * 1e-30` stays far below 1 for any on-screen coordinate, and every literal is at
     * least 1. The literals are whole numbers below 2^24, so a 32-bit float holds each one exactly and
     * no two chunk values can round to the same constant. The output is the same as the original.
     */
    fun salted(sksl: String, salt: Long): String {
        val main = Regex("""\b(half4|float4|vec4)\s+main\s*\(\s*(float2|vec2)\s+(\w+)\s*\)""")
        val match = main.find(sksl) ?: error("No main(float2) in the shader")
        val type = match.groupValues[1]
        val mask = (1L shl SALT_CHUNK_BITS) - 1
        val branches = (0 until 3).joinToString("") { chunk ->
            val literal = ((salt ushr (chunk * SALT_CHUNK_BITS)) and mask) + 1
            " if (p.x * 1e-30 > $literal.0) { return $type(0); }"
        }
        val renamed = sksl.replaceRange(match.range, "$type ciacolaUnsaltedMain(float2 ${match.groupValues[3]})")
        return renamed + "\n$type main(float2 p) {$branches return ciacolaUnsaltedMain(p); }\n"
    }

    /**
     * Starts this class in a fresh JVM with the same class path and returns its rows for [run]. The
     * child salts its variants with [salt], and uses [java] when given, otherwise the JVM that runs
     * this process.
     */
    fun runInFreshProcess(run: Int, salt: Long, java: String? = null): List<Row> {
        val command = listOf(
            java ?: ProcessHandle.current().info().command().orElse("java"),
            "-cp",
            System.getProperty("java.class.path"),
            "dev.sebastiano.ciacola.effects.ShaderWarmUpBenchmarkKt",
            "--child",
            "--salt=$salt",
        )
        val result = runWithDeadline(command, CHILD_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        val output = result.output
        check(result.exitCode == 0) { "Benchmark run $run failed:\n" + output.takeLast(40).joinToString("\n") }
        val rows = output.mapNotNull(Row::parse).map { it.copy(run = run) }
        check(rows.isNotEmpty()) { "Benchmark run $run printed no rows:\n" + output.takeLast(40).joinToString("\n") }
        return rows
    }

    data class ProcessResult(val exitCode: Int, val output: List<String>)

    /** Thrown when a child process passes its deadline. The child is killed before this is thrown. */
    class ChildTimeoutException(val pid: Long, message: String) : IllegalStateException(message)

    /**
     * Runs [command] and returns its exit code and its combined output. The output goes to a temporary
     * file, so the timed wait runs while the child writes, and a full pipe cannot block the child. If
     * the child does not exit within [timeout], it is killed and [ChildTimeoutException] is thrown.
     */
    fun runWithDeadline(command: List<String>, timeout: Long, unit: TimeUnit): ProcessResult {
        val log = File.createTempFile("shader-warmup-child", ".log")
        try {
            val process = ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.to(log))
                .start()
            if (!process.waitFor(timeout, unit)) {
                process.descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
                process.waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS)
                throw ChildTimeoutException(process.pid(), "Child did not finish within $timeout ${unit.name.lowercase()}")
            }
            return ProcessResult(process.exitValue(), log.readLines())
        } finally {
            log.delete()
        }
    }

    /** Measures every effect once, in this process. Call it first thing in a fresh JVM. */
    fun runChild(salt: Long): List<Row> {
        val backend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val probe = probeHardwareGpu(backend)
        val backendLabel = probe.description?.replace(',', ' ') ?: error("No hardware GPU: ${probe.skipReason}")

        // Loading Skia's native code and parsing a first trivial effect is a one-off process cost.
        // Pay it here so the first measured effect does not carry it.
        val bootstrapMs = timeMs { RuntimeEffect.makeForShader("half4 main(float2 p) { return half4(1); }").close() }

        val parseFirst = LinkedHashMap<String, Double>()
        val parseWarm = LinkedHashMap<String, Double>()
        for (effect in effects) {
            parseFirst[effect.name] = timeMs { RuntimeEffect.makeForShader(effect.sksl).close() }
        }
        for (effect in effects) {
            parseWarm[effect.name] = median(List(PARSE_REPEATS) { timeMs { RuntimeEffect.makeForShader(effect.sksl).close() } })
        }

        val compiled = effects.associate { it.name to RuntimeEffect.makeForShader(it.sksl) }
        val compiledSalted = effects.associate { it.name to RuntimeEffect.makeForShader(salted(it.sksl, salt)) }

        val salted = LinkedHashMap<String, Double>()
        val firstA = LinkedHashMap<String, Double>()
        val warm = LinkedHashMap<String, Double>()
        val firstB = LinkedHashMap<String, Double>()

        backend.withDirectContext { ctx ->
            withTargets(ctx) { surface, content ->
                for (effect in effects) {
                    salted[effect.name] = timeDraw(ctx, surface) { drawEffect(it, compiledSalted.getValue(effect.name), effect.declared, content) }
                    firstA[effect.name] = timeDraw(ctx, surface) { drawEffect(it, compiled.getValue(effect.name), effect.declared, content) }
                    warm[effect.name] = median(
                        List(WARM_DRAWS) { timeDraw(ctx, surface) { drawEffect(it, compiled.getValue(effect.name), effect.declared, content) } },
                    )
                }
                firstA[BLUR] = timeDraw(ctx, surface) { drawBlur(it, content) }
                warm[BLUR] = median(List(WARM_DRAWS) { timeDraw(ctx, surface) { drawBlur(it, content) } })
            }
        }
        backend.withDirectContext { ctx ->
            withTargets(ctx) { surface, content ->
                for (effect in effects) {
                    firstB[effect.name] = timeDraw(ctx, surface) { drawEffect(it, compiled.getValue(effect.name), effect.declared, content) }
                }
                firstB[BLUR] = timeDraw(ctx, surface) { drawBlur(it, content) }
            }
        }
        (compiled.values + compiledSalted.values).forEach { it.close() }

        val rows = effects.map { effect ->
            Row(
                run = 0,
                backend = backendLabel,
                effect = effect.name,
                parseFirstMs = parseFirst.getValue(effect.name),
                parseWarmMs = parseWarm.getValue(effect.name),
                saltedMs = salted.getValue(effect.name),
                firstAMs = firstA.getValue(effect.name),
                firstBMs = firstB.getValue(effect.name),
                warmMs = warm.getValue(effect.name),
            )
        }
        val blur = Row(0, backendLabel, BLUR, Double.NaN, Double.NaN, Double.NaN, firstA.getValue(BLUR), firstB.getValue(BLUR), warm.getValue(BLUR))
        val bootstrap = Row(0, backendLabel, "native load + first parse", bootstrapMs, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN)
        return listOf(bootstrap) + rows + blur
    }

    /**
     * Gives [block] a render target and a GPU-backed content image. Both are drawn once, untimed, so
     * the context, the target and the plain image pipeline exist before the first timed draw.
     */
    private fun withTargets(ctx: DirectContext, block: (Surface, Image) -> Unit) {
        val info = ImageInfo.makeN32Premul(SIZE, SIZE)
        val surface = Surface.makeRenderTarget(ctx, false, info) ?: error("No ${SIZE}x$SIZE GPU render target")
        val contentSurface = Surface.makeRenderTarget(ctx, false, info) ?: error("No ${SIZE}x$SIZE GPU render target")
        try {
            Paint().use { paint ->
                contentSurface.canvas.clear(Color.TRANSPARENT)
                paint.color = Color.makeARGB(255, 40, 120, 220)
                contentSurface.canvas.drawRect(Rect.makeXYWH(64f, 64f, 384f, 160f), paint)
                paint.color = Color.makeARGB(200, 230, 80, 40)
                contentSurface.canvas.drawCircle(256f, 340f, 120f, paint)
            }
            ctx.flushAndSubmit(contentSurface, syncCpu = true)
            contentSurface.makeImageSnapshot().use { content ->
                timeDraw(ctx, surface) { canvas -> canvas.drawImage(content, 0f, 0f) }
                block(surface, content)
            }
        } finally {
            contentSurface.close()
            surface.close()
        }
    }

    private fun drawEffect(canvas: Canvas, effect: RuntimeEffect, declared: Set<String>, content: Image) {
        val builder = RuntimeShaderBuilder(effect)
        val contentShader = content.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR)
        try {
            // Uniforms stay at zero except the few that keep an effect from returning early; the
            // pipeline Skia builds does not depend on uniform values.
            for ((name, values) in DRAW_UNIFORMS) {
                if (name in declared) {
                    when (values.size) {
                        1 -> builder.uniform(name, values[0])
                        2 -> builder.uniform(name, values[0], values[1])
                        4 -> builder.uniform(name, values[0], values[1], values[2], values[3])
                    }
                }
            }
            if ("content" in declared) builder.child("content", contentShader)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.shader = shader
                    canvas.drawRect(Rect.makeWH(SIZE.toFloat(), SIZE.toFloat()), paint)
                }
            }
        } finally {
            contentShader.close()
            builder.close()
        }
    }

    private fun drawBlur(canvas: Canvas, content: Image) {
        Paint().use { paint ->
            paint.imageFilter = ImageFilter.makeBlur(12f, 12f, FilterTileMode.DECAL)
            canvas.drawImage(content, 0f, 0f, paint)
        }
    }

    private fun timeDraw(ctx: DirectContext, surface: Surface, draw: (Canvas) -> Unit): Double = timeMs {
        surface.canvas.clear(Color.BLACK)
        draw(surface.canvas)
        ctx.flushAndSubmit(surface, syncCpu = true)
    }

    private inline fun timeMs(block: () -> Unit): Double {
        val t0 = System.nanoTime()
        block()
        return (System.nanoTime() - t0) / 1_000_000.0
    }

    private fun median(values: List<Double>): Double = values.sorted()[values.size / 2]

    /** A report table per run, then the median over the runs after the first. */
    fun report(rows: List<Row>): String = buildString {
        append("\n=== Shader warm-up: first use against warm use (ms) ===\n")
        append("Backend: ${rows.firstOrNull()?.backend ?: "?"}\n")
        append("Columns: parse first | parse warm | first draw salted (OS-cold) | first draw ctx A | first draw ctx B | warm draw\n")
        for ((run, runRows) in rows.groupBy { it.run }.toSortedMap()) {
            append("-- run $run (fresh process) --\n")
            runRows.forEach { append(it.formatLine()).append('\n') }
        }
        val later = rows.filter { it.run > 1 }
        if (later.isNotEmpty()) {
            append("-- median of runs 2..${rows.maxOf { it.run }} --\n")
            for ((_, effectRows) in later.groupBy { it.effect }) {
                fun med(pick: (Row) -> Double) = median(effectRows.map(pick))
                append(
                    effectRows.first().copy(
                        parseFirstMs = med { it.parseFirstMs },
                        parseWarmMs = med { it.parseWarmMs },
                        saltedMs = med { it.saltedMs },
                        firstAMs = med { it.firstAMs },
                        firstBMs = med { it.firstBMs },
                        warmMs = med { it.warmMs },
                    ).formatLine(),
                ).append('\n')
            }
        }
    }

    private fun Row.formatLine(): String = String.format(
        Locale.ROOT,
        "  %-26s | %7s | %7s | %8s | %8s | %8s | %7s",
        effect,
        parseFirstMs.cell(),
        parseWarmMs.cell(),
        saltedMs.cell(),
        firstAMs.cell(),
        firstBMs.cell(),
        warmMs.cell(),
    )

    private fun Double.cell(): String = if (isNaN()) "-" else String.format(Locale.ROOT, "%.2f", this)

    private fun Double.fmt(): String = if (isNaN()) "NaN" else String.format(Locale.ROOT, "%.4f", this)

    /** Uniform values that keep the effects drawing their full effect rather than an early return. */
    private val DRAW_UNIFORMS: List<Pair<String, FloatArray>> = listOf(
        "iResolution" to floatArrayOf(SIZE.toFloat(), SIZE.toFloat()),
        "uProgress" to floatArrayOf(0.5f),
        "uDir" to floatArrayOf(1f, 0f),
        "uInk" to floatArrayOf(0f, 0f, 1f, 1f),
        "uIntensity" to floatArrayOf(1f),
        "uCenter" to floatArrayOf(256f, 256f),
        "uHalfSize" to floatArrayOf(160f, 90f),
        "uCornerRadius" to floatArrayOf(40f),
        "uThickness" to floatArrayOf(1f),
        "uIor" to floatArrayOf(1.5f),
        "uAmount" to floatArrayOf(6f),
        "uFreq" to floatArrayOf(0.05f),
        "uBox" to floatArrayOf(SIZE.toFloat(), SIZE.toFloat()),
        "uRadius" to floatArrayOf(80f),
        "uC0" to floatArrayOf(1f, 0f, 0f, 1f),
        "uC1" to floatArrayOf(0f, 1f, 0f, 1f),
        "uC2" to floatArrayOf(0f, 0f, 1f, 1f),
    )
}
