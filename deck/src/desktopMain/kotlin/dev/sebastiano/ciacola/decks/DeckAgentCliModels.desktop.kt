package dev.sebastiano.ciacola.decks

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.BeatExportSpan
import dev.bnorm.storyboard.easel.export.VideoMotionBlur
import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.inspector.insights.InsightsTrendDelta
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.listDirectoryEntries
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.Serializable

internal data class ExportedBeatSpan(
    val beatOrdinal: Int,
    val originalSlideNumber1Based: Int,
    val slideId: String,
    val slideTitle: String,
    val beatIndex: Int,
    val span: BeatExportSpan,
)

/** The slides that play, in order. A return slide has the one step that the stage shows, whatever its `beats` list. */
internal fun DeckDocument.playedSlides(): List<SlideSpec> = ZoomNavigation.playedSlides(this)

/**
 * The deck to export and the slides that play, in order. Slides that do not play stay in the document,
 * marked as skipped: a reprise or a zoom node can draw a slide that is skipped or outside the range.
 */
internal fun prepareExportDocumentInternal(
    source: DeckDocument,
    slideRanges1Based: List<IntRange>?,
): DeckAgentCli.PreparedExport {
    val nonSkipped = source.playedSlides()
    if (slideRanges1Based == null) {
        return DeckAgentCli.PreparedExport(
            document = source,
            slides = nonSkipped.mapIndexed { idx, slide -> DeckAgentCli.IndexedSlide(idx + 1, slide) },
        )
    }
    val selectedIndices = LinkedHashSet<Int>()
    for (range in slideRanges1Based) {
        for (oneBased in range) {
            val zeroBased = oneBased - 1
            require(zeroBased in nonSkipped.indices) {
                "Slide S$oneBased out of range for deck '${source.id}' (${nonSkipped.size} non-skipped slides)"
            }
            selectedIndices += zeroBased
        }
    }
    val ordered = selectedIndices.toList()
    val patchedSlides = ArrayList<SlideSpec>(ordered.size)
    val indexedSlides = ArrayList<DeckAgentCli.IndexedSlide>(ordered.size)
    for (pos in ordered.indices) {
        val origIdx = ordered[pos]
        val slide = nonSkipped[origIdx]
        val nextOrigIdx = ordered.getOrNull(pos + 1)
        val isNonContiguousCut = nextOrigIdx != null && nextOrigIdx != origIdx + 1
        val adjusted = if (isNonContiguousCut) {
            val adjustedBeats = if (slide.beats.isNotEmpty() && slide.beats.last().autoAdvanceMs == 0) {
                slide.beats.dropLast(1) + slide.beats.last().copy(autoAdvanceMs = null)
            } else {
                slide.beats
            }
            slide.copy(
                beats = adjustedBeats,
                transition = TransitionSpec(
                    type = TransitionType.FadeThroughColor,
                    color = "#000000",
                    durationMs = 300,
                ),
            )
        } else {
            slide
        }
        patchedSlides += adjusted
        indexedSlides += DeckAgentCli.IndexedSlide(origIdx + 1, adjusted)
    }
    val playedIds = patchedSlides.mapTo(HashSet()) { it.id }
    val unplayedSlides = source.slides.filterNot { it.id in playedIds }.map { it.copy(skipped = true) }
    return DeckAgentCli.PreparedExport(
        document = source.copy(slides = patchedSlides + unplayedSlides),
        slides = indexedSlides,
    )
}

internal fun exportHoldDurationInternal(
    document: DeckDocument,
    index: Storyboard.Index,
    intraSlideHoldMs: Long = 1_000L,
    slideChangeHoldMs: Long = 2_000L,
    backward: Boolean = false,
): Duration {
    val slides = document.playedSlides()
    val slide = slides.getOrNull(index.sceneIndex) ?: return slideChangeHoldMs.milliseconds
    val beat = slide.beats.getOrNull(index.frameIndex)
    val lastBeatIdx = slide.beats.lastIndex.coerceAtLeast(0)
    // Nothing follows the last step of the video, so a step that moves on at once rests there instead.
    // A backward video starts on the last step of the deck, where it rests too, and ends on the first.
    val endsVideo = (index.sceneIndex == slides.lastIndex && index.frameIndex >= lastBeatIdx) ||
        (backward && index.sceneIndex == 0 && index.frameIndex == 0)
    beat?.autoAdvanceMs?.takeUnless { endsVideo && it == 0 }?.let { return it.toLong().coerceAtLeast(0L).milliseconds }
    return if (index.frameIndex >= lastBeatIdx) {
        slideChangeHoldMs.milliseconds
    } else {
        intraSlideHoldMs.milliseconds
    }
}

