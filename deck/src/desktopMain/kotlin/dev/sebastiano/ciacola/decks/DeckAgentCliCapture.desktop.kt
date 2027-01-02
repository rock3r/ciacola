package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.capture.CaptureJson
import dev.sebastiano.ciacola.capture.CaptureRequest
import dev.sebastiano.ciacola.capture.CaptureService
import dev.sebastiano.ciacola.capture.FrameTarget
import dev.sebastiano.ciacola.capture.LoopSeamTarget
import dev.sebastiano.ciacola.capture.SheetPart
import dev.sebastiano.ciacola.capture.SheetTarget
import dev.sebastiano.ciacola.capture.SlideBeat
import dev.sebastiano.ciacola.capture.StripTarget
import dev.sebastiano.ciacola.capture.VideoTarget
import dev.sebastiano.ciacola.capture.parsePickPoint
import dev.sebastiano.ciacola.capture.parseStripLine
import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.document.plainParserMessage
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.SerializationException

/**
 * Command-line front end for [CaptureService]: `--capture-frames`, `--capture-video` and
 * `--capture-request=<file.json>`. It only turns flags into a [CaptureRequest] and prints the
 * [dev.sebastiano.ciacola.capture.CaptureResult] as JSON on stdout. Errors go to stderr.
 */
internal object DeckAgentCliCapture {

    const val FRAMES_FLAG = "--capture-frames"
    const val VIDEO_FLAG = "--capture-video"
    const val REQUEST_PREFIX = "--capture-request="

    fun handles(args: Array<String>): Boolean =
        args.any { it == FRAMES_FLAG || it == VIDEO_FLAG || it.startsWith(REQUEST_PREFIX) }

    fun run(args: Array<String>, service: CaptureService = CaptureService()): Int {
        if ("--help" in args || "-h" in args) {
            printCaptureUsage(System.out)
            return 0
        }
        val request = runCatching { parseRequest(args) }.getOrElse { err ->
            System.err.println("Error: ${err.message}")
            printCaptureUsage(System.err)
            return 1
        }
        val result = runCatching { service.capture(request) }.getOrElse { err ->
            System.err.println("Error: ${err.message ?: err::class.simpleName}")
            return 1
        }
        val endMs = result.timelineDurationMs
        for (timeMs in request.frames.mapNotNull { it.timeMs }.distinct().filter { it > endMs }) {
            System.err.println("Warning: Deck time $timeMs ms is past the end of the deck ($endMs ms). The frame shows the last moment.")
        }
        println(CaptureJson.encodeResult(result))
        return 0
    }

    /** The error [run] reports for [args] before it captures anything, or null. */
    fun argumentError(args: Array<String>): String? =
        if ("--help" in args || "-h" in args) {
            null
        } else {
            runCatching { parseRequest(args) }.exceptionOrNull()?.let { it.message ?: it::class.simpleName }
        }

