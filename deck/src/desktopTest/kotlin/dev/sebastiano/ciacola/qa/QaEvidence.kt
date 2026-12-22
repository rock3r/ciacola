package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.image.BufferedImage
import java.io.File
import java.lang.ref.Reference
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import dev.sebastiano.spectre.recording.AutoRecorder
import dev.sebastiano.spectre.recording.RecordingOptions
import dev.sebastiano.spectre.recording.screencapturekit.asTitledWindow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.toBufferedImage

/** Shared QA paths resolved from environment/system properties or `build/qa`. */
object QaPaths {
    val DEFAULT_QA_ROOT: String = File("build/qa").absolutePath

    fun qaRoot(): File {
        val raw = System.getenv("CIACOLA_QA_ROOT")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("ciacola.qa.root")?.takeIf { it.isNotBlank() }
            ?: DEFAULT_QA_ROOT
        return File(raw)
    }

    fun resolveWorker(explicit: String? = null): String =
        explicit?.takeIf { it.isNotBlank() }
            ?: System.getenv("CIACOLA_QA_WORKER")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("ciacola.qa.worker")?.takeIf { it.isNotBlank() }
            ?: "explorer"

    fun evidenceDir(worker: String = resolveWorker(), qaRoot: File = qaRoot()): File =
        File(File(qaRoot, "evidence"), worker)

    fun findingsDir(qaRoot: File = qaRoot()): File = File(qaRoot, "findings")

    fun findingsFile(worker: String = resolveWorker(), qaRoot: File = qaRoot()): File =
        File(findingsDir(qaRoot), "$worker.jsonl")

    /** Formats [file] as a `$QA`-relative path (`evidence/<worker>/...`) when under [qaRoot]. */
    fun toEvidenceRelativePath(
        file: File,
        worker: String = resolveWorker(),
        qaRoot: File = qaRoot(),
    ): String {
        val rootPath = qaRoot.canonicalFile.toPath()
        val filePath = file.canonicalFile.toPath()
        return if (filePath.startsWith(rootPath)) {
            rootPath.relativize(filePath).toString().replace(File.separatorChar, '/')
        } else {
            "evidence/$worker/${file.name}"
        }
    }

    /** Normalizes a raw evidence string (relative path, bare file name, or absolute `$QA` path). */
    fun normalizeEvidenceEntry(
        raw: String,
        worker: String = resolveWorker(),
        qaRoot: File = qaRoot(),
    ): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Evidence entry must not be blank" }
        val asFile = File(trimmed)
        if (asFile.isAbsolute) {
            return toEvidenceRelativePath(asFile, worker, qaRoot)
        }
        val slashNormalized = trimmed.replace('\\', '/').removePrefix("./")
        return if ('/' in slashNormalized) slashNormalized else "evidence/$worker/$slashNormalized"
    }
}

enum class QaArea(val wireName: String) {
    TimelineScrub("timeline-scrub"),
    TimelineUi("timeline-ui"),
    Inspector("inspector"),
    Stage("stage"),
    Navigation("navigation"),
    Overview("overview"),
    Review("review"),
    Theme("theme"),
    HotReload("hot-reload"),
    Perf("perf"),
    A11y("a11y"),
    Visual("visual"),
    Competitive("competitive"),
}

enum class QaFindingType(val wireName: String) {
    Crash("crash"),
    Bug("bug"),
    Visual("visual"),
    Ux("ux"),
    Perf("perf"),
    Gap("gap"),
}

enum class QaSeverity(val wireName: String) {
    Blocker("blocker"),
    Critical("critical"),
    Major("major"),
    Minor("minor"),
    Polish("polish"),
}

enum class QaRepro(val wireName: String) {
    Always("always"),
    Often("often"),
    Sometimes("sometimes"),
    Once("once"),
}

enum class QaConfidence(val wireName: String) {
    High("high"),
    Medium("medium"),
    Low("low"),
}

@Serializable
data class QaFinding(
    val id: String,
    val title: String,
    val area: String,
    val type: String,
    val severity: String,
    val steps: List<String>,
    val expected: String,
    val actual: String,
    val evidence: List<String>,
    val repro: String,
    val confidence: String,
    val notes: String,
    val reporter: String,
    val timestamp: String = Instant.now().toString(),
    @SerialName("see_also")
    val seeAlso: List<String>? = null,
    @SerialName("status_hint")
    val statusHint: String? = null,
)

