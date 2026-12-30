package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.slideDisplayTitle
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.InsightsTrend
import dev.sebastiano.ciacola.inspector.insights.InsightsTrendStore
import dev.sebastiano.ciacola.inspector.insights.SpeakerStyleGuide
import dev.sebastiano.ciacola.inspector.insights.StyleGuideException
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneException
import dev.sebastiano.ciacola.inspector.insights.resolveInsightsConfig
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckCopyInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintStats
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintReport
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlinx.coroutines.runBlocking

import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds

internal data class LintCliRequest(
    val deckArg: String,
    val dirArg: String?,
    val slideRanges1Based: List<IntRange>?,
    val theme: String?,
    val jsonOutput: Boolean,
    val failOn: LintFailThreshold,
    val insightsLevel: InsightsLevel,
    val playbackCheck: Boolean = false,
    val visualCritique: Boolean = false,
    /** `--style-guide` value (library ID or Markdown path); `null` uses the picked guide. */
    val styleGuide: String? = null,
    val frameBudgetMs: Double = PlaybackFrameBudgetThresholds.DEFAULT_FRAME_BUDGET_MS,
    val playbackBackend: PlaybackBackend = PlaybackBackend.Raster,
    val playbackFps: Int = 60,
    val playbackSize: IntSize = IntSize(1280, 720),
)

internal object DeckAgentCliLint {