    /** Builds a [CaptureRequest] from command-line flags. */
    fun parseRequest(args: Array<String>): CaptureRequest {
        emptyOptionError(args)?.let(::error)
        val flags = LinkedHashMap<String, String>()
        var frames = false
        var video = false
        var loopSeams = false
        var requestFile: String? = null
        for (arg in args) {
            when {
                arg == FRAMES_FLAG -> frames = true
                arg == VIDEO_FLAG -> video = true
                arg.startsWith(REQUEST_PREFIX) -> requestFile = arg.removePrefix(REQUEST_PREFIX).trim()
                arg == LOOP_SEAMS_FLAG -> loopSeams = true
                arg == "--json" -> Unit // The capture modes always print JSON.
                arg.startsWith("--") && '=' in arg -> {
                    val name = arg.substring(2, arg.indexOf('='))
                    require(name in KNOWN_FLAGS) { "Unknown capture flag: $arg" }
                    flags[name] = arg.substringAfter('=').trim()
                }
                else -> error("Unknown capture flag: $arg")
            }
        }
        val modes = listOf(frames, video, requestFile != null).count { it }
        require(modes == 1) { "Use exactly one of $FRAMES_FLAG, $VIDEO_FLAG or $REQUEST_PREFIX<file.json>" }

        if (requestFile != null) {
            require(requestFile.isNotEmpty()) { "Missing path in $REQUEST_PREFIX<file.json>" }
            val path = Path.of(requestFile)
            val unused = flags.keys.map { "--$it" } + listOfNotNull(LOOP_SEAMS_FLAG.takeIf { loopSeams })
            require(unused.isEmpty()) {
                val verb = if (unused.size == 1) "does" else "do"
                "${unused.joinToString(" and ")} $verb not work with a request file. Set everything in the file."
            }
            require(Files.isRegularFile(path)) { "Request file not found: ${path.toAbsolutePath().normalize()}" }
            val text = readUtf8Text(path)
            val request = try {
                CaptureJson.decodeRequest(text)
            } catch (e: SerializationException) {
                throw IllegalArgumentException("Request file $path: ${plainParserMessage(e.message.orEmpty(), text)}", e)
            }
            return if (request.decksDir.isNullOrBlank()) request.copy(decksDir = configuredDecksDir()) else request
        }

        val deck = flags["deck"]?.takeIf { it.isNotEmpty() }
            ?: System.getProperty("ciacola.deck")?.trim()?.takeIf { it.isNotEmpty() }
            ?: error("Missing --deck=<id|path>${gradleHint("ciacola.deck=<id|path>")}")
        val dir = flags["dir"]?.takeIf { it.isNotEmpty() } ?: configuredDecksDir()
        val size = flags["size"]?.let(DeckAgentCli::parseSize)
        val base = CaptureRequest(
            deck = deck,
            decksDir = dir,
            width = size?.width,
            height = size?.height,
            theme = flags["theme"]?.takeIf { it.isNotEmpty() },
            outDir = flags["out"]?.takeIf { it.isNotEmpty() },
        )
        require(!loopSeams || !video) { "$LOOP_SEAMS_FLAG only works with $FRAMES_FLAG" }
        if (loopSeams) return base.copy(loopSeams = loopSeamTarget(flags))
        if (video) return base.copy(videos = listOf(videoTarget(flags)))
        stripTarget(flags)?.let { strip ->
            strip.problem()?.let { throw IllegalArgumentException(it) }
            return base.copy(strips = listOf(strip))
        }
        val sheet = sheetTarget(flags) ?: return base.copy(frames = frameTargets(flags))
        sheet.problem(size)?.let { throw IllegalArgumentException(it) }
        return base.copy(sheets = listOf(sheet))
    }

    /** The decks folder set with `-Dciacola.decks.dir`, for a capture that names none itself. */
    private fun configuredDecksDir(): String? =
        System.getProperty(DECKS_DIR_SYSTEM_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }

    private fun frameTargets(flags: Map<String, String>): List<FrameTarget> {
        for (name in VIDEO_ONLY_FLAGS) require(name !in flags) { "--$name only works with $VIDEO_FLAG" }
        val slide = flags["slide"]?.takeIf { it.isNotEmpty() }
        val beat = flags["beat"]?.let { parseNonNegative("beat", it) }
        val atMs = flags["at-ms"]?.let { parseList("at-ms", it) }
        val timeMs = flags["time-ms"]?.let { parseList("time-ms", it) }
        val loopMs = flags["loop-ms"]?.let { parseList("loop-ms", it) }
        val pick = flags["pick"]?.let(::parsePickPoint)
        require(slide != null || timeMs != null) { "Give --slide=<id|number> (with --beat and --at-ms) or --time-ms=<ms,...>" }
        require(slide != null || (beat == null && atMs == null)) { "--beat and --at-ms need --slide" }

        val positions = ArrayList<FrameTarget>()
        if (slide != null) {
            for (at in atMs ?: listOf(null)) positions += FrameTarget(slide = slide, beat = beat ?: 0, atMs = at)
        }
        for (t in timeMs.orEmpty()) positions += FrameTarget(timeMs = t)
        val loops: List<Long?> = loopMs?.map { it.toLong() } ?: listOf(null)
        return positions.flatMap { p -> loops.map { p.copy(loopMs = it, pick = pick) } }
    }

    private fun loopSeamTarget(flags: Map<String, String>): LoopSeamTarget {
        for (name in VIDEO_ONLY_FLAGS) require(name !in flags) { "--$name only works with $VIDEO_FLAG" }
        for (name in FRAME_ONLY_FLAGS + SHEET_FLAGS + STRIP_FLAGS + "beat") {
            require(name !in flags) { "--$name does not work with $LOOP_SEAMS_FLAG" }
        }
        return LoopSeamTarget(slide = flags["slide"]?.takeIf { it.isNotEmpty() })
    }

