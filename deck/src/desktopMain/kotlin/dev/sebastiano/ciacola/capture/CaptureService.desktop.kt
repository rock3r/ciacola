package dev.sebastiano.ciacola.capture

import dev.bnorm.storyboard.easel.export.FfmpegVideoFrameSink
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.bnorm.storyboard.easel.export.requireFfmpeg
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.decks.DeckAgentCli
import dev.sebastiano.ciacola.decks.DeckFileWrites
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.StagePickUnsupportedException
import dev.sebastiano.ciacola.document.render.StagePicker
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.timeline.DocumentTimelinePlannerCache
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import kotlinx.coroutines.runBlocking

private const val MAX_VIDEO_FRAMES = 18_000
private const val MAX_FPS = 120

/** A [CaptureRequest] that cannot be served, with a message for the caller. */
class CaptureException(message: String) : IllegalArgumentException(message)

/**
 * Runs [CaptureRequest]s: renders still frames, contact sheets, motion strips and video clips of a deck
 * headlessly and returns a [CaptureResult] with the absolute path of every file.
 *
 * The service keeps no state between calls. Each call loads the deck, builds its own renderer
 * and closes it. Call it from any thread except the AWT event thread.
 */
class CaptureService(
    /** Throws an [IOException] that says what to do when ffmpeg cannot run. Only a request with videos needs it. */
    private val checkFfmpeg: suspend () -> Unit = { requireFfmpeg() },
    private val sinkFactory: (path: Path, width: Int, height: Int, fps: Int) -> VideoFrameSink = ::FfmpegVideoFrameSink,
) {

    fun capture(request: CaptureRequest): CaptureResult {
        val startNanos = System.nanoTime()
        validate(request)
        val resolved = runCatching { DeckAgentCli.resolveAndDecodeDeck(request.deck, request.decksDir) }
            .getOrElse { throw CaptureException(it.message ?: "Could not load deck '${request.deck}'") }
        val doc = when (val dec = resolved.decodeResult) {
            is DeckDecodeResult.Success -> dec.document
            is DeckDecodeResult.ReadOnlyNewerFormat -> throw CaptureException(dec.message)
            is DeckDecodeResult.Failure -> throw CaptureException(
                "Deck '${request.deck}' has errors:\n" +
                    dec.errors.joinToString("\n") { "  [${it.severity}] ${it.code} @ ${it.address}: ${it.message}" },
            )
        }
        val size = request.frameSize(doc.stage)
        for (s in request.sheets) s.problem(size)?.let { throw CaptureException(it) }
        val slides = doc.slides.filterNot { it.skipped }
        if (slides.isEmpty()) throw CaptureException("Deck '${doc.id}' has no slides that are not skipped")
        val themeName = request.theme?.let { theme ->
            runCatching { DeckAgentCli.resolveValidatedTheme(doc, theme) }
                .getOrElse { throw CaptureException(it.message ?: "Unknown theme '$theme'") }
        } ?: DocumentThemeResolver.resolveActiveThemeName(doc)

        val documentTimeline = DocumentTimelinePlannerCache().buildSnapshot(
            document = doc,
            themeName = themeName,
            specimens = resolved.entry.specimens,
        )
        val timeline = CaptureTimeline(documentTimeline.snapshot)
        val planner = CapturePlanner(doc, slides, timeline)
        val plan = try {
            request.loopSeams?.slide?.let(planner::sceneIndexOf)
            planner.plan(request)
        } catch (e: IllegalArgumentException) {
            throw e as? CaptureException ?: CaptureException(e.message ?: "The request does not fit this deck")
        }

        if (plan.clips.isNotEmpty()) {
            try {
                runBlocking { checkFfmpeg() }
            } catch (e: IOException) {
                throw CaptureException(e.message ?: "ffmpeg does not work")
            }
        }

        val outDir = (request.outDir?.let { Path.of(it) } ?: Files.createTempDirectory("ciacola-capture"))
            .toAbsolutePath().normalize()
        DeckFileWrites.folderProblem(outDir)?.let { throw CaptureException("Cannot write to the output folder: $it") }
        Files.createDirectories(outDir)
        val manifest = outDir.resolve("capture.json")
        // An earlier capture's summary would describe a mix of old and new files if this one stops halfway.
        Files.deleteIfExists(manifest)

        fun storyboard(document: DeckDocument, stage: StageFrame, loopOriginMs: (String, PlannedFrame) -> Long?) = DeckAgentCli.buildHeadlessStoryboard(
            entry = resolved.entry,
            source = resolved.source,
            document = document,
            themeName = themeName,
            forVideo = true,
            decksDir = resolved.decksDir,
            loopOriginMillis = { loopId, _ -> stage.frame?.let { loopOriginMs(loopId, it) } },
            // A simulation shows the frame Studio shows at this moment, whatever was captured before.
            // It runs on while a loop video holds the stage, but never before the stage position.
            playheadSlideTiming = { slideId ->
                stage.frame?.let { frame ->
                    documentTimeline.playheadSlideTiming(slideId, maxOf(frame.moment.timeMs.toLong(), frame.clockMs).toInt())
                }
            },
            // The looping builds of a beat count from the moment it came to rest, whatever was captured before.
            heldRestOriginMillis = { stage.frame?.mountClockMs },
        )
        val files = ArrayList<CaptureFile>()
        val picker = if (plan.stills.any { it.pick != null }) StagePicker() else null
        // The frame being rendered. Loop origins key on its stage position, so they stay fixed
        // while the frame's loop clock runs past the slide on stage.
        val stage = StageFrame()
        CaptureRenderer(storyboard(doc, stage) { loopId, frame -> timeline.loopOriginMs(loopId, frame) }, size.width, size.height, picker).use { renderer ->
            for (still in plan.stills) {
                val path = outDir.resolve(still.fileName)
                stage.frame = still.frame
                val rgba = renderer.captureRgba(still.frame)
                val pick = try {
                    still.pick?.let { renderer.pick(it, rgba) }
                } catch (e: StagePickUnsupportedException) {
                    throw CaptureException(e.message ?: "Could not pick at ${still.frame.moment.timeMs} ms")
                }
                Files.write(path, renderer.encodePng(rgba))
                files += CaptureFile(kind = "png", path = path.toString(), start = still.frame.moment, pick = pick, pixelHash = sha256Hex(rgba))
            }
            for (sheet in plan.sheets) {
                val path = outDir.resolve(sheet.fileName)
                ContactSheet(sheet.layout).use { canvas ->
                    sheet.frames.forEachIndexed { i, frame ->
                        stage.frame = frame
                        canvas.place(i, renderer.captureRgba(frame), renderer.width, renderer.height, sheetLabel(frame.moment))
                    }
                    Files.write(path, canvas.encodePng())
                }
                files += CaptureFile(
                    kind = "png",
                    path = path.toString(),
                    start = sheet.frames.first().moment,
                    end = sheet.frames.last().moment,
                    sheet = sheet.info(),
                )
            }
            for (strip in plan.strips) {
                val path = outDir.resolve(strip.fileName)
                val png = strip.encodePng { frame ->
                    stage.frame = frame
                    renderer.captureRgba(frame)
                }
                Files.write(path, png)
                files += CaptureFile(
                    kind = "png",
                    path = path.toString(),
                    start = strip.frames.first().moment,
                    end = strip.frames.last().moment,
                    strip = strip.info(),
                )
            }
            for (clip in plan.clips) {
                val path = outDir.resolve(clip.fileName)
                writeClip(renderer, stage, clip, path)
                files += CaptureFile(
                    kind = "mp4",
                    path = path.toString(),
                    start = clip.frames.first().moment,
                    end = clip.frames.last().moment,
                    fps = clip.fps,
                    frameCount = clip.frames.size,
                )
            }
        }

        val loopSeams = request.loopSeams?.let {
            LoopSeamCheck(doc, slides, documentTimeline, timeline, planner, size.width, size.height, ::storyboard).run(it, outDir)
        }

        val result = CaptureResult(
            deckId = doc.id,
            theme = themeName,
            width = size.width,
            height = size.height,
            outDir = outDir.toString(),
            manifest = manifest.toString(),
            timelineDurationMs = timeline.totalDurationMs,
            files = files,
            loopSeams = loopSeams,
        )
        Files.writeString(manifest, CaptureJson.encodeResult(result) + "\n", StandardCharsets.UTF_8)
        CiacolaLoggers.Export.info(
            "Captured {} stills, {} contact sheets, {} motion strips and {} clips of deck {} at {}x{} to {} in {} ms",
            plan.stills.size,
            plan.sheets.size,
            plan.strips.size,
            plan.clips.size,
            doc.id,
            size.width,
            size.height,
            outDir,
            CiacolaLoggers.elapsedMs(startNanos),
        )
        return result
    }

    private fun writeClip(renderer: CaptureRenderer, stage: StageFrame, clip: PlannedClip, path: Path) {
        val sink = try {
            sinkFactory(path, renderer.width, renderer.height, clip.fps)
        } catch (e: IOException) {
            throw CaptureException(clipStartError(e))
        }
        var finished = false
        try {
            for (frame in clip.frames) {
                stage.frame = frame
                val rgba = renderer.captureRgba(frame)
                blendOverBlack(rgba)
                runBlocking { sink.writeFrame(rgba) }
            }
            runBlocking { sink.finish() }
            finished = true
        } finally {
            if (!finished) sink.abort()
        }
    }

    private fun validate(request: CaptureRequest) {
        fun check(ok: Boolean, message: () -> String) {
            if (!ok) throw CaptureException(message())
        }
        check(request.deck.isNotBlank()) { "The request names no deck" }
        request.givenSize?.let { check(it.width > 0 && it.height > 0) { "Size must be positive, got ${it.width}x${it.height}" } }
        val targets = listOf(request.frames, request.videos, request.sheets, request.strips)
        check(targets.any { it.isNotEmpty() } || request.loopSeams != null) {
            "The request asks for no frames, no contact sheets, no motion strips, no videos and no loop check"
        }
        for (s in request.sheets) s.problem(request.givenSize)?.let { throw CaptureException(it) }
        for (s in request.strips) s.problem()?.let { throw CaptureException(it) }
        for (f in request.frames) {
            check((f.timeMs != null) != (f.slide != null)) { "Give each frame either a slide or a deck time, not both or neither" }
            check(f.timeMs == null || (f.beat == null && f.atMs == null)) { "A beat or offset needs a slide, not a deck time" }
            check(f.timeMs == null || f.timeMs >= 0) { "Deck time must be 0 or more, got ${f.timeMs}" }
            check(f.atMs == null || f.atMs >= 0) { "The offset into a transition must be 0 or more, got ${f.atMs}" }
            check(f.loopMs == null || f.loopMs >= 0) { "Loop time must be 0 or more, got ${f.loopMs}" }
        }
        for (v in request.videos) {
            val forms = listOf(v.from != null || v.to != null, v.fromMs != null || v.toMs != null, v.loopAt != null)
            check(forms.count { it } == 1) { "Give each video exactly one of: from/to, fromMs/toMs, or loopAt" }
            check(v.fps in 1..MAX_FPS) { "fps must be between 1 and $MAX_FPS, got ${v.fps}" }
            if (forms[0]) check(v.from != null && v.to != null) { "A beat range needs both from and to" }
            if (forms[1]) check(v.fromMs != null && v.toMs != null) { "A time range needs both fromMs and toMs" }
            if (forms[2]) check((v.loopDurationMs ?: 0) > 0) { "A loop video needs a positive loopDurationMs" }
            check(v.loopDurationMs == null || forms[2]) { "loopDurationMs only works with loopAt" }
        }
    }

    internal companion object {
        const val MAX_FRAMES: Int = MAX_VIDEO_FRAMES
    }
}

