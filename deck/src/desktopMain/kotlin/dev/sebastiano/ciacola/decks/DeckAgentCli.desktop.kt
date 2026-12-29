package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.export.CenteredEasel
import dev.bnorm.storyboard.easel.export.ExportStatus
import dev.bnorm.storyboard.easel.export.OffscreenSceneFailure
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.bnorm.storyboard.easel.export.VideoMotionBlur
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.capture.defaultPictureSize
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.sanitizeDeckId
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.decodeDeckBytes
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.slideDisplayTitle
import dev.sebastiano.ciacola.forExternalFile
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.system.exitProcess
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

/**
 * Headless CLI entry point for agentic `.deck.json` workflows backing `:deck:lintDeck`,
 * `:deck:verifyRewrite`, `:deck:insightsIgnore*`, `:deck:renderSlides`, `:deck:exportVideo`,
 * `:deck:captureFrames`, `:deck:captureVideo`, `:deck:reviewWait`, and `:deck:reviewExport`.
 */
object DeckAgentCli {

    private val Mp4ExtensionRegex = Regex("""(?i)\.mp4$""")

    internal const val DEFAULT_REVIEW_TIMEOUT_MILLIS = 30 * 60 * 1_000L

    internal var videoExporterFactory: VideoExporterFactory = defaultVideoExporterFactory