    fun runLint(request: LintCliRequest): Int {
        // Before any work: the lint and the playback check can take minutes.
        if (request.visualCritique && request.insightsLevel != InsightsLevel.All) {
            return emitLintCliError(
                request = request,
                code = "VISUAL_CRITIQUE_REQUIRES_ALL",
                message = "--visual-critique needs --insights=all (a configured SystemOne model).",
            )
        }
        val resolved = runCatching {
            DeckAgentCli.resolveAndDecodeDeck(request.deckArg, request.dirArg)
        }.getOrElse { err ->
            return emitLintCliError(request, code = "DECK_OPEN_ERROR", message = err.message ?: "Failed to open deck")
        }
        val deckFileLabel = when (val src = resolved.source) {
            is DeckSource.File -> src.file.toString()
            is DeckSource.Resource -> "classpath:${src.resourcePath}"
        }

        val success = when (val dec = resolved.decodeResult) {
            is DeckDecodeResult.Success -> dec
            is DeckDecodeResult.ReadOnlyNewerFormat -> {
                return emitLintDecodeFailure(
                    jsonOutput = request.jsonOutput,
                    deckId = resolved.entry.id,
                    deckFile = deckFileLabel,
                    title = resolved.entry.title,
                    issues = listOf(
                        DocumentIssue(
                            severity = IssueSeverity.LoadError,
                            code = "NEWER_FORMAT",
                            address = "<root>",
                            message = dec.message,
                        ),
                    ),
                )
            }
            is DeckDecodeResult.Failure -> {
                return emitLintDecodeFailure(
                    jsonOutput = request.jsonOutput,
                    deckId = resolved.entry.id,
                    deckFile = deckFileLabel,
                    title = resolved.entry.title,
                    issues = dec.errors,
                )
            }
        }

        val doc = success.document
        val themeNames = if (request.theme != null) {
            val validated = runCatching { DeckAgentCli.resolveValidatedTheme(doc, request.theme) }.getOrElse { err ->
                return emitLintCliError(request, code = "INVALID_THEME", message = err.message ?: "Invalid theme")
            }
            listOf(validated)
        } else {
            doc.themes.keys.toList().ifEmpty { listOf(DocumentThemeResolver.resolveActiveThemeName(doc)) }
        }
        val deckDir = (resolved.source as? DeckSource.File)?.file?.parent ?: resolved.decksDir
        val assetsDir = (resolved.source as? DeckSource.File)?.assetsDir
            ?: resolved.decksDir?.resolve("${resolved.entry.id}.assets")?.takeIf { Files.isDirectory(it) }

        val selectedIndices = request.slideRanges1Based?.let { ranges ->
            runCatching { resolveDocumentSlideIndices(doc, ranges) }.getOrElse { err ->
                return emitLintCliError(
                    request = request,
                    code = "INVALID_SLIDES",
                    message = err.message ?: "Invalid --slides selection",
                )
            }
        }
        val ignoreStore = resolved.source.resolveInsightsIgnoreStore()
        val includeStructural = request.insightsLevel != InsightsLevel.Off
        val report: DocumentLintReport = runCatching {
            runBlocking {
                DocumentDeckLintEngine(
                    specimens = resolved.entry.specimens,
                    effects = BuildEffectRegistry.Standard,
                ).use { engine ->
                    if (selectedIndices == null) {
                        engine.lintFullDeck(
                            document = doc,
                            themeNames = themeNames,
                            deckDir = deckDir,
                            assetsDir = assetsDir,
                            ignoreStore = ignoreStore,
                            includeStructuralInsights = includeStructural,
                        )
                    } else {
                        lintSelectedSlides(
                            engine = engine,
                            document = doc,
                            selectedIndices = selectedIndices,
                            themeNames = themeNames,
                            deckDir = deckDir,
                            assetsDir = assetsDir,
                            ignoreStore = ignoreStore,
                            includeStructuralInsights = includeStructural,
                        )
                    }
                }
            }
        }.getOrElse { err ->
            return emitLintCliError(
                request = request,
                code = "LINT_RUNTIME_ERROR",
                message = err.message ?: "Lint engine error",
            )
        }

        val allCopyInsights: List<DocumentLintIssue> = if (request.insightsLevel == InsightsLevel.All) {
            val insightsConfig = runCatching { resolveInsightsConfig() }.getOrElse { err ->
                return emitLintCliError(
                    request = request,
                    code = "INSIGHTS_CONFIG_ERROR",
                    message = err.message ?: "Failed to resolve SystemOne configuration",
                )
            }
            try {
                runBlocking {
                    DeckInsightsCli.evaluatorFactory(CiacolaAppPaths.current()).use { evaluator ->
                        DocumentDeckCopyInsights.evaluateDocument(
                            document = doc,
                            config = insightsConfig,
                            evaluator = evaluator,
                            slideIndices = selectedIndices,
                        )
                    }
                }
            } catch (cal: SystemOneCalibrationException) {
                return emitLintCliError(
                    request = request,
                    code = "SYSTEMONE_CALIBRATION_FAILED",
                    message = cal.message ?: "Configured SystemOne model failed calibration",
                )
            } catch (err: SystemOneException) {
                return emitLintCliError(
                    request = request,
                    code = "SYSTEMONE_ERROR",
                    message = err.message ?: "SystemOne evaluation failed",
                )
            } catch (err: Exception) {
                return emitLintCliError(
                    request = request,
                    code = "INSIGHTS_RUNTIME_ERROR",
                    message = err.message ?: "Insights evaluation failed",
                )
            }
        } else {
            emptyList()
        }

        val copyInsights = if (ignoreStore == null || allCopyInsights.isEmpty()) {
            allCopyInsights
        } else {
            ignoreStore.filterUnignored(allCopyInsights, ruleOf = { it.code }, slideIdOf = { it.slideId }, nodeIdOf = { it.nodeId })
        }

        val playbackProfile: PlaybackProfileResult? = if (request.playbackCheck) {
            runCatching {
                // Without --theme, `themeNames` holds every theme in file order: measure the one the deck opens in.
                val activeThemeForPlayback = request.theme?.let { themeNames.first() } ?: DocumentThemeResolver.resolveActiveThemeName(doc)
                DeckPlaybackPerformanceCli.profileDeckPlayback(
                    entry = resolved.entry,
                    source = resolved.source,
                    document = doc,
                    themeName = activeThemeForPlayback,
                    slideIndices0Based = selectedIndices,
                    decksDir = resolved.decksDir,
                    ignoreStore = ignoreStore,
                    targetFps = request.playbackFps,
                    frameBudgetMs = request.frameBudgetMs,
                    widthPx = request.playbackSize.width,
                    heightPx = request.playbackSize.height,
                    backend = request.playbackBackend,
                )
            }.getOrElse { err ->
                return emitLintCliError(
                    request = request,
                    code = "PLAYBACK_PROFILE_ERROR",
                    message = err.message ?: "Headless playback profiling failed",
                )
            }
        } else {
            null
        }
        val playbackInsights = playbackProfile?.issues.orEmpty()

        var styleGuide: SpeakerStyleGuide? = null
        val visualInsights: List<DocumentLintIssue> = if (request.visualCritique) {
            styleGuide = try {
                val library = DeckStyleGuidesCli.libraryFactory()
                request.styleGuide?.let(library::resolve) ?: library.selected()
            } catch (err: StyleGuideException) {
                return emitLintCliError(request, "STYLE_GUIDE_ERROR", err.message ?: "Style guide error")
            }
            try {
                runBlocking {
                    DeckVisualCritiqueCli.critique(
                        entry = resolved.entry,
                        source = resolved.source,
                        decksDir = resolved.decksDir,
                        document = doc,
                        themeName = request.theme?.let { themeNames.firstOrNull() },
                        config = resolveInsightsConfig(),
                        // Hidden findings count too: the critique must not repeat them in other words.
                        mechanicalIssues = report.issues + report.hiddenInsights + allCopyInsights,
                        slideIndices0Based = selectedIndices,
                        styleGuide = styleGuide,
                        ignoreStore = ignoreStore,
                    )
                }
            } catch (cal: SystemOneCalibrationException) {
                return emitLintCliError(request, "SYSTEMONE_CALIBRATION_FAILED", cal.message ?: "Visual calibration failed")
            } catch (err: SystemOneException) {
                return emitLintCliError(request, "SYSTEMONE_ERROR", err.message ?: "SystemOne evaluation failed")
            } catch (err: Exception) {
                return emitLintCliError(request, "VISUAL_CRITIQUE_ERROR", err.message ?: "Visual critique failed")
            }
        } else {
            emptyList()
        }

        val allIssues = (report.issues + copyInsights + playbackInsights + visualInsights)
            .distinctBy { it.id }
            .sortedWith(
                compareBy<DocumentLintIssue> { it.severity.ordinal }
                    .thenBy { it.slideIndex }
                    .thenBy { it.beatIndex }
                    .thenBy { it.code }
                    .thenBy { it.id },
            )

        val errors = allIssues.count { it.severity == LintSeverity.Error }
        val warnings = allIssues.count { it.severity == LintSeverity.Warning }
        val insights = allIssues.count { it.severity == LintSeverity.Insight }
        val failed = when (request.failOn) {
            LintFailThreshold.Error -> errors > 0
            LintFailThreshold.Warning -> errors > 0 || warnings > 0
            LintFailThreshold.Insight -> errors > 0 || warnings > 0 || insights > 0
        }
        // Full-deck checks with Insights on feed the deck's trend history, like Studio's Check Deck.
        val trend = if (request.insightsLevel != InsightsLevel.Off && selectedIndices == null) {
            runCatching {
                InsightsTrendStore(CiacolaAppPaths.current()).record(
                    InsightsTrend.snapshot(
                        doc, allIssues, InsightsTrend.ORIGIN_CLI, request.insightsLevel, themeNames,
                        hiddenIssues = report.hiddenInsights + (allCopyInsights - copyInsights.toSet()),
                    ),
                )
            }.getOrNull()
        } else {
            null
        }
        val nonSkippedSlides = doc.slides.filterNot { it.skipped }
        fun issueSlideNumber1Based(issue: DocumentLintIssue): Int {
            val nonSkippedIdx = nonSkippedSlides.indexOfFirst { it.id == issue.slideId }
            return if (nonSkippedIdx >= 0) nonSkippedIdx + 1 else issue.slideIndex + 1
        }

        if (request.jsonOutput) {
            val jsonReport = LintCliJsonReport(
                deckId = doc.id,
                title = doc.title.ifBlank { resolved.entry.title },
                deckFile = deckFileLabel,
                passed = !failed,
                errorCount = errors,
                warningCount = warnings,
                insightCount = insights,
                slidesAudited = report.stats.slidesAudited,
                beatsAudited = report.stats.beatsAudited,
                totalDurationMs = report.stats.totalDurationMs,
                issues = allIssues.map { issue ->
                    val slide = doc.slides.getOrNull(issue.slideIndex)
                    val slideNum = issueSlideNumber1Based(issue)
                    LintCliJsonIssue(
                        id = issue.id,
                        code = issue.code,
                        severity = issue.severity.name.lowercase(),
                        source = issue.source.name,
                        slideNumber = slideNum,
                        slideId = issue.slideId,
                        slideTitle = slide?.let { slideDisplayTitle(it, slideNum) }.orEmpty(),
                        beatIndex = issue.beatIndex,
                        nodeId = issue.nodeId,
                        themeName = issue.themeName,
                        title = issue.title,
                        detail = issue.detail,
                    )
                },
                trend = trend,
                styleGuide = styleGuide?.id,
                playbackBackend = playbackProfile?.backend,
                playbackBackendFallback = playbackProfile?.fallbackReason,
            )
            println(DeckAgentCli.prettyJson.encodeToString(jsonReport))
        } else {
            val insightsSuffix = if (request.insightsLevel != InsightsLevel.Off || insights > 0) {
                ", $insights insight(s)"
            } else {
                ""
            }
            println(
                "Lint '${doc.id}' ($deckFileLabel): $errors error(s), $warnings warning(s)$insightsSuffix " +
                    "across ${report.stats.slidesAudited} slide(s) / ${report.stats.beatsAudited} beat(s) " +
                    "in ${"%.1f".format(Locale.US, report.stats.totalDurationMs)} ms",
            )
            trend?.let {
                println("Trend: ${InsightsTrend.summary(it)} (${it.changedSlideCount} slide(s) changed)")
            }
            styleGuide?.let { println("Style guide: ${it.name} (${it.id})") }
            playbackProfile?.let { profile ->
                val fallback = profile.fallbackReason?.let { " (GPU requested, fell back: $it)" }.orEmpty()
                println("Playback backend: ${profile.backend}$fallback")
            }
            for (issue in allIssues) {
                val sev = when (issue.severity) {
                    LintSeverity.Error -> "ERROR"
                    LintSeverity.Warning -> "WARN"
                    LintSeverity.Insight -> "INSIGHT"
                }
                val slide = doc.slides.getOrNull(issue.slideIndex)
                val slideNum = issueSlideNumber1Based(issue)
                val slideLabel = slide?.let { slideDisplayTitle(it, slideNum) } ?: issue.slideId
                val addr = listOfNotNull(issue.slideId.takeIf { it.isNotBlank() }, issue.nodeId).joinToString("/")
                val themeSuffix = issue.themeName?.let { " [$it]" }.orEmpty()
                println(
                    "  [$sev] S${slideNum}:B${issue.beatIndex} \"$slideLabel\" " +
                        "${issue.code}$themeSuffix @ $addr: ${issue.title} — ${issue.detail}",
                )
            }
        }
        return if (failed) 1 else 0
    }