data class QaRecording(
    val name: String,
    val mp4: File,
    val gif: File,
    val mp4EvidencePath: String,
    val gifEvidencePath: String,
    val frameCount: Int,
    val effectiveFps: Double,
)

private val findingJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

private val findingFileLock = Any()

private val validAreas = QaArea.entries.map { it.wireName }.toSet()
private val validTypes = QaFindingType.entries.map { it.wireName }.toSet()
private val validSeverities = QaSeverity.entries.map { it.wireName }.toSet()
private val validRepros = QaRepro.entries.map { it.wireName }.toSet()
private val validConfidences = QaConfidence.entries.map { it.wireName }.toSet()

internal fun findSkiaLayer(root: Component?): SkiaLayer? {
    if (root == null) return null
    if (root is SkiaLayer) return root
    if (root is Container) {
        for (child in root.components) {
            findSkiaLayer(child)?.let { return it }
        }
    }
    return null
}

internal suspend fun <T> runOnEdt(block: () -> T): T {
    if (EventQueue.isDispatchThread()) return block()
    return suspendCancellableCoroutine { cont ->
        EventQueue.invokeLater {
            if (!cont.isActive) return@invokeLater
            runCatching(block).fold(cont::resume, cont::resumeWithException)
        }
    }
}

internal fun captureSkiaBitmapOnEdt(window: ComposeWindow): Bitmap? {
    check(EventQueue.isDispatchThread()) { "SkiaLayer capture must execute on the AWT EDT" }
    if (!window.isDisplayable || !window.isShowing) return null
    val layer = findSkiaLayer(window) ?: return null
    return layer.screenshot()
}