    /** The contact sheet that `--around` or `--sheet` asks for, or `null` for separate frames. */
    private fun sheetTarget(flags: Map<String, String>): SheetTarget? {
        val around = flags["around"]?.let { parseNonNegative("around", it) }
        val part = flags["sheet"]?.let { raw ->
            when (raw) {
                "beat" -> SheetPart.Beat
                "transition" -> SheetPart.Transition
                else -> error("Invalid --sheet value '$raw' (expected beat or transition)")
            }
        }
        if (around == null && part == null) {
            for (name in SHEET_FLAGS) require(name !in flags) { "--$name needs --around or --sheet" }
            return null
        }
        require(around == null || part == null) { "Use --around or --sheet, not both" }
        for (name in VIDEO_ONLY_FLAGS) require(name !in flags) { "--$name only works with $VIDEO_FLAG" }
        for (name in FRAME_ONLY_FLAGS) require(name !in flags) { "--$name does not work with --around or --sheet" }
        val slide = flags["slide"]?.takeIf { it.isNotEmpty() }
        if (around != null) {
            require("slide" !in flags && "beat" !in flags) { "--around is a deck time, so it takes no --slide or --beat" }
        } else {
            require(slide != null) { "--sheet needs --slide=<id|number>" }
            require("span-ms" !in flags) { "--span-ms only works with --around" }
        }
        val target = SheetTarget(
            aroundMs = around,
            spanMs = flags["span-ms"]?.let { parseNonNegative("span-ms", it) },
            slide = slide,
            beat = flags["beat"]?.let { parseNonNegative("beat", it) },
            part = part,
        )
        return target.copy(
            tiles = flags["tiles"]?.let { parseNonNegative("tiles", it) } ?: target.tiles,
            tileWidth = flags["tile-width"]?.let { parseNonNegative("tile-width", it) } ?: target.tileWidth,
        )
    }

    /** The motion strip that `--strip` asks for, or `null`. It takes its time range as a contact sheet does. */
    private fun stripTarget(flags: Map<String, String>): StripTarget? {
        val line = flags["strip"]?.let(::parseStripLine)
        if (line == null) {
            require("step-ms" !in flags) { "--step-ms needs --strip" }
            return null
        }
        for (name in listOf("tiles", "tile-width")) require(name !in flags) { "--$name does not work with --strip" }
        val range = requireNotNull(sheetTarget(flags)) {
            "--strip needs --around=<ms>, or --slide=<id|number> with --sheet=beat or --sheet=transition"
        }
        val target = StripTarget(line, range.aroundMs, range.spanMs, range.slide, range.beat, range.part)
        return target.copy(stepMs = flags["step-ms"]?.let { parseNonNegative("step-ms", it) } ?: target.stepMs)
    }

    private fun videoTarget(flags: Map<String, String>): VideoTarget {
        for (name in FRAME_ONLY_FLAGS + SHEET_FLAGS + STRIP_FLAGS) require(name !in flags) { "--$name only works with $FRAMES_FLAG" }
        val fps = flags["fps"]?.let { parseNonNegative("fps", it) } ?: 30
        val loopDuration = flags["loop-duration-ms"]?.let { parseNonNegative("loop-duration-ms", it) }
        return VideoTarget(
            from = flags["from"]?.let(::parseSlideBeat),
            to = flags["to"]?.let(::parseSlideBeat),
            fromMs = flags["from-ms"]?.let { parseNonNegative("from-ms", it) },
            toMs = flags["to-ms"]?.let { parseNonNegative("to-ms", it) },
            loopAt = if (loopDuration != null) {
                val slide = flags["slide"]?.takeIf { it.isNotEmpty() } ?: error("--loop-duration-ms needs --slide")
                SlideBeat(slide, flags["beat"]?.let { parseNonNegative("beat", it) } ?: 0)
            } else {
                require("slide" !in flags && "beat" !in flags) { "With $VIDEO_FLAG, --slide and --beat go with --loop-duration-ms" }
                null
            },
            loopDurationMs = loopDuration,
            fps = fps,
        )
    }