internal fun writeExportSpansTsvInternal(path: Path, spans: List<ExportedBeatSpan>, flashLabel: (ExportedBeatSpan) -> String) {
    val sb = StringBuilder()
    sb.appendLine(
        "beatOrdinal\toriginalSlideNumber\tslideId\tslideTitle\tbeatIndex\t" +
            "transitionStartSec\tholdStartSec\tendSec\ttransitionStartFrame\tholdStartFrame\tendFrameExclusive\tflashWarning",
    )
    for (rec in spans) {
        val cleanTitle = rec.slideTitle.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
        sb.appendLine(
            String.format(
                Locale.US,
                "%d\t%d\t%s\t%s\t%d\t%.3f\t%.3f\t%.3f\t%d\t%d\t%d\t%s",
                rec.beatOrdinal,
                rec.originalSlideNumber1Based,
                rec.slideId,
                cleanTitle,
                rec.beatIndex,
                rec.span.transitionStartSeconds,
                rec.span.holdStartSeconds,
                rec.span.endSeconds,
                rec.span.transitionStartFrame,
                rec.span.holdStartFrame,
                rec.span.endFrameExclusive,
                flashLabel(rec),
            ),
        )
    }
    Files.writeString(path, sb.toString(), StandardCharsets.UTF_8)
}

@Serializable
internal data class LintCliJsonIssue(
    val id: String,
    val code: String,
    val severity: String,
    val source: String,
    val slideNumber: Int,
    val slideId: String,
    val slideTitle: String,
    val beatIndex: Int,
    val nodeId: String?,
    val themeName: String?,
    val title: String,
    val detail: String,
)

@Serializable
internal data class LintCliJsonReport(
    val deckId: String,
    val title: String,
    val deckFile: String,
    val passed: Boolean,
    val errorCount: Int,
    val warningCount: Int,
    val insightCount: Int = 0,
    val slidesAudited: Int,
    val beatsAudited: Int,
    val totalDurationMs: Double,
    val issues: List<LintCliJsonIssue>,
    /** Change since the previous comparable full-deck CLI check with Insights on, when there is one. */
    val trend: InsightsTrendDelta? = null,
    /** ID of the style guide `--visual-critique` checked slides against, when it ran. */
    val styleGuide: String? = null,
    /** Renderer `--playback-check` measured with (`raster` or `gpu (<API>)`), when it ran. */
    val playbackBackend: String? = null,
    /** Why a requested GPU playback backend fell back to raster, when it did. */
    val playbackBackendFallback: String? = null,
)

@Serializable
internal data class RenderManifestBeat(
    val beat: Int,
    val png: String,
    val path: String,
)

@Serializable
internal data class RenderManifestSlide(
    val slideNumber: Int,
    val slideId: String,
    val title: String,
    val beats: List<RenderManifestBeat>,
)

@Serializable
internal data class RenderManifest(
    val deckId: String,
    val title: String,
    val theme: String,
    val width: Int,
    val height: Int,
    val slides: List<RenderManifestSlide>,
    val byKey: Map<String, String>,
)

/** Runs [render]. What stops it becomes one error line and exit code 1, not a stack trace. */
internal fun reportingRenderFailure(render: () -> Int): Int = try {
    render()
} catch (error: Exception) {
    // The message of a file error is often only a path, so its name says what went wrong.
    val detail = if (error is FileSystemException || error.message == null) "${error::class.simpleName}: ${error.message}" else error.message
    System.err.println("Error: The slides could not be rendered: ${detail?.lineSequence()?.first()}")
    1
}

/** Names the beats of [beatFilter] that none of [slides] has, or null when each one has a slide. */
internal fun unmatchedBeatsNote(beatFilter: Set<Int>?, slides: List<SlideSpec>): String? {
    val beatCount = slides.maxOfOrNull { it.beats.size.coerceAtLeast(1) } ?: return null
    val unmatched = beatFilter.orEmpty().filter { it !in 0 until beatCount }.sorted()
    return if (unmatched.isEmpty()) null else "Note: no selected slide has a beat for --beats=${unmatched.joinToString(",")}."
}

private val RENDERED_PNG = Regex("""\d{3,}-.+-b\d{2,}\.png""")