    internal val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val code = runCli(args)
        if (code != 0) {
            exitProcess(code)
        }
    }

    fun runCli(args: Array<String>): Int {
        if (DeckAgentCliCapture.handles(args)) {
            return DeckAgentCliCapture.run(args)
        }
        if (DeckMagicMovePairsCli.handles(args)) {
            return DeckMagicMovePairsCli.run(args)
        }
        if (DeckFontCli.handles(args)) return DeckFontCli.run(args)
        if (DeckDocumentFileCli.handles(args)) return DeckDocumentFileCli.run(args)
        if ("--help" in args || "-h" in args || args.isEmpty()) {
            printAgentCliUsage(if (args.isEmpty()) System.err else System.out)
            return if (args.isEmpty()) 1 else 0
        }

        val parsed = runCatching { parseArgs(args) }.getOrElse { err ->
            System.err.println("Error: ${err.message}")
            printAgentCliUsage(System.err)
            return 1
        }

        return when (parsed.mode) {
            CliMode.Lint -> DeckAgentCliLint.runLint(
                LintCliRequest(
                    deckArg = parsed.deckArg,
                    dirArg = parsed.dirArg,
                    slideRanges1Based = parsed.slideRanges1Based,
                    theme = parsed.theme,
                    jsonOutput = parsed.jsonOutput,
                    failOn = parsed.failOn,
                    insightsLevel = parsed.insightsLevel,
                    playbackCheck = parsed.playbackCheck,
                    visualCritique = parsed.visualCritique,
                    styleGuide = parsed.styleGuideArg,
                    frameBudgetMs = parsed.frameBudgetMs,
                    playbackBackend = parsed.playbackBackend,
                    playbackFps = parsed.fps ?: 60,
                    playbackSize = parsed.size ?: IntSize(1280, 720),
                ),
            )
            CliMode.StyleGuides -> DeckStyleGuidesCli.run(
                importArg = parsed.styleGuideImportArg,
                selectArg = parsed.styleGuideSelectArg,
                jsonOutput = parsed.jsonOutput,
            )
            CliMode.VerifyRewrite -> DeckInsightsCli.runVerifyRewrite(
                beforeRaw = parsed.beforeText!!,
                afterRaw = parsed.afterText!!,
                slideId = parsed.slideIdArg,
                jsonOutput = parsed.jsonOutput,
            )
            CliMode.InsightsIgnoreList -> DeckInsightsCli.runInsightsIgnoreList(
                deckArg = parsed.deckArg,
                dirArg = parsed.dirArg,
                jsonOutput = parsed.jsonOutput,
            )
            CliMode.InsightsIgnoreAdd -> DeckInsightsCli.runInsightsIgnoreAdd(
                deckArg = parsed.deckArg,
                dirArg = parsed.dirArg,
                rule = parsed.ignoreRule!!,
                scope = parsed.effectiveIgnoreScope(),
                slideId = parsed.slideIdArg,
                nodeId = parsed.nodeIdArg,
                note = parsed.ignoreNote,
                jsonOutput = parsed.jsonOutput,
            )
            CliMode.InsightsIgnoreRestore -> DeckInsightsCli.runInsightsIgnoreRestore(
                deckArg = parsed.deckArg,
                dirArg = parsed.dirArg,
                rule = parsed.ignoreRule!!,
                scope = parsed.effectiveIgnoreScope(),
                slideId = parsed.slideIdArg,
                nodeId = parsed.nodeIdArg,
                deleteWhenEmpty = parsed.deleteWhenEmpty,
                jsonOutput = parsed.jsonOutput,
            )
            CliMode.RenderSlides -> reportingRenderFailure { runRenderSlides(parsed) }
            CliMode.ExportVideo -> runExportVideo(parsed)
            CliMode.ReviewWait, CliMode.ReviewExport, CliMode.ReviewResolve, CliMode.ReviewClearApplied ->
                runReviewMode(parsed)
        }
    }

    private fun runReviewMode(o: CliOptions): Int = when (o.mode) {
        CliMode.ReviewWait -> runReviewWaitMode(o.storyboardDirArg, o.deckArg, o.reviewTimeoutMillis)
        CliMode.ReviewExport ->
            runReviewExportMode(o.storyboardDirArg, o.deckArg, o.includeTaken, o.jsonOutput)
        CliMode.ReviewClearApplied -> runReviewClearAppliedMode(o.storyboardDirArg, o.deckArg)
        else -> runReviewResolveMode(
            o.storyboardDirArg,
            o.deckArg,
            // parseArgs has already insisted on this, so that a missing comment id prints
            // "Error: ..." and the usage text rather than a stack trace.
            o.resolveCommentId.orEmpty(),
            o.resolution,
            o.reviewStatus,
        )
    }

    private const val MISSING_MODE_MESSAGE =
        "Specify one mode: --lint, --verify-rewrite, --insights-ignore-list, --insights-ignore-add, " +
            "--insights-ignore-restore, --render-slides, --export-video, --review-wait, " +
            "--review-export, --review-resolve=<commentId>, --review-clear-applied, --style-guides, " +
            "--capture-frames, --capture-video or --capture-request=<file.json>"

    private enum class CliMode(val command: String) {
        Lint("lint"),
        VerifyRewrite("verify-rewrite"),
        InsightsIgnoreList("insights-ignore-list"),
        InsightsIgnoreAdd("insights-ignore-add"),
        InsightsIgnoreRestore("insights-ignore-restore"),
        RenderSlides("render-slides"),
        ExportVideo("export-video"),
        ReviewWait("review-wait"),
        ReviewExport("review-export"),
        ReviewResolve("review-resolve"),
        ReviewClearApplied("review-clear-applied"),
        StyleGuides("style-guides"),
        ;

        val requiresDeck: Boolean
            get() = this != VerifyRewrite && this != StyleGuides
    }

    private data class CliOptions(
        val mode: CliMode,
        val deckArg: String,
        val dirArg: String?,
        val slideRanges1Based: List<IntRange>?,
        val beatFilter: Set<Int>?,
        val outArg: String?,
        val fps: Int?,
        val backward: Boolean = false,
        val checkOnly: Boolean = false,
        val motionBlur: VideoMotionBlur? = null,
        val size: IntSize?,
        val theme: String?,
        val jsonOutput: Boolean,
        val failOn: LintFailThreshold,
        val insightsLevel: InsightsLevel,
        val playbackCheck: Boolean = false,
        val visualCritique: Boolean = false,
        val styleGuideArg: String? = null,
        val styleGuideImportArg: String? = null,
        val styleGuideSelectArg: String? = null,
        val frameBudgetMs: Double = dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds.DEFAULT_FRAME_BUDGET_MS,
        val playbackBackend: PlaybackBackend = PlaybackBackend.Raster,
        val beforeText: String? = null,
        val afterText: String? = null,
        val slideIdArg: String? = null,
        val nodeIdArg: String? = null,
        val ignoreRule: String? = null,
        val ignoreScope: InsightsIgnoreScope? = null,
        val ignoreNote: String? = null,
        val deleteWhenEmpty: Boolean = false,
        val includeTaken: Boolean = false,
        val storyboardDirArg: String? = null,
        val resolveCommentId: String? = null,
        val resolution: String = "",
        val reviewStatus: ReviewCommentStatus = ReviewCommentStatus.Applied,
        val reviewTimeoutMillis: Long = DEFAULT_REVIEW_TIMEOUT_MILLIS,
    ) {
        fun effectiveIgnoreScope(): InsightsIgnoreScope = ignoreScope ?: when {
            !nodeIdArg.isNullOrBlank() -> InsightsIgnoreScope.Element
            !slideIdArg.isNullOrBlank() -> InsightsIgnoreScope.Slide
            else -> InsightsIgnoreScope.Deck
        }
    }

    private fun parseArgs(args: Array<String>): CliOptions {
        var mode: CliMode? = null
        var deckArg: String? = System.getProperty("ciacola.deck")?.trim()?.takeIf { it.isNotEmpty() }
        var dirArg: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }
        var slidesRaw: String? = null
        var beatsRaw: String? = null
        var outArg: String? = null
        var fps: Int? = null
        var backward = false
        var checkOnly = false
        var motionBlur: VideoMotionBlur? = null
        var size: IntSize? = null
        var theme: String? = null
        var jsonOutput = false
        var failOn = LintFailThreshold.Error
        var insightsLevel = InsightsLevel.Structure
        var playbackCheck = false
        var visualCritique = false
        var styleGuideArg: String? = null
        var styleGuideImportArg: String? = null
        var styleGuideSelectArg: String? = null
        var frameBudgetMs = dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds.DEFAULT_FRAME_BUDGET_MS
        var playbackBackend = PlaybackBackend.Raster
        var beforeText: String? = null
        var afterText: String? = null
        var slideIdArg: String? = null
        var nodeIdArg: String? = null
        var ignoreRule: String? = null
        var ignoreScope: InsightsIgnoreScope? = null
        var ignoreNote: String? = null
        var deleteWhenEmpty = false
        var includeTaken = false
        var storyboardDirArg: String? = null
        var resolveCommentId: String? = null
        var resolution = ""
        var reviewStatus = ReviewCommentStatus.Applied
        var reviewTimeoutMillis = DEFAULT_REVIEW_TIMEOUT_MILLIS

        fun setMode(next: CliMode) {
            if (mode != null && mode != next) {
                error("Conflicting mode flags: $mode and $next")
            }
            mode = next
        }

        for (arg in args) {
            when {
                arg == "--review-wait" -> setMode(CliMode.ReviewWait)
                arg.startsWith("--review-resolve=") -> {
                    setMode(CliMode.ReviewResolve)
                    resolveCommentId = arg.removePrefix("--review-resolve=").trim()
                }
                arg.startsWith("--resolution=") -> resolution = arg.removePrefix("--resolution=").trim()
                arg.startsWith("--review-status=") ->
                    reviewStatus = parseReviewStatus(arg.removePrefix("--review-status="))
                arg == "--review-export" -> setMode(CliMode.ReviewExport)
                arg == "--review-clear-applied" -> setMode(CliMode.ReviewClearApplied)
                arg == "--include-taken" -> includeTaken = true
                arg.startsWith("--storyboard-dir=") ->
                    storyboardDirArg = arg.removePrefix("--storyboard-dir=").trim()
                arg.startsWith("--timeout=") -> {
                    reviewTimeoutMillis = parseReviewTimeout(arg.removePrefix("--timeout=").trim())
                }
                arg == "--lint" -> setMode(CliMode.Lint)
                arg == "--playback-check" -> playbackCheck = true
                arg == "--visual-critique" -> visualCritique = true
                arg.startsWith("--style-guide=") ->
                    styleGuideArg = arg.removePrefix("--style-guide=").trim().takeIf { it.isNotEmpty() }
                arg == "--style-guides" -> setMode(CliMode.StyleGuides)
                arg.startsWith("--import=") ->
                    styleGuideImportArg = arg.removePrefix("--import=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--select=") ->
                    styleGuideSelectArg = arg.removePrefix("--select=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--frame-budget-ms=") -> {
                    val v = arg.removePrefix("--frame-budget-ms=").trim().toDoubleOrNull()
                        ?: error("Invalid --frame-budget-ms value: $arg")
                    require(v > 0.0) { "--frame-budget-ms must be positive, got $v" }
                    frameBudgetMs = v
                }
                arg.startsWith("--playback-backend=") ->
                    playbackBackend = PlaybackBackend.parse(arg.removePrefix("--playback-backend="))
                arg == "--verify-rewrite" -> setMode(CliMode.VerifyRewrite)
                arg == "--insights-ignore-list" -> setMode(CliMode.InsightsIgnoreList)
                arg == "--insights-ignore-add" -> setMode(CliMode.InsightsIgnoreAdd)
                arg == "--insights-ignore-restore" -> setMode(CliMode.InsightsIgnoreRestore)
                arg == "--render-slides" -> setMode(CliMode.RenderSlides)
                arg == "--export-video" -> setMode(CliMode.ExportVideo)
                arg == "--json" -> jsonOutput = true
                arg == "--delete-when-empty" -> deleteWhenEmpty = true
                arg.startsWith("--deck=") -> deckArg = arg.removePrefix("--deck=").trim()
                arg.startsWith("--dir=") -> dirArg = arg.removePrefix("--dir=").trim()
                arg.startsWith("--slides=") -> slidesRaw = arg.removePrefix("--slides=").trim()
                arg.startsWith("--beats=") -> beatsRaw = arg.removePrefix("--beats=").trim()
                arg.startsWith("--beat=") -> beatsRaw = arg.removePrefix("--beat=").trim()
                arg.startsWith("--out=") -> outArg = arg.removePrefix("--out=").trim()
                arg.startsWith("--fps=") -> {
                    val v = arg.removePrefix("--fps=").trim().toIntOrNull()
                        ?: error("Invalid --fps value: $arg")
                    require(v > 0) { "--fps must be positive, got $v" }
                    fps = v
                }
                arg == "--backward" -> backward = true
                arg == "--check-only" -> checkOnly = true
                arg.substringBefore('=') == "--motion-blur" -> motionBlur = parseMotionBlur(arg)
                arg.startsWith("--size=") -> size = parseSize(arg.removePrefix("--size=").trim())
                arg.startsWith("--theme=") -> theme = arg.removePrefix("--theme=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--fail-on=") -> failOn = DeckInsightsCli.parseFailOn(arg.removePrefix("--fail-on="))
                arg.startsWith("--insights=") ->
                    insightsLevel = DeckInsightsCli.parseInsightsLevel(arg.removePrefix("--insights="))
                arg.startsWith("--before=") -> beforeText = arg.removePrefix("--before=")
                arg.startsWith("--after=") -> afterText = arg.removePrefix("--after=")
                arg.startsWith("--slide=") -> slideIdArg = arg.removePrefix("--slide=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--node=") -> nodeIdArg = arg.removePrefix("--node=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--rule=") -> ignoreRule = arg.removePrefix("--rule=").trim().takeIf { it.isNotEmpty() }
                arg.startsWith("--scope=") ->
                    ignoreScope = DeckInsightsCli.parseIgnoreScope(arg.removePrefix("--scope="))
                arg.startsWith("--note=") -> ignoreNote = arg.removePrefix("--note=").trim().takeIf { it.isNotEmpty() }
                else -> error("Unknown CLI flag: $arg")
            }
        }

        val resolvedMode = mode ?: error(MISSING_MODE_MESSAGE)
        DeckCliCommands.all.first { it.name == resolvedMode.command }.unusedOptionsError(args.toList())?.let(::error)
        emptyOptionError(args)?.let(::error)
        // Every deck-scoped mode needs to be told which deck, the review ones included: they pick
        // a review folder by the deck, and quietly defaulting to one means an agent that
        // forgot the flag waits half an hour on a queue nobody is writing to.
        val resolvedDeck = if (resolvedMode.requiresDeck) {
            deckArg?.takeIf { it.isNotEmpty() }
                ?: error("Missing --deck=<id|path>${gradleHint("ciacola.deck=<id|path>")}")
        } else {
            deckArg.orEmpty()
        }
        // Checked here, with --deck, so the diagnostic goes through runCatching in runCli: thrown
        // later it escapes as a stack trace instead of an error line and the usage text.
        if (resolvedMode == CliMode.ReviewResolve && resolveCommentId.isNullOrEmpty()) {
            error("Missing --review-resolve=<commentId>${gradleHint("ciacola.comment=<commentId>")}")
        }
        if (listOf("--beat=", "--beats=").all { name -> args.any { it.startsWith(name) } }) {
            error("--beat and --beats are the same option. Give one of them, such as --beats=0,1.")
        }
        if (checkOnly && !outArg.isNullOrEmpty()) error("--check-only writes no files. Drop --out or --check-only.")
        if (resolvedMode == CliMode.Lint) {
            if (!playbackCheck) refuseWithout("--playback-check", args, playbackCheckOptions)
            if (!visualCritique && styleGuideArg != null) refuseWithout("--visual-critique", args, setOf("--style-guide"))
        }
        if (playbackCheck && insightsLevel == InsightsLevel.Off) {
            error("--playback-check does not run with --insights=off. Use --insights=structure, or drop one of the two.")
        }
        if (resolvedMode == CliMode.VerifyRewrite) {
            if (beforeText == null) error("Missing --before=<text|@file> for --verify-rewrite")
            if (afterText == null) error("Missing --after=<text|@file> for --verify-rewrite")
        }
        if ((resolvedMode == CliMode.InsightsIgnoreAdd || resolvedMode == CliMode.InsightsIgnoreRestore) &&
            ignoreRule.isNullOrBlank()
        ) {
            error("Missing --rule=<RULE_ID> for $resolvedMode")
        }

        return CliOptions(
            mode = resolvedMode,
            deckArg = resolvedDeck,
            dirArg = dirArg?.takeIf { it.isNotEmpty() },
            slideRanges1Based = slidesRaw?.takeIf { it.isNotEmpty() }?.let(::parseSlideRanges),
            beatFilter = beatsRaw?.takeIf { it.isNotEmpty() }?.let(::parseBeatFilter),
            outArg = outArg?.takeIf { it.isNotEmpty() },
            fps = fps,
            backward = backward,
            checkOnly = checkOnly,
            motionBlur = motionBlur,
            size = size,
            theme = theme,
            jsonOutput = jsonOutput,
            failOn = failOn,
            insightsLevel = insightsLevel,
            playbackCheck = playbackCheck,
            visualCritique = visualCritique,
            styleGuideArg = styleGuideArg,
            styleGuideImportArg = styleGuideImportArg,
            styleGuideSelectArg = styleGuideSelectArg,
            frameBudgetMs = frameBudgetMs,
            playbackBackend = playbackBackend,
            beforeText = beforeText,
            afterText = afterText,
            slideIdArg = slideIdArg,
            nodeIdArg = nodeIdArg,
            ignoreRule = ignoreRule,
            ignoreScope = ignoreScope,
            ignoreNote = ignoreNote,
            deleteWhenEmpty = deleteWhenEmpty,
            includeTaken = includeTaken,
            storyboardDirArg = storyboardDirArg?.takeIf { it.isNotEmpty() },
            resolveCommentId = resolveCommentId?.takeIf { it.isNotEmpty() },
            resolution = resolution,
            reviewStatus = reviewStatus,
            reviewTimeoutMillis = reviewTimeoutMillis,
        )
    }

    /** The lint options that only `--playback-check` reads. */
    private val playbackCheckOptions = setOf("--fps", "--size", "--frame-budget-ms", "--playback-backend")

    /** Fails when [args] give any of [options], which lint reads only together with [needed]. */
    private fun refuseWithout(needed: String, args: Array<String>, options: Set<String>) {
        val given = args.map { it.substringBefore('=') }.filter { it in options }.distinct()
        if (given.isEmpty()) return
        val verb = if (given.size == 1) "works" else "work"
        error("${given.joinToString(" and ")} only $verb with $needed. Add $needed, or drop ${given.joinToString(" and ")}.")
    }

    internal fun parseSize(raw: String): IntSize {
        val parts = raw.lowercase().split('x')
        require(parts.size == 2) { "Invalid --size '$raw' (expected WxH, e.g. 1280x720 or 1920x1080)" }
        val w = parts[0].trim().toIntOrNull() ?: error("Invalid width in --size '$raw'")
        val h = parts[1].trim().toIntOrNull() ?: error("Invalid height in --size '$raw'")
        require(w > 0 && h > 0) { "--size dimensions must be positive, got ${w}x${h}" }
        return IntSize(w, h)
    }

    internal fun parseSlideRanges(raw: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        for (token in raw.split(',')) {
            val part = token.trim()
            if (part.isEmpty()) continue
            val dashParts = if (".." in part) part.split("..") else part.split('-')
            when (dashParts.size) {
                1 -> {
                    val n = dashParts[0].trim().toIntOrNull()
                        ?: error("Invalid slide number '$part' in --slides=$raw")
                    require(n >= 1) { "Slide numbers are 1-based, got $n" }
                    ranges += n..n
                }
                2 -> {
                    val a = dashParts[0].trim().toIntOrNull()
                        ?: error("Invalid range start '$part' in --slides=$raw")
                    val b = dashParts[1].trim().toIntOrNull()
                        ?: error("Invalid range end '$part' in --slides=$raw")
                    require(a >= 1 && b >= a) { "Invalid slide range '$part' in --slides=$raw" }
                    ranges += a..b
                }
                else -> error("Invalid slide range '$part' in --slides=$raw")
            }
        }
        require(ranges.isNotEmpty()) { "--slides must specify at least one slide index" }
        return ranges
    }

    private fun parseBeatFilter(raw: String): Set<Int> {
        val out = linkedSetOf<Int>()
        for (token in raw.split(',')) {
            val n = token.trim().toIntOrNull() ?: error("Invalid beat index '$token' in --beats=$raw")
            require(n >= 0) { "Beat indices must be >= 0, got $n" }
            out += n
        }
        require(out.isNotEmpty()) { "--beats must specify at least one beat index" }
        return out
    }

    internal data class ResolvedDeckInput(
        val entry: DeckEntry,
        val source: DeckSource,
        val decksDir: Path?,
        val decodeResult: DeckDecodeResult,
        /**
         * SHA-256 of the exact bytes that were decoded, for a deck read from a file; null for a
         * packaged deck. A caller that writes the deck back compares it with the file on disk first.
         */
        val fingerprint: String? = null,
    )

    internal fun resolveValidatedTheme(document: DeckDocument, requestedTheme: String): String {
        val exact = document.themes.keys.firstOrNull { it == requestedTheme }
        if (exact != null) return exact
        val caseInsensitive = document.themes.keys.firstOrNull { it.equals(requestedTheme, ignoreCase = true) }
        if (caseInsensitive != null) return caseInsensitive
        val available = document.themes.keys.sorted()
        val availableText = if (available.isEmpty()) "<none>" else available.joinToString(", ")
        error("Unknown theme '$requestedTheme' for deck '${document.id}'. Available themes: $availableText")
    }

    private fun resolveAndDecodeDeck(options: CliOptions): ResolvedDeckInput =
        resolveAndDecodeDeck(options.deckArg, options.dirArg)

    /** Where the deck named by [deckArg] and [dirArg] comes from, without reading it. */
    internal data class DeckLocation(val entry: DeckEntry, val source: DeckSource, val decksDir: Path?)

    /**
     * The command router's view of [args], parsed exactly as [runCli] parses them. [mode] is
     * `magic-move-pairs`, `capture` or a mode of this tool (`Lint`, `InsightsIgnoreList`, ...).
     * Null when the arguments do not parse.
     */
    internal data class RoutingView(
        val mode: String,
        val deckArg: String?,
        val dirArg: String?,
        val insightsAll: Boolean = false,
        val playbackCheck: Boolean = false,
        val visualCritique: Boolean = false,
    )

    internal fun routingView(args: Array<String>): RoutingView? = when {
        DeckAgentCliCapture.handles(args) -> RoutingView("capture", null, null)
        DeckMagicMovePairsCli.handles(args) ->
            DeckMagicMovePairsCli.deckArgs(args).let { (deck, dir) -> RoutingView("magic-move-pairs", deck, dir) }
        DeckFontCli.handles(args) -> RoutingView("font", null, null)
        DeckDocumentFileCli.handles(args) -> RoutingView("document", null, null)
        else -> runCatching { parseArgs(args) }.getOrNull()?.let { parsed ->
            RoutingView(
                mode = parsed.mode.name,
                deckArg = parsed.deckArg,
                dirArg = parsed.dirArg,
                insightsAll = parsed.insightsLevel == InsightsLevel.All,
                playbackCheck = parsed.playbackCheck,
                visualCritique = parsed.visualCritique,
            )
        }
    }

    /**
     * The error [runCli] would report for [args] before it does any work, or null. It follows the
     * same order as [runCli]: captures, magic-move-pairs and the font tools check their own
     * arguments, and help needs none. Nothing runs.
     */
    internal fun argumentError(args: Array<String>): String? = when {
        DeckAgentCliCapture.handles(args) -> DeckAgentCliCapture.argumentError(args)
        DeckMagicMovePairsCli.handles(args) -> DeckMagicMovePairsCli.argumentError(args)
        DeckFontCli.handles(args) -> DeckFontCli.argumentError(args)
        DeckDocumentFileCli.handles(args) -> DeckDocumentFileCli.argumentError(args)
        "--help" in args || "-h" in args || args.isEmpty() -> null
        else -> runCatching { parseArgs(args) }.exceptionOrNull()?.let { it.message ?: it::class.simpleName }
    }

    /** Finds the deck as [resolveAndDecodeDeck] does; the command router uses it to compare decks. */
    internal fun locateDeck(deckArg: String, dirArg: String?): DeckLocation {
        val deckPathCandidate = Path.of(deckArg)
        val isDirectPath = deckArg.endsWith(".deck.json") ||
            deckArg.endsWith(".json") ||
            Files.isRegularFile(deckPathCandidate)
        val decksDir = if (isDirectPath) resolveDefaultDecksDirectory(dirArg) else requestedDecksDirectory(dirArg)

        val entry = if (isDirectPath) {
            require(Files.isRegularFile(deckPathCandidate)) {
                "Deck file not found: ${deckPathCandidate.toAbsolutePath().normalize()}"
            }
            DeckEntry.forExternalFile(deckPathCandidate)
        } else {
            val catalog = DeckCatalog.discoverEntries(decksDir)
            DeckCatalog.byIdOrNull(deckArg, catalog)
                ?: error(
                    "Unknown deck '$deckArg'. Available: ${catalog.joinToString { it.id }}",
                )
        }

        val source = resolveDeckSource(entry, decksDir?.toAbsolutePath()?.toString())
        return DeckLocation(entry, source, decksDir)
    }

    internal fun resolveAndDecodeDeck(deckArg: String, dirArg: String?): ResolvedDeckInput {
        val (entry, source, decksDir) = locateDeck(deckArg, dirArg)
        var fingerprint: String? = null
        val decodeResult = when (source) {
            is DeckSource.File -> {
                val rawBytes = Files.readAllBytes(source.file)
                fingerprint = DeckFileSync.sha256Hex(rawBytes)
                val deckDir = source.file.parent
                val assetsDir = source.assetsDir
                decodeDeckBytes(
                    bytes = rawBytes,
                    specimens = entry.specimens,
                    effects = BuildEffectRegistry.Standard,
                    migrations = DeckMigrations.Default,
                    assetExists = { src ->
                        assetExistsOnDiskOrClasspath(entry.id, src, deckDir, assetsDir)
                    },
                )
            }
            is DeckSource.Resource -> loadClasspathDeckDecodeResult(entry)
        }
        return ResolvedDeckInput(
            entry = entry,
            source = source,
            decksDir = decksDir,
            decodeResult = decodeResult,
            fingerprint = fingerprint,
        )
    }

    internal fun assetExistsOnDiskOrClasspath(
        deckId: String,
        src: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): Boolean {
        val norm = src.trim().removePrefix("/")
        if (norm.isEmpty()) return false
        fun isRegularFileInside(baseDir: Path?): Boolean {
            if (baseDir == null) return false
            val base = baseDir.toAbsolutePath().normalize()
            val resolved = runCatching { base.resolve(norm).normalize() }.getOrNull() ?: return false
            return resolved.startsWith(base) && Files.isRegularFile(resolved)
        }
        if (isRegularFileInside(assetsDir)) return true
        if (deckDir != null) {
            if (isRegularFileInside(deckDir.resolve("$deckId.assets"))) return true
            if (isRegularFileInside(deckDir)) return true
        }
        if (norm.split('/', '\\').any { it == ".." }) return false
        val cl = DeckAgentCli::class.java.classLoader
        return cl.getResource("decks/$deckId.assets/$norm") != null || cl.getResource(norm) != null
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun runRenderSlides(options: CliOptions): Int {
        val resolved = runCatching { resolveAndDecodeDeck(options) }.getOrElse { err ->
            System.err.println("Error: ${err.message}")
            return 1
        }
        val doc = when (val dec = resolved.decodeResult) {
            is DeckDecodeResult.Success -> dec.document
            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                System.err.println("Error: ${dec.message}")
                return 1
            }
            is DeckDecodeResult.Failure -> {
                printDeckErrors(resolved.source, dec.errors)
                return 1
            }
        }

        val nonSkipped = doc.playedSlides()
        if (nonSkipped.isEmpty()) {
            System.err.println("Deck '${doc.id}' has no non-skipped slides to render.")
            return 1
        }
        val size = options.size ?: defaultPictureSize(doc.stage)

        val selectedIndices0 = if (options.slideRanges1Based != null) {
            val set = LinkedHashSet<Int>()
            for (range in options.slideRanges1Based) {
                for (oneBased in range) {
                    val zeroBased = oneBased - 1
                    if (zeroBased !in nonSkipped.indices) {
                        System.err.println("Slide S$oneBased out of range for deck '${doc.id}' (${nonSkipped.size} non-skipped slides)")
                        return 1
                    }
                    set += zeroBased
                }
            }
            set.toList()
        } else {
            nonSkipped.indices.toList()
        }

        val outDir = options.outArg?.let { Path.of(it).toAbsolutePath().normalize() }
            ?: defaultRenderOutDir(doc.id)
        val themeName = if (options.theme != null) {
            runCatching { resolveValidatedTheme(doc, options.theme) }.getOrElse { err ->
                System.err.println("Error: ${err.message}")
                return 1
            }
        } else {
            DocumentThemeResolver.resolveActiveThemeName(doc)
        }
        val hasMatchingBeats = selectedIndices0.any { sceneIdx ->
            val beatCount = nonSkipped[sceneIdx].beats.size.coerceAtLeast(1)
            (0 until beatCount).any { options.beatFilter == null || it in options.beatFilter }
        }
        if (!hasMatchingBeats) {
            System.err.println(
                "Error: no beats matched --beats=${options.beatFilter?.sorted()?.joinToString(",") ?: ""} " +
                    "for selected slide(s) in '${doc.id}'.",
            )
            return 1
        }
        DeckFileWrites.folderProblem(outDir)?.let { problem ->
            System.err.println("Error: Cannot write to the output folder: $problem")
            return 1
        }
        unmatchedBeatsNote(options.beatFilter, selectedIndices0.map { nonSkipped[it] })?.let(System.err::println)
        Files.createDirectories(outDir)
        val manifestPath = outDir.resolve("manifest.json")
        // An earlier render's manifest would describe a mix of old and new pictures if this one stops halfway.
        Files.deleteIfExists(manifestPath)
        val storyboard = buildHeadlessStoryboard(
            entry = resolved.entry,
            source = resolved.source,
            document = doc,
            themeName = themeName,
            forVideo = false,
            decksDir = resolved.decksDir,
        )

        val firstSlideIdx = selectedIndices0.first()
        val firstBeatIdx = (0 until nonSkipped[firstSlideIdx].beats.size.coerceAtLeast(1))
            .firstOrNull { options.beatFilter == null || it in options.beatFilter }
            ?: 0
        val initialIndex = Storyboard.Index(firstSlideIdx, firstBeatIdx)

        val manifestSlides = mutableListOf<RenderManifestSlide>()
        val byKey = linkedMapOf<String, String>()
        // Drive the scene on the AWT event thread, where Compose posts its delayed layout-rect
        // callbacks, so a callback never runs in the middle of a frame (see OffscreenSceneThread).
        OffscreenSceneThread.invokeAndWait {
            lateinit var animaticRef: Animatic
            lateinit var scopeRef: CoroutineScope
            val sceneFailure = OffscreenSceneFailure()
            val scene = ImageComposeScene(
                width = size.width,
                height = size.height,
                density = storyboard.format.density,
                coroutineContext = OffscreenSceneThread.dispatcher + sceneFailure,
            ) {
                scopeRef = rememberCoroutineScope()
                val animatic = rememberAnimatic(initialIndex = initialIndex, storyboard = { storyboard })
                animaticRef = animatic
                CenteredEasel(animatic)
            }

            val info = ImageInfo(size.width, size.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
            val bitmap = Bitmap().apply { allocPixels(info) }
            var tick = 0L
            fun nextNanos(): Long = (tick++) * 16_000_000L

            try {
                scene.render(nextNanos()).close()
                var initialSettle = 0
                while (scene.hasInvalidations() && initialSettle < 3) {
                    scene.render(nextNanos()).close()
                    initialSettle++
                }

                for (sceneIdx in selectedIndices0) {
                    val slide = nonSkipped[sceneIdx]
                    val beatCount = slide.beats.size.coerceAtLeast(1)
                    val beatEntries = mutableListOf<RenderManifestBeat>()
                    for (beatIdx in 0 until beatCount) {
                        if (options.beatFilter != null && beatIdx !in options.beatFilter) continue
                        val target = Storyboard.Index(sceneIdx, beatIdx)
                        if (animaticRef.currentIndex != target) {
                            val jumpJob = scopeRef.launch { animaticRef.jumpTo(target) }
                            var pump = 0
                            while (!jumpJob.isCompleted && pump++ < 200) {
                                scene.render(nextNanos()).close()
                            }
                            check(jumpJob.isCompleted) {
                                "Timed out pumping jumpTo($target) after $pump frames"
                            }
                        }
                        scene.render(nextNanos()).close()
                        var settle = 0
                        while (scene.hasInvalidations() && settle < 3) {
                            scene.render(nextNanos()).close()
                            settle++
                        }
                        scene.render(nextNanos()).close()
                        val skiaImage = scene.render(nextNanos())
                        val pngBytes = try {
                            sceneFailure.throwIfFailed()
                            check(skiaImage.readPixels(bitmap, 0, 0)) {
                                "Failed to read pixels for slide ${slide.id} beat $beatIdx"
                            }
                            val rgba = bitmap.readPixels(info, size.width * 4, 0, 0)
                                ?: error("Failed to extract RGBA bytes for slide ${slide.id} beat $beatIdx")
                            SkiaImage.makeRaster(info, rgba, size.width * 4).use { raster ->
                                raster.encodeToData(EncodedImageFormat.PNG)?.bytes
                                    ?: error("Failed to encode PNG for slide ${slide.id} beat $beatIdx")
                            }
                        } finally {
                            skiaImage.close()
                        }

                        val safeSlideId = slide.id.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                        val fileName = String.format(Locale.US, "%03d-%s-b%02d.png", sceneIdx + 1, safeSlideId, beatIdx)
                        val pngPath = outDir.resolve(fileName)
                        Files.write(pngPath, pngBytes)
                        val absPngPath = pngPath.toString()
                        beatEntries += RenderManifestBeat(
                            beat = beatIdx,
                            png = fileName,
                            path = absPngPath,
                        )
                        byKey["${slide.id}/$beatIdx"] = absPngPath
                    }
                    manifestSlides += RenderManifestSlide(
                        slideNumber = sceneIdx + 1,
                        slideId = slide.id,
                        title = slideDisplayTitle(slide, sceneIdx + 1),
                        beats = beatEntries,
                    )
                }
            } finally {
                bitmap.close()
                scene.close()
            }
        }

        if (byKey.isEmpty()) {
            System.err.println(
                "Error: no beats matched --beats=${options.beatFilter?.sorted()?.joinToString(",") ?: ""} " +
                    "for selected slide(s) in '${doc.id}'.",
            )
            return 1
        }

        val manifest = RenderManifest(
            deckId = doc.id,
            title = doc.title.ifBlank { resolved.entry.title },
            theme = themeName,
            width = size.width,
            height = size.height,
            slides = manifestSlides,
            byKey = byKey,
        )
        Files.writeString(manifestPath, prettyJson.encodeToString(manifest) + "\n", StandardCharsets.UTF_8)
        println("Rendered ${byKey.size} PNG(s) for '${doc.id}' (${size.width}x${size.height}) -> $manifestPath")
        olderRendersNote(outDir, manifestSlides)?.let(System.err::println)
        return 0
    }

    private fun runExportVideo(options: CliOptions): Int {
        val resolved = runCatching { resolveAndDecodeDeck(options) }.getOrElse { err ->
            System.err.println("Error: ${err.message}")
            return 1
        }
        val rawDoc = when (val dec = resolved.decodeResult) {
            is DeckDecodeResult.Success -> dec.document
            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                System.err.println("Error: ${dec.message}")
                return 1
            }
            is DeckDecodeResult.Failure -> {
                printDeckErrors(resolved.source, dec.errors)
                return 1
            }
        }

        val prepared = runCatching {
            prepareExportDocument(rawDoc, options.slideRanges1Based)
        }.getOrElse { err ->
            System.err.println("Error: ${err.message}")
            return 1
        }
        if (prepared.slides.isEmpty()) {
            System.err.println("Deck '${rawDoc.id}' has no non-skipped slides to export.")
            return 1
        }
        val size = options.size ?: defaultPictureSize(rawDoc.stage)

        val (mp4Path, spansTsvPath) = defaultVideoOutPaths(rawDoc.id, options.outArg)

        val themeName = if (options.theme != null) {
            runCatching { resolveValidatedTheme(prepared.document, options.theme) }.getOrElse { err ->
                System.err.println("Error: ${err.message}")
                return 1
            }
        } else {
            DocumentThemeResolver.resolveActiveThemeName(prepared.document)
        }
        if (!options.checkOnly) {
            videoOutProblem(mp4Path, spansTsvPath, options.outArg)?.let { problem ->
                System.err.println("Error: Cannot write the video: $problem")
                return 1
            }
            Files.createDirectories(mp4Path.parent)
        }
        val storyboard = buildHeadlessStoryboard(
            entry = resolved.entry,
            source = resolved.source,
            document = prepared.document,
            themeName = themeName,
            forVideo = true,
            decksDir = resolved.decksDir,
        )

        val exportFps = options.fps ?: 30
        val recordedSpans = ArrayList<ExportedBeatSpan>(storyboard.indices.size)
        val startNanos = System.nanoTime()
        val flashCheck = VideoFlashCheck(writesVideo = !options.checkOnly)
        val exporter = videoExporterFactory(
            exportFps,
            { idx -> exportHoldDurationInternal(prepared.document, idx, backward = options.backward) },
            size,
            { span ->
                val slideInfo = prepared.slides.getOrNull(span.index.sceneIndex)
                val slideId = slideInfo?.slide?.id ?: "s${span.index.sceneIndex + 1}"
                val origNum = slideInfo?.originalSlideNumber1Based ?: (span.index.sceneIndex + 1)
                val slideTitle = slideInfo?.slide?.let { slideDisplayTitle(it, origNum) } ?: slideId
                recordedSpans += ExportedBeatSpan(
                    beatOrdinal = span.beatOrdinal,
                    originalSlideNumber1Based = origNum,
                    slideId = slideId,
                    slideTitle = slideTitle,
                    beatIndex = span.index.frameIndex,
                    span = span,
                )
            },
            options.backward,
            flashCheck,
            options.motionBlur,
        )

        println(
            (if (options.checkOnly) "Checking" else "Exporting") +
                " '${rawDoc.id}' (${prepared.slides.size} slide(s), ${storyboard.indices.size} beat(s), " +
                "${size.width}x${size.height} @ ${exportFps}fps" +
                (if (options.backward) ", backward" else "") +
                options.motionBlur?.let { ", motion blur with ${it.samples} samples" }.orEmpty() + ")" + if (options.checkOnly) "" else " -> $mp4Path",
        )
        runBlocking {
            exporter.exportAsMp4(storyboard, mp4Path)
        }
        when (val status = exporter.status) {
            is ExportStatus.Failed -> {
                System.err.println("Error: Video export failed: ${status.message.removePrefix("MP4 export failed: ")}")
                return 1
            }

            is ExportStatus.Exporting -> {
                System.err.println("Error: Video export did not complete cleanly: ${status.message}")
                return 1
            }

            null -> Unit
        }
        if (options.checkOnly) {
            flashCheck.printCheckOnlyResult(rawDoc.id, recordedSpans)
            return 0
        }
        if (!Files.isRegularFile(mp4Path)) {
            System.err.println("Error: Video export produced no output file at $mp4Path")
            return 1
        }
        writeExportSpansTsvInternal(spansTsvPath, recordedSpans, flashCheck::label)

        val totalFrames = recordedSpans.lastOrNull()?.span?.endFrameExclusive ?: 0
        val wallSec = (System.nanoTime() - startNanos) / 1_000_000_000.0
        val videoSec = totalFrames.toDouble() / exportFps
        println(
            String.format(
                Locale.US,
                "Exported %s (%d frames, %.2fs video in %.1fs wall) + %s",
                mp4Path,
                totalFrames,
                videoSec,
                wallSec,
                spansTsvPath,
            ),
        )
        flashCheck.printWarnings(recordedSpans)
        return 0
    }

    internal fun buildHeadlessStoryboard(
        entry: DeckEntry,
        source: DeckSource,
        document: DeckDocument,
        themeName: String,
        forVideo: Boolean,
        decksDir: Path?,
        loopOriginMillis: (loopId: String, rawMs: Long) -> Long? = { _, _ -> null },
        playheadSlideTiming: ((slideId: String) -> PlayheadSlideTiming?)? = null,
        heldRestOriginMillis: () -> Long? = { null },
    ): Storyboard {
        val hostTheme = resolveDeckTheme(document, themeName)
        val isDark = !hostTheme.isLight

        val stageDecorator = ContentDecorator { inner ->
            DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                CiacolaJewelTheme(isDark = isDark) {
                    DeckHostTheme(hostTheme) {
                        inner()
                    }
                }
            }
        }

        val assetsRootDir = when (source) {
            is DeckSource.File -> (source.assetsDir ?: source.file.toAbsolutePath().normalize().parent)?.toString()
            is DeckSource.Resource -> entry.assetsResourceDir
        }
        val fontsDir = resolveDeckFontsDir(source) ?: decksDir?.toString()
        val session = if (!forVideo) RenderSession.forStill(documentSnapshot = document) else RenderSession.forVideo(
            document, loopActivationOriginMillis = loopOriginMillis, playheadSlideTiming = playheadSlideTiming, heldRestOriginMillis = heldRestOriginMillis,
        )
        val config = DocumentRenderConfig(
            themeName = themeName,
            specimens = entry.specimens,
            reducedMotion = !forVideo,
            assetsRootDir = assetsRootDir,
            fontsDir = fontsDir,
            isEditMode = false,
            keyboardController = null,
            stageDecorator = stageDecorator,
        )
        return buildDocumentStoryboard(session = session, config = config)
    }

    internal data class IndexedSlide(
        val originalSlideNumber1Based: Int,
        val slide: SlideSpec,
    )

    internal data class PreparedExport(
        val document: DeckDocument,
        val slides: List<IndexedSlide>,
    )

    internal fun defaultRenderOutDir(deckId: String): Path {
        val safeId = sanitizeDeckId(deckId, fallback = "deck")
        return Path.of("build/ciacola-slides/$safeId").toAbsolutePath().normalize()
    }

    internal fun defaultVideoOutPaths(deckId: String, outArg: String?): Pair<Path, Path> {
        val safeId = sanitizeDeckId(deckId, fallback = "deck")
        val outArgPath = outArg?.let { Path.of(it).toAbsolutePath().normalize() }
        // The top of the disk (`/`) has no file name.
        val fileName = outArgPath?.fileName?.toString()
        return if (fileName != null && fileName.endsWith(".mp4", ignoreCase = true)) {
            val parent = outArgPath.parent ?: Path.of(".").toAbsolutePath().normalize()
            val stem = fileName.replace(Mp4ExtensionRegex, "")
            outArgPath to parent.resolve("$stem.spans.tsv")
        } else {
            val dir = outArgPath ?: Path.of("build/ciacola-video/$safeId").toAbsolutePath().normalize()
            dir.resolve("$safeId.mp4") to dir.resolve("$safeId.spans.tsv")
        }
    }

    /** Why the video and its spans file cannot be written, or null. The export itself finds out only at its end. */
    private fun videoOutProblem(mp4: Path, spansTsv: Path, outArg: String?): String? =
        otherVideoFormatProblem(outArg) ?: DeckFileWrites.folderProblem(mp4.parent)
            ?: listOf(mp4, spansTsv).firstOrNull { Files.isDirectory(it) }?.let { "$it is a folder." }

    internal fun prepareExportDocument(
        source: DeckDocument,
        slideRanges1Based: List<IntRange>?,
    ): PreparedExport = prepareExportDocumentInternal(source, slideRanges1Based)

    internal fun exportHoldDuration(
        document: DeckDocument,
        index: Storyboard.Index,
        intraSlideHoldMs: Long = 1_000L,
        slideChangeHoldMs: Long = 2_000L,
    ): Duration = exportHoldDurationInternal(document, index, intraSlideHoldMs, slideChangeHoldMs)

}