    /** Parses `<slide>` or `<slide>:<beat>`, for example `s12:3` or `4:0`. */
    internal fun parseSlideBeat(raw: String): SlideBeat {
        val text = raw.trim()
        require(text.isNotEmpty()) { "Empty slide in a --from/--to value" }
        val colon = text.lastIndexOf(':')
        if (colon < 0) return SlideBeat(text, 0)
        val beat = text.substring(colon + 1).trim().toIntOrNull()
            ?: error("Invalid beat in '$raw' (expected <slide>:<beat>, for example s12:3)")
        require(beat >= 0) { "Beats are numbered from 0, got $beat in '$raw'" }
        val slide = text.substring(0, colon).trim()
        require(slide.isNotEmpty()) { "Empty slide in '$raw'" }
        return SlideBeat(slide, beat)
    }

    internal fun parseList(name: String, raw: String): List<Int> {
        val values = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { parseNonNegative(name, it) }
        require(values.isNotEmpty()) { "--$name needs at least one value" }
        return values
    }

    private fun parseNonNegative(name: String, raw: String): Int {
        val v = raw.trim().toIntOrNull() ?: error("Invalid --$name value '$raw' (expected a whole number)")
        require(v >= 0) { "--$name must be 0 or more, got $v" }
        return v
    }

    private const val LOOP_SEAMS_FLAG = "--loop-seams"
    private val FRAME_ONLY_FLAGS = setOf("at-ms", "time-ms", "loop-ms", "pick")
    private val SHEET_FLAGS = setOf("around", "span-ms", "sheet", "tiles", "tile-width")
    private val STRIP_FLAGS = setOf("strip", "step-ms")
    private val VIDEO_ONLY_FLAGS = setOf("from", "to", "from-ms", "to-ms", "loop-duration-ms", "fps")
    private val KNOWN_FLAGS = setOf("deck", "dir", "size", "theme", "out", "slide", "beat") +
        FRAME_ONLY_FLAGS + SHEET_FLAGS + STRIP_FLAGS + VIDEO_ONLY_FLAGS

    private fun printCaptureUsage(out: java.io.PrintStream) {
        val ciacola = CiacolaCommand.current().prefix
        out.println(
            """
            Usage: $ciacola capture-frames --deck=<id|path> [options]
                   $ciacola capture-video --deck=<id|path> [options]
                   $ciacola capture-request <request.json>

            Frames (one PNG per moment):
              --slide=<id|number> [--beat=<n>] [--at-ms=<ms,...>]
                                     A beat at rest, or points in the transition into that beat
              --time-ms=<ms,...>     Deck times on the Studio Timeline
              --loop-ms=<ms,...>     Loop clock (time since the slide started) for every moment
              --pick=<x,y>           Also report what each frame shows at this point: the elements, topmost
                                     first, and the colour. In stage units, like an element's frame in
                                     the deck, whatever the --size
            Contact sheet (one PNG with a grid of labelled frames), with --capture-frames:
              --around=<ms> [--span-ms=<ms>]
                                     The deck times around a moment (default span: 1000)
              --slide=<id|number> [--beat=<n>] --sheet=beat
                                     The transition into a beat, then the beat at rest
              --slide=<id|number> [--beat=<n>] --sheet=transition
                                     The last frame before the transition into a beat, up to the beat at rest
              --tiles=<n>            Number of frames, 2 to 64 (default: 12)
              --tile-width=<px>      Width of one frame, 240 to 1280 (default: 320)
            Motion strip (one PNG with the colours along a line, one row per frame, time runs down), with
            --capture-frames and the --around or --sheet options above, without --tiles and --tile-width:
              --strip=<x1,y1,x2,y2>  The line, in stage units. A smooth move draws a smooth curve, and a
                                     jump or a kink breaks it
              --step-ms=<ms>         Deck time between two rows, 1 to 1000 (default: 16)
            Loop check, with --capture-frames:
              --loop-seams [--slide=<id|number>]
                                     Report the endless loops that jump when they start again, on all
                                     slides or on one
            Video (one MP4):
              --from=<slide[:beat]> --to=<slide[:beat]>   From one beat at rest to another
              --from-ms=<ms> --to-ms=<ms>                 A deck time range
              --slide=<id|number> [--beat=<n>] --loop-duration-ms=<ms>
                                     Hold a beat and play its loops
              --fps=<n>              Frame rate (default: 30)
            Common:
              --size=<WxH> (default: the shape of the stage, inside 1280x720)  --theme=<name>  --out=<dir> (default: a new temp dir)

            Prints a JSON summary with the absolute path of every file written.
            """.trimIndent(),
        )
    }
}