/** Says that [outDir] also has PNG files that look like renders but are not in [rendered], or null. */
internal fun olderRendersNote(outDir: Path, rendered: List<RenderManifestSlide>): String? {
    val written = rendered.flatMapTo(HashSet()) { slide -> slide.beats.map { it.png } }
    val older = outDir.listDirectoryEntries().map { it.fileName.toString() }.count { RENDERED_PNG.matches(it) && it !in written }
    return if (older == 0) null else "Note: $outDir also has $older older PNG file(s) that are not in manifest.json."
}

/** Why [outArg] cannot be the video, when it is named like a video of another format and is not a folder. */
internal fun otherVideoFormatProblem(outArg: String?): String? {
    val extension = outArg?.substringAfterLast('.', "")?.lowercase()
    if (extension !in OTHER_VIDEO_EXTENSIONS || Files.isDirectory(Path.of(outArg.orEmpty()))) return null
    return "only MP4 is exported, not .$extension. Give a file that ends in .mp4, or a folder that exists."
}

/** The blur that `--motion-blur`, `--motion-blur=<samples>` or `-Pciacola.motionBlur=true` asks for. */
internal fun parseMotionBlur(arg: String): VideoMotionBlur? = when (val value = arg.substringAfter('=', "true").trim()) {
    "true" -> VideoMotionBlur()
    "false" -> null
    else -> {
        val range = VideoMotionBlur.SAMPLES
        val samples = value.toIntOrNull()?.takeIf { it in range } ?: error(
            "Invalid --motion-blur value '$value'. Give the number of samples per frame, from ${range.first} to ${range.last}, " +
                "or only --motion-blur for ${VideoMotionBlur.DEFAULT_SAMPLES}.",
        )
        VideoMotionBlur(samples)
    }
}

private val OTHER_VIDEO_EXTENSIONS = setOf("mov", "m4v", "webm", "mkv", "avi", "gif")

/** Names the Gradle [property] that does the same as a missing option. An app package has no Gradle, so it gets nothing. */
internal fun gradleHint(property: String, command: CiacolaCommand = CiacolaCommand.current()): String =
    if (command.isPackaged) "" else " (or -P$property)"