/**
 * One frame to render: where to seek, the deck clock while the scene mounts ([mountClockMs]) and
 * when the frame is taken ([clockMs]). Loops count from their Timeline origin on that clock.
 */
/** The frame being rendered; read on the render thread. */
internal class StageFrame {
    @Volatile var frame: PlannedFrame? = null
}

internal data class PlannedFrame(
    val seek: CaptureSeek,
    val mountClockMs: Long,
    val clockMs: Long,
    val moment: CaptureMoment,
)

internal data class PlannedStill(val fileName: String, val frame: PlannedFrame, val pick: PickPoint? = null)

internal data class PlannedClip(val fileName: String, val fps: Int, val frames: List<PlannedFrame>)

internal data class CapturePlan(
    val stills: List<PlannedStill>,
    val clips: List<PlannedClip>,
    val sheets: List<PlannedSheet>,
    val strips: List<PlannedStrip>,
)

/** Turns a [CaptureRequest] into exact deck times, seeks and file names, without rendering. */
internal class CapturePlanner(
    private val document: DeckDocument,
    private val slides: List<SlideSpec>,
    private val timeline: CaptureTimeline,
) {
    fun plan(request: CaptureRequest): CapturePlan {
        val stills = request.frames.mapIndexed { i, target ->
            target.pick?.problem(document.stage)?.let { throw CaptureException(it) }
            val timeMs = target.timeMs ?: timeline.timeMsFor(sceneIndexOf(target.slide!!), target.beat ?: 0, target.atMs)
            val frame = frameAt(timeMs, loopOverride = target.loopMs)
            val m = frame.moment
            val loopPart = if (target.loopMs != null) "-loop${m.loopMs}ms" else ""
            val name = String.format(Locale.US, "frame-%02d-%s-b%d-%dms%s.png", i + 1, safe(m.slideId), m.beat, m.timeMs, loopPart)
            PlannedStill(name, frame, target.pick)
        }
        val clips = request.videos.mapIndexed { i, v -> planClip(i, v) }
        val sheets = request.sheets.mapIndexed { i, s -> planSheet(i, s, request) }
        val strips = request.strips.mapIndexed { i, s -> planStrip(i, s, request) }
        return CapturePlan(stills, clips, sheets, strips)
    }

    private fun planSheet(i: Int, target: SheetTarget, request: CaptureRequest): PlannedSheet {
        val times: List<Int>
        val part: String
        if (target.aroundMs != null) {
            times = SheetTimes.around(target.aroundMs, target.spanMs, target.tiles, timeline.totalDurationMs)
            part = "around-${target.aroundMs}ms"
        } else {
            val (range, name) = beatPart(target.slide!!, target.beat ?: 0, target.part)
            times = SheetTimes.spread(range.first, range.last, target.tiles)
            part = name
        }
        val name = String.format(Locale.US, "sheet-%02d-%s.png", i + 1, part)
        val size = request.frameSize(document.stage)
        return PlannedSheet(name, SheetLayout(times.size, target.tileWidth, size.width, size.height), times.map { frameAt(it) })
    }

    private fun planStrip(i: Int, target: StripTarget, request: CaptureRequest): PlannedStrip {
        target.line.problem(document.stage)?.let { throw CaptureException(it) }
        val totalMs = timeline.totalDurationMs
        val times: IntProgression
        val part: String
        if (target.aroundMs != null) {
            times = StripTimes.around(target.aroundMs, target.spanMs, target.stepMs, totalMs)
            part = "around-${target.aroundMs}ms"
        } else {
            val (range, name) = beatPart(target.slide!!, target.beat ?: 0, target.part)
            times = if (target.part == SheetPart.Transition) {
                StripTimes.transition(range, target.stepMs, totalMs)
            } else {
                StripTimes.within(range, target.stepMs)
            }
            part = name
        }
        val size = request.frameSize(document.stage)
        val sampler = StripSampler(target.line, document.stage, size.width, size.height)
        return PlannedStrip.plan(String.format(Locale.US, "strip-%02d-%s.png", i + 1, part), target, sampler, times) { frameAt(it) }
    }

    /** The deck times of a [part] of a beat, and its name in a file name. */
    private fun beatPart(slide: String, beat: Int, part: SheetPart?): Pair<IntRange, String> {
        val scene = sceneIndexOf(slide)
        val transition = part == SheetPart.Transition
        val range = if (transition) timeline.transitionRangeMs(scene, beat) else timeline.beatRangeMs(scene, beat)
        return range to "${safe(slides[scene].id)}-b$beat" + if (transition) "-transition" else ""
    }

    private fun planClip(i: Int, v: VideoTarget): PlannedClip {
        val frames: List<PlannedFrame>
        val name: String
        if (v.loopAt != null) {
            val timeMs = timeline.timeMsFor(sceneIndexOf(v.loopAt.slide), v.loopAt.beat)
            val count = frameCount(v.loopDurationMs!!, v.fps)
            // The stage holds still while the deck clock, and so every loop, keeps running.
            frames = List(count) { k -> frameAt(timeMs, clockOffsetMs = k * 1_000L / v.fps) }
            name = String.format(
                Locale.US, "clip-%02d-%s-b%d-loop-%dms.mp4", i + 1, safe(frames[0].moment.slideId), v.loopAt.beat, v.loopDurationMs,
            )
        } else {
            val fromMs = v.fromMs ?: timeline.timeMsFor(sceneIndexOf(v.from!!.slide), v.from.beat)
            if (fromMs >= timeline.totalDurationMs) {
                throw CaptureException("$fromMs ms is not before the end of the deck (${timeline.totalDurationMs} ms)")
            }
            val toMs = (v.toMs ?: timeline.timeMsFor(sceneIndexOf(v.to!!.slide), v.to.beat))
                .coerceAtMost(timeline.totalDurationMs)
            if (fromMs < 0 || toMs <= fromMs) {
                throw CaptureException("A video must end after it starts (from $fromMs ms to $toMs ms)")
            }
            // Frames every 1/fps from fromMs, plus a last frame exactly at toMs.
            val steps = frameCount(toMs - fromMs, v.fps, roundUp = true)
            frames = List(steps) { k -> frameAt(fromMs + (k * 1_000L / v.fps).toInt()) } + frameAt(toMs)
            name = String.format(
                Locale.US, "clip-%02d-%s-b%d-%dms-to-%dms.mp4",
                i + 1, safe(frames[0].moment.slideId), frames[0].moment.beat, fromMs, toMs,
            )
        }
        return PlannedClip(name, v.fps, frames)
    }

    private fun frameCount(durationMs: Int, fps: Int, roundUp: Boolean = false): Int {
        val scaled = durationMs.toLong() * fps
        val count = (if (roundUp) (scaled + 999L) / 1_000L else scaled / 1_000L).toInt().coerceAtLeast(1)
        if (count > CaptureService.MAX_FRAMES) {
            throw CaptureException("A video can have at most ${CaptureService.MAX_FRAMES} frames, this one needs $count")
        }
        return count
    }

    /**
     * The frame at deck time [timeMs]. The deck clock that drives loops is [timeMs] plus
     * [clockOffsetMs], or, with [loopOverride], that long after the shown slide started.
     */
    fun frameAt(timeMs: Int, loopOverride: Long? = null, clockOffsetMs: Long = 0L): PlannedFrame {
        val loc = timeline.locate(timeMs)
        val slide = slides[loc.sceneIndex]
        val clockMs = if (loopOverride != null) {
            timeline.slideStartMs(loc.sceneIndex) + loopOverride
        } else {
            loc.timeMs + clockOffsetMs
        }
        // Mount on the clock value where the beat came to rest, so loops that only play while a
        // beat is held count from then. In a transition, mount on the frame's own time.
        val restEntryMs = if (loc.inTransition) loc.timeMs.toLong() else timeline.timeMsFor(loc.sceneIndex, loc.beat).toLong()
        val moment = CaptureMoment(
            slideNumber = loc.sceneIndex + 1,
            slideId = slide.id,
            beat = loc.beat,
            phase = if (loc.inTransition) "transition" else "rest",
            atMs = loc.atMs,
            transitionMs = loc.transitionMs,
            timeMs = loc.timeMs,
            loopMs = timeline.loopMsFor(clockMs, loc.sceneIndex),
        )
        return PlannedFrame(timeline.seekFor(loc.timeMs), minOf(restEntryMs, clockMs), clockMs, moment)
    }

    /** Scene index of a slide given by ID, or by 1-based number among non-skipped slides. */
    fun sceneIndexOf(slide: String): Int {
        val trimmed = slide.trim()
        val byId = slides.indexOfFirst { it.id == trimmed }
        if (byId >= 0) return byId
        val number = trimmed.toIntOrNull()
        if (number != null && number in 1..slides.size) return number - 1
        if (document.slides.any { it.id == trimmed && it.skipped }) {
            throw CaptureException("Slide '$trimmed' is skipped, so it is not on the Timeline")
        }
        throw CaptureException("Unknown slide '$trimmed'. Use a slide ID or a number from 1 to ${slides.size}")
    }

    fun safe(id: String): String = id.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
}

/**
 * Draws the pixels of [rgba] (colours not multiplied by alpha) over black, in place. A video has no
 * transparency: ffmpeg drops the alpha, and a see-through pixel would show its full colour. Present
 * and `export-video` show black behind a slide with a see-through background.
 */
private fun blendOverBlack(rgba: ByteArray) {
    for (pixel in rgba.indices step 4) {
        val alpha = rgba[pixel + 3].toInt() and 0xFF
        if (alpha == 0xFF) continue
        for (channel in pixel until pixel + 3) {
            rgba[channel] = (((rgba[channel].toInt() and 0xFF) * alpha + 127) / 255).toByte()
        }
        rgba[pixel + 3] = 0xFF.toByte()
    }
}

private fun sha256Hex(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

/** Why an MP4 could not be started, for example because its files could not be created. */
internal fun clipStartError(error: IOException): String =
    "The MP4 could not be created: ${error::class.simpleName} ${error.message.orEmpty()}".trim()