    private suspend fun lintSelectedSlides(
        engine: DocumentDeckLintEngine,
        document: DeckDocument,
        selectedIndices: List<Int>,
        themeNames: List<String>,
        deckDir: Path?,
        assetsDir: Path?,
        ignoreStore: InsightsIgnoreStore? = null,
        includeStructuralInsights: Boolean = true,
    ): DocumentLintReport {
        val mergedIssues = LinkedHashMap<String, DocumentLintIssue>()
        val hiddenInsights = LinkedHashMap<String, DocumentLintIssue>()
        var totalBeats = 0
        var totalMs = 0.0
        for (docSlideIdx in selectedIndices) {
            val r = engine.lintSingleSlide(
                document = document,
                slideIndex = docSlideIdx,
                themeNames = themeNames,
                deckDir = deckDir,
                assetsDir = assetsDir,
                ignoreStore = ignoreStore,
                includeStructuralInsights = includeStructuralInsights,
            )
            totalBeats += r.stats.beatsAudited
            totalMs += r.stats.totalDurationMs
            r.issues.forEach { mergedIssues.putIfAbsent(it.id, it) }
            r.hiddenInsights.forEach { hiddenInsights.putIfAbsent(it.id, it) }
        }
        return DocumentLintReport(
            issues = mergedIssues.values.toList(),
            hiddenInsights = hiddenInsights.values.toList(),
            stats = DocumentDeckLintStats(
                slidesAudited = selectedIndices.size,
                beatsAudited = totalBeats,
                totalDurationMs = totalMs,
            ),
        )
    }