internal fun captureSkiaWindowFrameOnEdt(window: ComposeWindow): BufferedImage? {
    val bitmap = captureSkiaBitmapOnEdt(window) ?: return null
    return try {
        // Normalize Skiko's custom ColorModel raster to standard TYPE_INT_ARGB so JBR's
        // PNGImageWriter never hits ArrayIndexOutOfBoundsException on semi-transparent pixels.
        val raw = bitmap.toBufferedImage()
        if (raw.type == BufferedImage.TYPE_INT_ARGB) {
            raw
        } else {
            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                val g = argb.createGraphics()
                try {
                    g.drawImage(raw, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        }
    } finally {
        Reference.reachabilityFence(bitmap)
        bitmap.close()
    }
}

/**
 * Window-only screenshot via [SkiaLayer.screenshot], never OS desktop capture.
 * Returns device-pixel ARGB content matching [ComposeWindow]'s own surface.
 */
suspend fun screenshot(
    window: ComposeWindow,
    settleDelayMs: Long = 60L,
): BufferedImage {
    if (settleDelayMs > 0L) delay(settleDelayMs)
    repeat(6) { attempt ->
        val captured = runOnEdt { captureSkiaWindowFrameOnEdt(window) }
        if (captured != null) return captured
        if (attempt < 5) delay(30L)
    }
    error("No SkiaLayer screenshot available for window '${window.title}'")
}

/** Saves a window-only PNG screenshot into [evidenceDir] and returns the written [File]. */
suspend fun saveScreenshot(
    window: ComposeWindow,
    name: String,
    evidenceDir: File = QaPaths.evidenceDir(),
    settleDelayMs: Long = 60L,
): File {
    val fileName = if (name.endsWith(".png", ignoreCase = true)) name else "$name.png"
    evidenceDir.mkdirs()
    val target = File(evidenceDir, fileName)
    val image = screenshot(window = window, settleDelayMs = settleDelayMs)
    withContext(Dispatchers.IO) {
        check(ImageIO.write(image, "png", target)) { "Failed to write PNG to $target" }
    }
    return target
}

@Volatile
private var sckUnavailableInJvm: Boolean = false

/**
 * Captures frames of [window]'s [SkiaLayer] in the background at [fps] while [block] runs,
 * then encodes both `.mp4` (H.264 `yuv420p`) and `.gif` (`<= maxGifWidthPx` wide) via `ffmpeg`
 * into [evidenceDir].
 */
suspend fun record(
    window: ComposeWindow,
    name: String,
    fps: Int = 20,
    evidenceDir: File = QaPaths.evidenceDir(),
    worker: String = QaPaths.resolveWorker(),
    qaRoot: File = QaPaths.qaRoot(),
    maxGifWidthPx: Int = 960,
    block: suspend () -> Unit,
): QaRecording {
    require(fps in 1..60) { "fps must be in 1..60 (got $fps)" }
    val stem = name
        .removeSuffix(".gif")
        .removeSuffix(".GIF")
        .removeSuffix(".mp4")
        .removeSuffix(".MP4")
    require(stem.isNotBlank()) { "Recording name must not be blank" }

    evidenceDir.mkdirs()
    val mp4File = File(evidenceDir, "$stem.mp4")
    val gifFile = File(evidenceDir, "$stem.gif")

    // Prefer Spectre's native ScreenCaptureKit AutoRecorder (zero AWT-EDT overhead, 60fps hardware
    // window capture with the macOS purple semaphore indicator) whenever UIElement accessory mode is off.
    if (!sckUnavailableInJvm && !System.getProperty("apple.awt.UIElement").equals("true", ignoreCase = true)) {
        val sckRecording = runCatching {
            recordWithSpectreScreenCaptureKit(
                window = window,
                name = stem,
                fps = fps,
                mp4File = mp4File,
                gifFile = gifFile,
                worker = worker,
                qaRoot = qaRoot,
                maxGifWidthPx = maxGifWidthPx,
                block = block,
            )
        }.onFailure { err ->
            sckUnavailableInJvm = true
            if (mp4File.exists() && mp4File.length() == 0L) {
                mp4File.delete()
            }
            System.err.println("Spectre ScreenCaptureKit recording unavailable (${err.message}); falling back to SkiaLayer capture")
        }.getOrNull()
        if (sckRecording != null) return sckRecording
    }

    // Real-time SkiaLayer -> ffmpeg pipe encoder: EDT only calls layer.screenshot() (~3-8 ms),
    // pixel readback and H.264 encoding run completely off-EDT on Dispatchers.IO with zero giant
    // rawvideo temp files and wall-clock-accurate CFR timestamps.
    val initialBitmap = captureSkiaBitmap(window = window, settleDelayMs = 16L)
    val width = initialBitmap.width
    val height = initialBitmap.height
    val rgbaInfo = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
    val rowBytes = width * 4

    val ffmpegCmd = listOf(
        resolveFfmpegBinary(),
        "-hide_banner",
        "-loglevel", "error",
        "-y",
        "-use_wallclock_as_timestamps", "1",
        "-f", "rawvideo",
        "-pix_fmt", "rgba",
        "-video_size", "${width}x${height}",
        "-i", "pipe:0",
        "-vf", "scale='min(1920,iw)':-2:flags=fast_bilinear,scale=trunc(iw/2)*2:trunc(ih/2)*2",
        "-fps_mode", "cfr",
        "-r", fps.toString(),
        "-c:v", "libx264",
        "-preset", "veryfast",
        "-crf", "19",
        "-pix_fmt", "yuv420p",
        "-movflags", "+faststart",
        mp4File.absolutePath,
    )
    val ffmpegProc = withContext(Dispatchers.IO) {
        ProcessBuilder(ffmpegCmd).redirectErrorStream(true).start()
    }
    val bgScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val ffmpegOutputBuilder = StringBuilder()
    val stderrDrainJob = bgScope.launch {
        runCatching {
            ffmpegProc.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                ffmpegOutputBuilder.append(reader.readText())
            }
        }
    }

    val frameChannel = Channel<Bitmap>(
        capacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped ->
            runCatching {
                Reference.reachabilityFence(dropped)
                dropped.close()
            }
        },
    )
    var writtenFrames = 0
    var lastBytes: ByteArray? = null
    val writerJob = bgScope.launch {
        val out = ffmpegProc.outputStream
        try {
            for (bitmap in frameChannel) {
                val bytes = try {
                    if (bitmap.width == width && bitmap.height == height) {
                        bitmap.readPixels(rgbaInfo, rowBytes, 0, 0)
                    } else {
                        null
                    }
                } finally {
                    Reference.reachabilityFence(bitmap)
                    bitmap.close()
                }
                if (bytes != null) {
                    lastBytes = bytes
                    out.write(bytes)
                    writtenFrames++
                }
            }
            if (writtenFrames == 1) {
                // Duplicate single frame so short blocks still encode a valid stream.
                lastBytes?.let {
                    out.write(it)
                    writtenFrames++
                }
            }
            out.flush()
        } catch (_: Throwable) {
            // If block failed or ffmpeg exited early, remaining queued bitmaps are closed below.
        } finally {
            runCatching { out.close() }
        }
    }

    frameChannel.send(initialBitmap)
    val startNanos = System.nanoTime()

    val captureFps = fps.coerceAtMost(18)
    val samplerScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val samplerJob = samplerScope.launch {
        val minPeriodMs = (1_000L / captureFps).coerceAtLeast(50L)
        while (isActive) {
            val captureStartNs = System.nanoTime()
            val captured = runCatching {
                runOnEdt {
                    if (window.isDisplayable && window.isShowing) {
                        findSkiaLayer(window)?.screenshot()
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (captured != null) {
                val result = frameChannel.trySend(captured)
                if (!result.isSuccess) {
                    runCatching {
                        Reference.reachabilityFence(captured)
                        captured.close()
                    }
                }
            }
            val captureElapsedMs = (System.nanoTime() - captureStartNs) / 1_000_000L
            // Always yield EDT breathing room >= capture cost (and >= 45 ms) so synthetic
            // pointer drags and <= 420 ms double-clicks never starve the AWT EDT.
            val yieldMs = maxOf(minPeriodMs - captureElapsedMs, captureElapsedMs, 45L)
            delay(yieldMs)
        }
    }

    var blockFailure: Throwable? = null
    try {
        block()
    } catch (t: Throwable) {
        blockFailure = t
    } finally {
        samplerJob.cancel()
        samplerJob.join()
        samplerScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    if (blockFailure != null) {
        frameChannel.close()
        writerJob.join()
        runCatching { ffmpegProc.destroyForcibly() }
        stderrDrainJob.join()
        bgScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        throw blockFailure
    }

    runCatching {
        runOnEdt {
            if (window.isDisplayable && window.isShowing) findSkiaLayer(window)?.screenshot() else null
        }
    }.getOrNull()?.let { frameChannel.send(it) }
    frameChannel.close()
    writerJob.join()
    val exit = withContext(Dispatchers.IO) { ffmpegProc.waitFor() }
    stderrDrainJob.join()
    bgScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    check(exit == 0) {
        "ffmpeg pipe exited with code $exit:\n$ffmpegOutputBuilder"
    }

    val elapsedSeconds = ((System.nanoTime() - startNanos) / 1_000_000_000.0)
        .coerceAtLeast(1.0 / fps)
    val effectiveFps = if (writtenFrames >= 3) {
        ((writtenFrames - 1) / elapsedSeconds).coerceIn(1.0, fps.toDouble())
    } else {
        fps.toDouble()
    }

    withContext(Dispatchers.IO) {
        runFfmpeg(
            "-y",
            "-i", mp4File.absolutePath,
            "-vf", "fps=${fps.coerceAtMost(15)},scale='min($maxGifWidthPx,iw)':-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle",
            "-loop", "0",
            gifFile.absolutePath,
        )
    }

    check(mp4File.isFile && mp4File.length() > 0L) { "MP4 output missing or empty: $mp4File" }
    check(gifFile.isFile && gifFile.length() > 0L) { "GIF output missing or empty: $gifFile" }

    return QaRecording(
        name = stem,
        mp4 = mp4File,
        gif = gifFile,
        mp4EvidencePath = QaPaths.toEvidenceRelativePath(mp4File, worker = worker, qaRoot = qaRoot),
        gifEvidencePath = QaPaths.toEvidenceRelativePath(gifFile, worker = worker, qaRoot = qaRoot),
        frameCount = writtenFrames,
        effectiveFps = effectiveFps,
    )
}

private suspend fun captureSkiaBitmap(
    window: ComposeWindow,
    settleDelayMs: Long = 16L,
): Bitmap {
    if (settleDelayMs > 0L) delay(settleDelayMs)
    repeat(6) { attempt ->
        val captured = runOnEdt {
            if (window.isDisplayable && window.isShowing) findSkiaLayer(window)?.screenshot() else null
        }
        if (captured != null) return captured
        if (attempt < 5) delay(30L)
    }
    error("No SkiaLayer bitmap available for window '${window.title}'")
}

private suspend fun recordWithSpectreScreenCaptureKit(
    window: ComposeWindow,
    name: String,
    fps: Int,
    mp4File: File,
    gifFile: File,
    worker: String,
    qaRoot: File,
    maxGifWidthPx: Int,
    block: suspend () -> Unit,
): QaRecording {
    val recorder = AutoRecorder()
    val effectiveFps = fps.coerceIn(1, 60)
    val options = RecordingOptions(frameRate = effectiveFps, captureCursor = false)
    val nudgeScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val nudgeIntervalMs = (1_000L / effectiveFps).coerceAtLeast(16L)
    val redrawNudgeJob = nudgeScope.launch {
        while (isActive) {
            EventQueue.invokeLater {
                if (window.isDisplayable && window.isShowing) {
                    window.repaint()
                    findSkiaLayer(window)?.needRender()
                }
            }
            delay(nudgeIntervalMs)
        }
    }

    val startNanos = System.nanoTime()
    var blockFailure: Throwable? = null
    try {
        val handle = withContext(Dispatchers.IO) {
            recorder.startWindow(
                window = window.asTitledWindow(),
                output = mp4File.toPath(),
                options = options,
            )
        }
        try {
            block()
        } catch (t: Throwable) {
            blockFailure = t
        } finally {
            withContext(Dispatchers.IO) {
                runCatching { handle.stop() }
            }
        }
    } finally {
        redrawNudgeJob.cancel()
        redrawNudgeJob.join()
        nudgeScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }
    if (blockFailure != null) throw blockFailure

    check(mp4File.isFile && mp4File.length() > 0L) {
        "Spectre ScreenCaptureKit MP4 missing or empty: $mp4File"
    }
    withContext(Dispatchers.IO) {
        runFfmpeg(
            "-y",
            "-i", mp4File.absolutePath,
            "-vf", "fps=${effectiveFps.coerceAtMost(15)},scale='min($maxGifWidthPx,iw)':-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle",
            "-loop", "0",
            gifFile.absolutePath,
        )
    }
    check(gifFile.isFile && gifFile.length() > 0L) {
        "GIF output missing or empty: $gifFile"
    }
    val elapsedSeconds = ((System.nanoTime() - startNanos) / 1_000_000_000.0).coerceAtLeast(0.1)
    val approxFrames = (elapsedSeconds * effectiveFps).toInt().coerceAtLeast(1)
    return QaRecording(
        name = name,
        mp4 = mp4File,
        gif = gifFile,
        mp4EvidencePath = QaPaths.toEvidenceRelativePath(mp4File, worker = worker, qaRoot = qaRoot),
        gifEvidencePath = QaPaths.toEvidenceRelativePath(gifFile, worker = worker, qaRoot = qaRoot),
        frameCount = approxFrames,
        effectiveFps = effectiveFps.toDouble(),
    )
}

internal fun resolveFfmpegBinary(): String {
    System.getenv("FFMPEG_BIN")?.takeIf { it.isNotBlank() && File(it).canExecute() }?.let { return it }
    val candidates = buildList {
        System.getenv("PATH")
            ?.split(File.pathSeparator)
            ?.filter { it.isNotBlank() }
            ?.forEach { dir -> add(File(dir, "ffmpeg").absolutePath) }
        add("/opt/homebrew/bin/ffmpeg")
        add("/usr/local/bin/ffmpeg")
        add("/usr/bin/ffmpeg")
    }
    return candidates.firstOrNull { File(it).canExecute() } ?: "ffmpeg"
}

internal fun runFfmpeg(vararg args: String) {
    val command = buildList {
        add(resolveFfmpegBinary())
        add("-hide_banner")
        add("-loglevel")
        add("error")
        addAll(args)
    }
    val proc = ProcessBuilder(command)
        .redirectErrorStream(true)
        .start()
    val output = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
    val exit = proc.waitFor()
    check(exit == 0) {
        "ffmpeg exited with code $exit for command ${command.joinToString(" ")}:\n$output"
    }
}

/**
 * Appends a single JSON line to `$QA/findings/<worker>.jsonl` conforming to the shared QA schema.
 * If [id] is omitted, assigns the next sequential `F-<worker>-NNN` ID in [findingsFile].
 */
fun finding(
    title: String,
    area: String,
    type: String,
    severity: String,
    steps: List<String>,
    expected: String,
    actual: String,
    evidence: List<String> = emptyList(),
    repro: String = QaRepro.Always.wireName,
    confidence: String = QaConfidence.High.wireName,
    notes: String = "",
    id: String? = null,
    seeAlso: List<String>? = null,
    worker: String = QaPaths.resolveWorker(),
    qaRoot: File = QaPaths.qaRoot(),
    findingsFile: File = QaPaths.findingsFile(worker = worker, qaRoot = qaRoot),
): QaFinding {
    require(title.isNotBlank()) { "Finding title must not be blank" }
    require(area in validAreas) { "Invalid area '$area'; expected one of $validAreas" }
    require(type in validTypes) { "Invalid type '$type'; expected one of $validTypes" }
    require(severity in validSeverities) { "Invalid severity '$severity'; expected one of $validSeverities" }
    require(repro in validRepros) { "Invalid repro '$repro'; expected one of $validRepros" }
    require(confidence in validConfidences) { "Invalid confidence '$confidence'; expected one of $validConfidences" }

    val normalizedEvidence = evidence.map {
        QaPaths.normalizeEvidenceEntry(it, worker = worker, qaRoot = qaRoot)
    }

    return synchronized(findingFileLock) {
        findingsFile.parentFile?.mkdirs()
        val resolvedId = id?.takeIf { it.isNotBlank() } ?: nextFindingId(worker, findingsFile)
        val entry = QaFinding(
            id = resolvedId,
            title = title,
            area = area,
            type = type,
            severity = severity,
            steps = steps,
            expected = expected,
            actual = actual,
            evidence = normalizedEvidence,
            repro = repro,
            confidence = confidence,
            notes = notes,
            reporter = worker,
            timestamp = Instant.now().toString(),
            seeAlso = seeAlso?.takeIf { it.isNotEmpty() },
        )
        val line = findingJson.encodeToString(QaFinding.serializer(), entry) + "\n"
        Files.writeString(
            findingsFile.toPath(),
            line,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
        entry
    }
}

/** Type-safe overload of [finding] using QA schema enums. */
fun finding(
    title: String,
    area: QaArea,
    type: QaFindingType,
    severity: QaSeverity,
    steps: List<String>,
    expected: String,
    actual: String,
    evidence: List<String> = emptyList(),
    repro: QaRepro = QaRepro.Always,
    confidence: QaConfidence = QaConfidence.High,
    notes: String = "",
    id: String? = null,
    seeAlso: List<String>? = null,
    worker: String = QaPaths.resolveWorker(),
    qaRoot: File = QaPaths.qaRoot(),
    findingsFile: File = QaPaths.findingsFile(worker = worker, qaRoot = qaRoot),
): QaFinding = finding(
    title = title,
    area = area.wireName,
    type = type.wireName,
    severity = severity.wireName,
    steps = steps,
    expected = expected,
    actual = actual,
    evidence = evidence,
    repro = repro.wireName,
    confidence = confidence.wireName,
    notes = notes,
    id = id,
    seeAlso = seeAlso,
    worker = worker,
    qaRoot = qaRoot,
    findingsFile = findingsFile,
)

private fun nextFindingId(worker: String, findingsFile: File): String {
    if (!findingsFile.isFile) return "F-$worker-001"
    val prefix = "F-$worker-"
    val maxExisting = findingsFile.useLines { lines ->
        lines.mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            runCatching { findingJson.decodeFromString(QaFinding.serializer(), trimmed) }
                .getOrNull()
                ?.id
                ?.takeIf { it.startsWith(prefix) }
                ?.removePrefix(prefix)
                ?.takeWhile { it.isDigit() }
                ?.toIntOrNull()
        }.maxOrNull() ?: 0
    }
    return "F-$worker-${(maxExisting + 1).toString().padStart(3, '0')}"
}

fun BufferedImage.cropTop(bottomPx: Int): BufferedImage =
    getSubimage(0, 0, width, bottomPx.coerceIn(1, height))

/** Fraction of pixels whose RGB channels differ by more than [channelTolerance] (default ~6%). */
fun differingFraction(
    a: BufferedImage,
    b: BufferedImage,
    channelTolerance: Int = 16,
): Double {
    require(a.width == b.width && a.height == b.height) {
        "Image sizes differ: ${a.width}x${a.height} vs ${b.width}x${b.height}"
    }
    var differing = 0
    for (y in 0 until a.height) {
        for (x in 0 until a.width) {
            val p = a.getRGB(x, y)
            val q = b.getRGB(x, y)
            val d = maxOf(
                abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)),
                abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)),
                abs((p and 0xFF) - (q and 0xFF)),
            )
            if (d > channelTolerance) differing++
        }
    }
    return differing.toDouble() / (a.width * a.height)
}