/** Prints the usage text: to stdout when it was asked for, to stderr after an error. */
internal fun printAgentCliUsage(out: PrintStream) {
    out.println(
        """
        Usage: ${CiacolaCommand.current().prefix} agent <mode> [options]

        Modes: --lint, --verify-rewrite, --insights-ignore-list, --insights-ignore-add,
               --insights-ignore-restore, --render-slides, --export-video, --review-wait,
               --review-export, --review-resolve=<id>, --review-clear-applied, --style-guides,
               --capture-frames, --capture-video, --capture-request=<file>, --magic-move-pairs,
               --font-search, --font-pair, --font-embed, --pack, --unpack
        A mode is also a command of its own: lint --deck=<id|path> is agent --lint --deck=<id|path>.

        Options:
          --deck=<id|path>       Deck ID (e.g. foundation) or path to a .deck.json file
          --dir=<decksDir>       Override directory scanned for *.deck.json files
          --slides=<1,3-5>       1-based non-skipped slide numbers / ranges
          --beats=<0,1>          0-based beat indices filter (--render-slides only; --beat is the same)
          --out=<dir|file>       Output directory (or .mp4 path for --export-video)
          --fps=<30|60>          Frame rate for --export-video (default: 30) or --playback-check (default: 60)
          --check-only           With --export-video: look for quick flashes and write no files
          --backward             With --export-video: play the deck backward from its last beat
          --motion-blur[=<2-32>] With --export-video: blur what moves, from this many pictures per frame
                                 (default: 8). Moving frames take that many times longer to draw
          --size=<WxH>           Pixel resolution (default: the shape of the stage, inside 1280x720;
                                 always 1280x720 for --playback-check)
          --theme=<name>         Theme override (e.g. dark or light)
          --json                 Machine-readable JSON report (--lint, --verify-rewrite,
                                 --insights-ignore-*, --review-export, --style-guides)
          --fail-on=<error|warning|insight>
                                 Exit non-zero threshold for --lint (default: error)
          --insights=<off|structure|all>
                                 Insights tier for --lint (default: structure; 'all' also runs
                                 /v1/systemone copy/notes checks using insights.json or env vars)
          --playback-check       Enable headless mechanical-playback frame-budget check during --lint
                                 (not with --insights=off)
          --frame-budget-ms=<ms> Per-frame budget threshold in ms for --playback-check (default: 16.67)
          --playback-backend=<raster|gpu>
                                 Renderer for --playback-check: CPU raster (default) or the offscreen
                                 GPU (Metal on macOS, Direct3D on Windows; falls back to raster)
          --visual-critique      With --insights=all, also critique rendered slide stills (focal point,
                                 hierarchy, back-row readability, pacing, talk specificity, fit with
                                 the speaker's style guide). Uses the optional <deckId>.brief.md next
                                 to the deck as the deck brief; the brief and speaker notes override
                                 the style guide.
          --style-guide=<id|file.md>
                                 Style guide for --visual-critique (default: the one picked in Studio
                                 or with --style-guides --select, else the bundled 'seb' preset)
          --import=<file.md>     With --style-guides: import a Markdown style guide and pick it
          --select=<id>          With --style-guides: pick the style guide the critique uses
          --before=<text|@file>  Original copy text or @path for --verify-rewrite
          --after=<text|@file>   Rewritten copy text or @path for --verify-rewrite
                                 (write @@ for text that itself starts with @)
          --rule=<RULE_ID>       Insight rule ID for --insights-ignore-add / --insights-ignore-restore
          --scope=<element|slide|deck>
                                 Suppression scope (default: element when --node set, slide when
                                 only --slide set, else deck)
          --slide=<slideId>      Target slide ID (optional context for --verify-rewrite or ignore)
          --node=<nodeId>        Target node ID (for --insights-ignore-add / --insights-ignore-restore)
                                 --insights-ignore-add refuses a slide or node ID that the deck does
                                 not have (a slide number is not an ID). It does not check --rule.
          --note=<text>          Optional rationale note stored in <deckId>.insights-ignores.json
          --delete-when-empty    Delete sidecar file when --insights-ignore-restore empties it
          --timeout=<30m|45s|ms> Deadline for --review-wait (default: 30m)
          --include-taken        Also list comments already taken (--review-export only)
          --storyboard-dir=<dir> Use this folder of review folders instead of the one Studio uses
          --resolution=<text>    Note written next to a resolved comment
          --review-status=<applied|failed|queued>  Verdict to write (default: applied)

        Font modes: --font-search [--query=<words>] [--role=display|body|code] [--category=<list>]
        [--archetypes=<list>] [--variable-only] [--min-axes=<n>] [--register=familiar|balanced|distinct]
        [--allow-specialists] [--limit=<n>] [--json]; --font-pair --display=|--body=|--code=<family|file.ttf> (one or two)
        [--register=...] [--variable-only] [--allow-specialists] [--exclude=<family,family>]
        [--limit=<n>] [--json];
        --font-embed --deck=<id|path> --display=|--body=|--code=<family> [--families=<list>]
        [--apply-theme] [--theme=<name>] [--json]. Search and pair read no network.
        --allow-specialists also accepts novelty, utility, regional and display-only families for
        the body and code roles.

        --magic-move-pairs --deck=<id|path> prints the elements that travel in each Magic Move of
        the deck. It prints ids only.

        --pack --deck=<id|path> [--out=<file.ciacola>] [--overwrite] [--allow-missing] puts a deck with
        its images, fonts and side files into one .ciacola document.
        --unpack --deck=<file.ciacola> [--out=<dir>] [--overwrite] writes them back as separate files.

        Capture modes render frames at any moment (slide, beat and offset into its transition,
        or deck time on the Studio Timeline) and video ranges. --capture-frames can also put many
        frames on one contact sheet, draw the motion along a line, and look for loops that jump.
        Run --capture-frames --help for their flags. They print a JSON summary with the absolute path of every file.

        Exit codes for --verify-rewrite:
          0 = pass (meaning preserved), 1 = fail (meaning drifted or error), 2 = abstain (uncertain)

        Review modes read review-comments.json in the review folder of the deck file, the queue the
        deck writes on Queue. The folder is reviews/decks/<deckId>/ in the app data folder, or
        reviews/decks/<deckId>@<hash>/ for another file with the same id. An id means the deck
        in the decks folder: for a copy, give its file.
        --review-wait blocks until a comment arrives, prints it and records it
        taken in review-agent-taken.json, exiting 3 on timeout so the caller can run it again;
        --review-export prints and returns;
        --review-resolve writes a verdict back, which the running deck picks up within 250ms;
        --review-clear-applied deletes every applied comment,
        like the Review window's Clear applied button, and prints only how many it deleted.
        All four exit 1 at once when there is no such deck.
        """.trimIndent(),
    )
}