    private fun resolveDocumentSlideIndices(
        document: DeckDocument,
        slideRanges1Based: List<IntRange>,
    ): List<Int> {
        val nonSkippedDocIndices = document.slides.indices.filter { !document.slides[it].skipped }
        val selected = LinkedHashSet<Int>()
        for (range in slideRanges1Based) {
            for (oneBased in range) {
                val zeroBased = oneBased - 1
                require(zeroBased in nonSkippedDocIndices.indices) {
                    "Slide S$oneBased out of range for deck '${document.id}' (${nonSkippedDocIndices.size} non-skipped slides)"
                }
                selected += nonSkippedDocIndices[zeroBased]
            }
        }
        return selected.toList()
    }

    private fun emitLintDecodeFailure(
        jsonOutput: Boolean,
        deckId: String,
        deckFile: String,
        title: String,
        issues: List<DocumentIssue>,
    ): Int {
        if (jsonOutput) {
            val jsonReport = LintCliJsonReport(
                deckId = deckId,
                title = title,
                deckFile = deckFile,
                passed = false,
                errorCount = issues.size,
                warningCount = 0,
                slidesAudited = 0,
                beatsAudited = 0,
                totalDurationMs = 0.0,
                issues = issues.mapIndexed { idx, issue ->
                    LintCliJsonIssue(
                        id = "decode-$idx-${issue.code}",
                        code = issue.code,
                        severity = "error",
                        source = "Decode",
                        slideNumber = 0,
                        slideId = issue.address,
                        slideTitle = "",
                        beatIndex = 0,
                        nodeId = null,
                        themeName = null,
                        title = issue.code,
                        detail = issue.message,
                    )
                },
            )
            println(DeckAgentCli.prettyJson.encodeToString(jsonReport))
        } else {
            System.err.println("Lint '$deckId' ($deckFile) decode failed with ${issues.size} error(s):")
            for (issue in issues) {
                System.err.println("  [${issue.severity}] ${issue.code} @ ${issue.address}: ${issue.message}")
            }
        }
        return 1
    }

    private fun emitLintCliError(request: LintCliRequest, code: String, message: String): Int {
        if (request.jsonOutput) {
            val jsonReport = LintCliJsonReport(
                deckId = request.deckArg,
                title = "",
                deckFile = request.deckArg,
                passed = false,
                errorCount = 1,
                warningCount = 0,
                slidesAudited = 0,
                beatsAudited = 0,
                totalDurationMs = 0.0,
                issues = listOf(
                    LintCliJsonIssue(
                        id = "cli-error",
                        code = code,
                        severity = "error",
                        source = "CLI",
                        slideNumber = 0,
                        slideId = "<root>",
                        slideTitle = "",
                        beatIndex = 0,
                        nodeId = null,
                        themeName = null,
                        title = code,
                        detail = message,
                    ),
                ),
            )
            println(DeckAgentCli.prettyJson.encodeToString(jsonReport))
        } else {
            System.err.println("Error [$code]: $message")
        }
        return 1
    }
}
