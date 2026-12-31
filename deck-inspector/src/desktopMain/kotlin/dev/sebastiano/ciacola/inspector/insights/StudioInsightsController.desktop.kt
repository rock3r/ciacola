package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.copyInsightContentFingerprint
import dev.sebastiano.ciacola.inspector.lint.drawnSlide
import dev.sebastiano.ciacola.inspector.lint.textsCheckedOnHub
import dev.sebastiano.ciacola.inspector.lint.visibleTextsAtBeat
import java.awt.Desktop
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Inline outcome shown below `Test Connection` in the Insights Settings panel. */
@Immutable
sealed interface InsightsTestConnectionState {
    data object Idle : InsightsTestConnectionState
    data object Testing : InsightsTestConnectionState
    data class Success(val message: String) : InsightsTestConnectionState
    data class Error(val message: String) : InsightsTestConnectionState
}

/**
 * Coordinates Studio's Hector state (`Off | Structure | All`), `insights.json` persistence,
 * Present-mode pause/resume for Tier 2 copy checks, verdict cache maintenance, and connection
 * testing against `/v1/systemone`.
 *
 * Credential helpers that can show an authorization prompt (`op://`, `!command`) only run through
 * [credentialGate]: never while presenting, never at startup, and at most once per launch.
 */
@Stable
class StudioInsightsController(
    var lintController: DocumentDeckLintController,
    val appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
    val configStore: InsightsConfigStore = InsightsConfigStore(appPaths),
    val credentialResolver: InsightsCredentialResolver = InsightsCredentialResolver(),
    private val evaluatorFactory: (CiacolaAppPaths, InsightsCredentialResolver) -> SystemOneInsightsEvaluator =
        { paths, resolver -> SystemOneInsightsEvaluator(appPaths = paths, credentialResolver = resolver) },
    private val logOpener: (Path) -> InsightsLogOpenResult = ::defaultOpenInsightsLogLocation,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val trendStore: InsightsTrendStore = InsightsTrendStore(appPaths),
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val modelLister: InsightsModelLister = InsightsModelLister(credentialResolver),
) : AutoCloseable {

    /**
     * The single gate for prompting credential helpers. Present-mode pause and resume update it,
     * and every scheduler here checks it before starting work that may need a credential.
     */
    val credentialGate: InsightsCredentialGate
        get() = credentialResolver.gate

    private var evaluatorHolder: SystemOneInsightsEvaluator? = null
    private val evaluator: SystemOneInsightsEvaluator
        get() = evaluatorHolder ?: evaluatorFactory(appPaths, credentialResolver).also { evaluatorHolder = it }

    var config: InsightsConfig by mutableStateOf(configStore.load())
        private set

    var configPersistedOnDisk: Boolean by mutableStateOf(Files.isRegularFile(configStore.configFile))
        private set

    var configLoadWarning: String? by mutableStateOf(configStore.lastLoadWarning)
        private set

    var testConnectionState: InsightsTestConnectionState by mutableStateOf(InsightsTestConnectionState.Idle)
        private set

    var cacheClearFeedback: String? by mutableStateOf(null)
        private set

    var logOpenFeedback: String? by mutableStateOf(null)
        private set

    var isPaused: Boolean by mutableStateOf(false)
        private set

    var isRunningCopyInsights: Boolean by mutableStateOf(false)
        private set

    var copyInsightsError: String? by mutableStateOf(null)
        private set

    /** Hector's on-demand visual critique for the open deck, paused and resumed with Present mode. */
    var visualCritique: StudioVisualCritiqueController? by mutableStateOf(null)

    /** The speaker's style guides for the visual critique, shared by every deck. */
    val styleGuides: StudioStyleGuides by lazy { StudioStyleGuides(StyleGuideLibrary(appPaths)) }

    /**
     * `true` when the latest copy-insights check attempt in `All` mode stopped with an error and
     * no newer copy check has succeeded or cleared the error.
     */
    val hasCopyInsightsError: Boolean
        get() = copyInsightsError != null && !isRunningCopyInsights

    /**
     * What changed since the previous comparable full-deck check of this deck, from its trend
     * snapshot; `null` before a second check, after switching decks, and after a check that recorded none.
     */
    var lastTrendDelta: InsightsTrendDelta? by mutableStateOf(null)
        private set

    var cacheEntryCount: Int by mutableIntStateOf(runCatching { evaluator.verdictCache.entryCount() }.getOrDefault(0))
        private set

    private var resolvedCredentialConfigKey: CredentialCacheKey? by mutableStateOf(null)
    private var resolvedCredentialValid: Boolean by mutableStateOf(false)

    /**
     * Set when a prompting credential (`op://`, `!command`) was not looked up because no Insights
     * action asked for it yet. It counts as configured: the first check resolves it.
     */
    private var deferredCredentialConfigKey: CredentialCacheKey? by mutableStateOf(null)

    private var closed: Boolean = false
    private val backgroundScope = CoroutineScope(SupervisorJob() + backgroundDispatcher)
    private var credentialJob: Job? = null
    private var testJob: Job? = null
    private var testRunId: Long = 0L
    private var copyJob: Job? = null
    private var copyRunId: Long = 0L
    private var hasPausedCopyCheck: Boolean = false
    private var pausedCopyScope: PendingCopyRun? = null

    /** The deck that the running copy check reads. */
    private var copyRunDocument: DeckDocument? = null
    private var trendRunId: Long = 0L

    /** Model names the provider offers, suggested by the Model field when listing works. */
    val modelCatalog: InsightsModelCatalog = InsightsModelCatalog(backgroundScope) { modelLister.listModels(it) }

    private data class CredentialCacheKey(
        val provider: InsightsProviderKind,
        val endpointUrl: String,
        val apiKey: String?,
        val model: String,
    )

    /** A copy check of the whole deck, or of slide [slideId]. While it waits, slides can move, so it keeps no position. */
    private data class PendingCopyRun(
        val fullDeck: Boolean,
        val slideId: String?,
        val themeNames: List<String>,
    )

    init {
        syncLintControllerStructuralFlag()
        // Startup never runs a prompting helper; it only reuses a result this launch already has.
        refreshCredentialAvailabilityAsync(allowPrompt = false)
    }

    val level: InsightsLevel
        get() = config.level

    /**
     * `true` when [config] has enough non-empty endpoint, model (or server-selected model support),
     * and verified/non-blocking credential details to send `/v1/systemone` checks under
     * [InsightsLevel.All]. Never executes blocking credential helpers synchronously on Compose reads.
     */
    val isModelConfigured: Boolean
        get() = computeIsModelConfigured(forCheck = false)

    val logFile: Path
        get() = appPaths.logDir.resolve(INSIGHTS_LOG_FILE_NAME)

    fun bindLintController(next: DocumentDeckLintController) {
        if (lintController !== next) {
            cancelCopyCheck()
            copyInsightsError = null
            trendRunId++
            lastTrendDelta = null
            lintController = next
        }
        syncLintControllerStructuralFlag()
    }

    /**
     * Switches Insights level (`Off | Structure | All`), saves to `insights.json`, and updates the
     * live lint controller immediately.
     */
    fun selectLevel(
        nextLevel: InsightsLevel,
        scope: CoroutineScope? = null,
        currentSlideIndex: Int = 0,
        themeNames: List<String> = emptyList(),
    ) {
        val prevLevel = config.level
        if (prevLevel == nextLevel && configPersistedOnDisk) return
        val updated = config.copy(level = nextLevel).normalized()
        persistConfig(updated)
        syncLintControllerStructuralFlag()
        copyInsightsError = null
        if (nextLevel != InsightsLevel.All) visualCritique?.stopForLevelChange()

        if (nextLevel == InsightsLevel.Off) {
            cancelCopyCheck()
            lintController.clearInsightIssues()
            return
        }
        if (nextLevel == InsightsLevel.Structure) {
            cancelCopyCheck()
            lintController.replaceCopyInsights(emptyList())
            lintController.replaceVisualInsights(emptyList())
        }
        if (scope != null && !isPaused && !lintController.isPaused) {
            val shouldRefresh = lintController.auditScope != LintAuditScope.None || prevLevel == InsightsLevel.Off
            if (shouldRefresh) {
                when (lintController.auditScope) {
                    LintAuditScope.Deck -> checkDeck(scope, themeNames)
                    LintAuditScope.Slide, LintAuditScope.None -> checkSlide(scope, currentSlideIndex, themeNames)
                }
            }
        }
    }

    /**
     * Updates the saved backend configuration (`Provider`, `Endpoint`, `Model`, `API key`,
     * `Samples`) atomically to `CiacolaAppPaths.configDir/insights.json`.
     */
    fun updateBackendSettings(
        provider: InsightsProviderKind = config.provider,
        endpoint: String = config.endpoint,
        model: String = config.model,
        apiKey: String? = config.apiKey,
        samples: Int = config.samples,
    ) {
        val next = config.copy(
            provider = provider,
            endpoint = endpoint,
            model = model,
            apiKey = apiKey,
            samples = samples,
            backendConfigured = true,
        ).normalized()
        if (next == config && configPersistedOnDisk) return
        if (next.apiKey != config.apiKey) {
            // Setting or editing the reference invalidates what this launch remembered for it.
            credentialResolver.forgetRemembered(config)
            credentialResolver.forgetRemembered(next)
        }
        val endpointOrModelChanged = next.provider != config.provider ||
            next.resolvedEndpointSafely() != config.resolvedEndpointSafely() ||
            next.resolvedRequestModel() != config.resolvedRequestModel() ||
            next.apiKey != config.apiKey
        persistConfig(next)
        if (endpointOrModelChanged) {
            testRunId++
            testJob?.cancel()
            testJob = null
            cancelCopyCheck()
            // A running critique holds the old settings: it would go on sending slides to the old backend.
            visualCritique?.cancel()
            testConnectionState = InsightsTestConnectionState.Idle
            copyInsightsError = null
            evaluatorHolder?.clearSessionCalibrationCache()
            resolvedCredentialConfigKey = null
            resolvedCredentialValid = false
            deferredCredentialConfigKey = null
            // The user just saved these settings in Studio, so a helper may prompt (never while presenting).
            refreshCredentialAvailabilityAsync(allowPrompt = true)
        }
    }

    /** The key of each provider that the author left, so it is back when they choose that provider again. In memory only. */
    private val keysOfLeftProviders = mutableMapOf<InsightsProviderKind, String?>()

    /**
     * Switches [provider], populating that provider's sensible default endpoint/model. The API key of the
     * provider before it stays behind: it must never be sent to another one.
     */
    fun selectProvider(provider: InsightsProviderKind) {
        if (config.provider == provider && config.backendConfigured && configPersistedOnDisk) return
        val prevProvider = config.provider
        val nextEndpoint = if (
            config.endpoint.isBlank() ||
            config.endpoint.trim() == prevProvider.defaultEndpoint
        ) {
            provider.defaultEndpoint
        } else if (provider.defaultEndpoint.isNotBlank() && config.endpoint.trim() == config.provider.defaultEndpoint) {
            provider.defaultEndpoint
        } else {
            provider.defaultEndpoint
        }
        val nextModel = when {
            provider.defaultModel.isNotEmpty() &&
                (config.model.isBlank() || config.model.trim() == prevProvider.defaultModel) -> provider.defaultModel
            provider == InsightsProviderKind.TypeSafeJev && config.model.trim() == prevProvider.defaultModel -> ""
            provider == InsightsProviderKind.Custom && config.model.trim() == prevProvider.defaultModel -> ""
            else -> config.model
        }
        if (provider != prevProvider) keysOfLeftProviders[prevProvider] = config.apiKey
        updateBackendSettings(
            provider = provider,
            endpoint = nextEndpoint,
            model = nextModel,
            apiKey = if (provider == prevProvider) config.apiKey else keysOfLeftProviders[provider],
        )
    }

    fun updateEndpoint(endpoint: String) {
        updateBackendSettings(endpoint = endpoint)
    }

    fun updateModel(model: String) {
        updateBackendSettings(model = model)
    }

    fun updateApiKey(apiKey: String) {
        updateBackendSettings(apiKey = normalizeInsightsFieldInput(apiKey).takeIf { it.isNotEmpty() })
    }

    fun updateSamples(samples: Int) {
        updateBackendSettings(samples = samples.coerceIn(1, 16))
    }

    /**
     * Runs connectivity + two-sided slide calibration check against the saved/current configuration,
     * surfacing one concise plain-English result while `insights.log` records the full trace.
     */
    fun testConnection(scope: CoroutineScope, overrideConfig: InsightsConfig? = null): Job {
        if (closed) return Job().apply { complete() }
        testJob?.cancel()
        val runId = ++testRunId
        val targetConfig = (overrideConfig ?: config).copy(backendConfigured = true).normalized()
        persistConfig(targetConfig)
        val targetCredentialKey = credentialCacheKeyFor(targetConfig)
        // An explicit test retries a helper that failed recently instead of reusing the failure.
        credentialResolver.forgetRememberedFailure(targetConfig)
        testConnectionState = InsightsTestConnectionState.Testing
        val job = scope.launch {
            val outcome = try {
                val calibration = withContext(backgroundDispatcher) {
                    evaluator.calibrate(
                        config = targetConfig,
                        force = true,
                        samplesPerItem = 1,
                    )
                }
                if (calibration.passed) {
                    InsightsTestConnectionState.Success("Connected — checks are working")
                } else {
                    InsightsTestConnectionState.Error(
                        formatCalibrationFailureMessage(calibration, targetConfig, evaluator.logger.logFile),
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                withContext(backgroundDispatcher) {
                    evaluator.logger.warn(
                        "Connection test failed for ${targetConfig.provider.displayName}: ${t.message ?: t::class.simpleName}",
                    )
                }
                InsightsTestConnectionState.Error(formatConnectionErrorMessage(t, targetConfig))
            }
            if (!closed && testRunId == runId && credentialCacheKeyFor(config.normalized()) == targetCredentialKey) {
                testConnectionState = outcome
                if (outcome is InsightsTestConnectionState.Success) {
                    modelCatalog.request(targetConfig, force = true)
                    if (targetCredentialKey != null) {
                        resolvedCredentialConfigKey = targetCredentialKey
                        resolvedCredentialValid = true
                        deferredCredentialConfigKey = null
                    }
                    copyInsightsError = null
                }
            }
        }
        if (job.isActive && testRunId == runId) {
            testJob = job
        } else if (testRunId == runId) {
            testJob = null
        }
        return job
    }

    fun clearVerdictCache() {
        val cleared = runCatching { evaluator.verdictCache.clear() }.getOrNull()
        evaluatorHolder?.clearSessionCalibrationCache()
        val left = runCatching { evaluator.verdictCache.entryCount() }.getOrNull()
        cacheEntryCount = left ?: 0
        cacheClearFeedback = verdictCacheClearMessage(cleared, left)
    }

    fun showLogsInFileManager() {
        val result = logOpener(logFile)
        logOpenFeedback = when (result) {
            InsightsLogOpenResult.Opened -> null
            is InsightsLogOpenResult.Failed -> result.message
        }
    }

    fun refreshCacheCount() {
        cacheEntryCount = runCatching { evaluator.verdictCache.entryCount() }.getOrDefault(0)
    }

    /** Runs deck-wide inspection matching the current Hector [level]. */
    fun checkDeck(
        scope: CoroutineScope,
        themeNames: List<String> = lintController.store.document.themes.keys.toList(),
    ) {
        if (closed) return
        if (level == InsightsLevel.Off) {
            val updated = config.copy(level = InsightsLevel.Structure).normalized()
            persistConfig(updated)
            syncLintControllerStructuralFlag()
        }
        val auditJob = lintController.startFullDeckAudit(scope = scope, themeNames = themeNames)
        val expectsCopy = level == InsightsLevel.All && hasConfiguredModelAndEndpoint()
        if (expectsCopy) {
            startCopyCheck(
                scope = scope,
                requested = PendingCopyRun(fullDeck = true, slideId = null, themeNames = themeNames),
            )
        } else {
            skipCopyCheck()
        }
        recordTrendWhenSettled(scope, auditJob, copyJob.takeIf { expectsCopy }, expectsCopy, themeNames)
    }

    /**
     * Records a trend snapshot once this full-deck check's audit (and copy check, at `All`) finish
     * cleanly on an unchanged deck, then publishes the delta. Paused, cancelled, failed or
     * superseded runs record nothing, so a partial result never reads as resolved findings.
     */
    private fun recordTrendWhenSettled(
        scope: CoroutineScope,
        auditJob: Job,
        copy: Job?,
        expectsCopy: Boolean,
        themeNames: List<String>,
    ) {
        val runId = ++trendRunId
        val runLevel = level
        val controller = lintController
        val (doc, revision) = controller.store.committedSnapshot()
        scope.launch {
            auditJob.join()
            // The audit has listed new findings, so the old delta no longer describes the list. A cancelled audit lists none.
            if (runId == trendRunId && !auditJob.isCancelled) lastTrendDelta = null
            // An `All` snapshot needs its copy check: without a usable model it would read as resolved copy findings.
            if (runLevel == InsightsLevel.All && (!expectsCopy || copy == null)) return@launch
            copy?.join()
            val clean = runId == trendRunId && !closed && !isPaused && !controller.isPaused &&
                !auditJob.isCancelled && copy?.isCancelled != true &&
                lintController === controller && level == runLevel &&
                controller.auditScope == LintAuditScope.Deck && controller.lastError == null &&
                (!expectsCopy || copyInsightsError == null)
            if (!clean) return@launch
            val (liveDoc, liveRevision) = controller.store.committedSnapshot()
            if (liveRevision != revision || liveDoc !== doc) return@launch
            val snapshot = InsightsTrend.snapshot(
                doc, controller.issues, InsightsTrend.ORIGIN_STUDIO, runLevel, themeNames, clockMillis(),
                hiddenIssues = controller.hiddenIssues,
            )
            val delta = withContext(backgroundDispatcher) {
                runCatching { trendStore.record(snapshot) }
                    .onFailure { evaluator.logger.warn("Insights trend snapshot not saved: ${it.message}") }
            }
            if (runId == trendRunId && !closed) delta.onSuccess { lastTrendDelta = it }
        }
    }

    /** Cancels both the active/paused structural deck audit and any in-flight or paused copy check. */
    fun cancelActiveChecks() {
        lintController.cancelAudit()
        cancelCopyCheck()
    }

    /** Runs single-slide inspection matching the current Hector [level]. */
    fun checkSlide(
        scope: CoroutineScope,
        slideIndex: Int,
        themeNames: List<String> = lintController.store.document.themes.keys.toList(),
    ) {
        if (closed) return
        if (level == InsightsLevel.Off) {
            val updated = config.copy(level = InsightsLevel.Structure).normalized()
            persistConfig(updated)
            syncLintControllerStructuralFlag()
        }
        scope.launch {
            lintController.lintSlideNow(slideIndex = slideIndex, themeNames = themeNames)
        }
        val slides = lintController.store.document.slides
        if (level == InsightsLevel.All && hasConfiguredModelAndEndpoint()) {
            val slideId = slides.getOrNull(slideIndex.coerceIn(0, (slides.size - 1).coerceAtLeast(0)))?.id
            startCopyCheck(
                scope = scope,
                requested = PendingCopyRun(fullDeck = false, slideId = slideId, themeNames = themeNames),
            )
        } else {
            skipCopyCheck(keep = copyInsightsOutside(slides.getOrNull(slideIndex)?.id))
        }
    }

    /** Silent Present-mode lifecycle hook matching [DocumentDeckLintController.setPaused]. */
    fun setPaused(paused: Boolean, resumeScope: CoroutineScope) {
        if (paused) pauseForPresenting() else resumeAfterPresenting(resumeScope)
    }

    fun pauseForPresenting() {
        credentialGate.setPresenting(true)
        if (closed || isPaused) return
        isPaused = true
        visualCritique?.pauseForPresenting()
        if (isRunningCopyInsights && pausedCopyScope != null) {
            hasPausedCopyCheck = true
        }
        copyRunId++
        copyJob?.cancel()
        copyJob = null
        isRunningCopyInsights = false
    }

    fun resumeAfterPresenting(scope: CoroutineScope) {
        credentialGate.setPresenting(false)
        if (closed) {
            isPaused = false
            pausedCopyScope = null
            hasPausedCopyCheck = false
            return
        }
        isPaused = false
        visualCritique?.resumeAfterPresenting(scope)
        // The slide can be deleted while presenting, when the deck file changes on disk. Then nothing is left to check.
        val pending = pausedCopyScope?.takeIf { run ->
            hasPausedCopyCheck && (run.fullDeck || lintController.store.document.slides.any { it.id == run.slideId })
        }
        pausedCopyScope = null
        hasPausedCopyCheck = false
        if (pending != null && level == InsightsLevel.All && hasConfiguredModelAndEndpoint()) {
            startCopyCheck(scope, pending)
        }
    }

    private fun startCopyCheck(scope: CoroutineScope, requested: PendingCopyRun) {
        // A check of the whole deck that still runs or waits also covers a slide, so a slide never replaces it.
        val unfinishedDeckRun = pausedCopyScope?.takeIf { it.fullDeck && (isRunningCopyInsights || hasPausedCopyCheck) }
        val spec = if (requested.fullDeck) requested else unfinishedDeckRun ?: requested
        if (isPaused || lintController.isPaused || closed || credentialGate.isPresenting) {
            pausedCopyScope = spec
            hasPausedCopyCheck = true
            return
        }
        // It only has to start again when it reads an older version of the deck.
        if (spec !== requested && isRunningCopyInsights && copyRunDocument === lintController.store.committedSnapshot().first) return
        cancelCopyCheck()
        val runId = ++copyRunId
        pausedCopyScope = spec
        isRunningCopyInsights = true
        copyInsightsError = null
        val activeConfig = config.normalized()
        val expectedConfigKey = credentialCacheKeyFor(activeConfig)
        val (doc, _) = lintController.store.committedSnapshot()
        copyRunDocument = doc
        val activeThemeName = DocumentThemeResolver.resolveActiveThemeName(
            document = doc,
            requestedTheme = spec.themeNames.firstOrNull(),
        )
        val job = scope.launch {
            try {
                val (collected, entryCount) = withContext(backgroundDispatcher) {
                    val calibration = evaluator.calibrate(activeConfig, force = false)
                    if (!calibration.passed) {
                        throw SystemOneCalibrationException(
                            calibration,
                            formatCalibrationFailureMessage(calibration, activeConfig, evaluator.logger.logFile, checkStopped = true),
                        )
                    }
                    val issues = evaluateDocumentCopyInsights(
                        doc = doc,
                        spec = spec,
                        themeName = activeThemeName,
                        config = activeConfig,
                        evaluator = evaluator,
                        // The lint controller hides matching findings itself and keeps them for Show Hidden.
                        ignoreStore = null,
                    )
                    val updatedCacheCount = runCatching { evaluator.verdictCache.entryCount() }
                        .getOrDefault(cacheEntryCount)
                    issues to updatedCacheCount
                }
                val configMatches = credentialCacheKeyFor(config.normalized()) == expectedConfigKey
                // An edit made meanwhile only costs the findings on the text it changed: the lint
                // controller drops those itself and keeps the rest.
                if (copyRunId == runId && !isPaused && !closed && configMatches) {
                    if (spec.fullDeck) {
                        lintController.replaceCopyInsights(collected)
                    } else {
                        lintController.replaceCopyInsights(copyInsightsOutside(spec.slideId) + collected)
                    }
                    cacheEntryCount = entryCount
                    if (expectedConfigKey != null) recordCredentialAvailability(expectedConfigKey, CredentialResolution.Keyless)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (deferred: SystemOneCredentialDeferredException) {
                // Presenting started before the credential was known: park the check silently and
                // let resumeAfterPresenting run it again.
                if (copyRunId == runId && !closed) {
                    pausedCopyScope = spec
                    hasPausedCopyCheck = true
                }
            } catch (t: Throwable) {
                val configMatches = credentialCacheKeyFor(config.normalized()) == expectedConfigKey
                if (t is SystemOneCredentialException && configMatches && expectedConfigKey != null &&
                    isPromptingSpec(activeConfig.apiKey)
                ) {
                    // Only a prompting helper stays failed until the settings change or a test passes.
                    resolvedCredentialConfigKey = expectedConfigKey
                    resolvedCredentialValid = false
                    deferredCredentialConfigKey = null
                }
                if (copyRunId == runId && !isPaused && !closed && configMatches) {
                    val msg = formatConnectionErrorMessage(t, activeConfig)
                    copyInsightsError = msg
                    if (spec.fullDeck) {
                        lintController.replaceCopyInsights(emptyList())
                    } else {
                        lintController.replaceCopyInsights(copyInsightsOutside(spec.slideId))
                    }
                    withContext(backgroundDispatcher) {
                        evaluator.logger.warn("Insights copy check stopped: $msg")
                    }
                }
            } finally {
                if (copyRunId == runId) {
                    copyJob = null
                    copyRunDocument = null
                    isRunningCopyInsights = false
                    if (!hasPausedCopyCheck) pausedCopyScope = null
                }
            }
        }
        if (job.isActive && copyRunId == runId) {
            copyJob = job
        } else if (copyRunId == runId) {
            copyJob = null
            isRunningCopyInsights = false
        }
    }

    private fun cancelCopyCheck() {
        copyRunId++
        copyJob?.cancel()
        copyJob = null
        hasPausedCopyCheck = false
        pausedCopyScope = null
        copyRunDocument = null
        isRunningCopyInsights = false
    }

    /** The copy findings that a check of slide [slideId] leaves as they are. */
    private fun copyInsightsOutside(slideId: String?): List<DocumentLintIssue> = lintController.allIssues.filter {
        it.severity == LintSeverity.Insight && it.source == DocumentLintSource.CopyInsight && it.slideId != slideId
    }

    private fun persistConfig(next: InsightsConfig) {
        config = next
        if (configStore.save(next)) {
            configPersistedOnDisk = true
            configLoadWarning = configStore.lastLoadWarning
        } else {
            configLoadWarning = "Could not save Insights settings to ${configStore.configFile}."
        }
    }

    private fun syncLintControllerStructuralFlag() {
        lintController.updateIncludeStructuralInsights(config.level != InsightsLevel.Off)
    }

    /** For starting a check: a running lookup counts, and a failed key file or variable is read again. */
    private fun hasConfiguredModelAndEndpoint(): Boolean = computeIsModelConfigured(forCheck = true)

    private fun computeIsModelConfigured(forCheck: Boolean): Boolean {
        val current = config
        val connectionVerified = testConnectionState is InsightsTestConnectionState.Success
        if (!hasConfiguredEndpointAndModel(current, configPersistedOnDisk, connectionVerified)) {
            return false
        }
        val key = credentialCacheKeyFor(current) ?: return false
        if (InsightsConfig.isLoopbackEndpoint(key.endpointUrl) || connectionVerified) {
            return true
        }
        val spec = current.apiKey?.trim()?.takeIf { it.isNotEmpty() }
        if (spec != null && !isExternalCredentialSpec(spec)) {
            return true
        }
        if (resolvedCredentialConfigKey == key) {
            return resolvedCredentialValid || (forCheck && !isPromptingSpec(spec))
        }
        // A prompting credential not looked up yet: the first Insights action resolves it.
        return deferredCredentialConfigKey == key || (forCheck && credentialJob?.isActive == true)
    }

    private fun isPromptingSpec(spec: String?): Boolean =
        spec?.trim()?.let(InsightsCredentialResolver::isPromptingCredentialSpec) == true

    /** Clears copy findings, except [keep], for a check that did not start, and says why when the key is the reason. */
    private fun skipCopyCheck(keep: List<DocumentLintIssue> = emptyList()) {
        val key = credentialCacheKeyFor(config)
        val keyFailed = level == InsightsLevel.All && key != null &&
            resolvedCredentialConfigKey == key && !resolvedCredentialValid
        copyInsightsError = if (keyFailed) "Copy checks skipped: the API key could not be read. Use Test Connection to retry." else null
        lintController.replaceCopyInsights(keep)
    }

    /**
     * Updates whether the saved credential resolves. With [allowPrompt] `false`, or while
     * presenting, a prompting reference (`op://`, `!command`) is only answered from this launch's
     * remembered result; otherwise it is marked deferred and resolved by the first Insights action.
     */
    private fun refreshCredentialAvailabilityAsync(allowPrompt: Boolean) {
        if (closed) return
        credentialJob?.cancel()
        val snapshot = config.normalized()
        val key = credentialCacheKeyFor(snapshot)
        if (key == null) {
            resolvedCredentialConfigKey = null
            resolvedCredentialValid = false
            return
        }
        if (InsightsConfig.isLoopbackEndpoint(key.endpointUrl)) {
            resolvedCredentialConfigKey = key
            resolvedCredentialValid = true
            return
        }
        val spec = snapshot.apiKey?.trim()?.takeIf { it.isNotEmpty() }
        if (spec != null && !isExternalCredentialSpec(spec)) {
            resolvedCredentialConfigKey = key
            resolvedCredentialValid = true
            return
        }
        if (spec != null && InsightsCredentialResolver.isPromptingCredentialSpec(spec) &&
            (!allowPrompt || credentialGate.isPresenting)
        ) {
            recordCredentialAvailability(key, credentialResolver.resolve(snapshot, allowPrompt = false))
            return
        }
        credentialJob = backgroundScope.launch {
            val resolved = withContext(backgroundDispatcher) {
                credentialResolver.resolve(snapshot, allowPrompt = allowPrompt)
            }
            if (!closed && credentialCacheKeyFor(config.normalized()) == key) {
                recordCredentialAvailability(key, resolved)
            }
        }
    }

    private fun recordCredentialAvailability(key: CredentialCacheKey, resolved: CredentialResolution) {
        if (resolved is CredentialResolution.Deferred) {
            resolvedCredentialConfigKey = null
            resolvedCredentialValid = false
            deferredCredentialConfigKey = key
        } else {
            resolvedCredentialConfigKey = key
            resolvedCredentialValid = resolved !is CredentialResolution.MissingOrInvalid
            deferredCredentialConfigKey = null
        }
    }

    private fun credentialCacheKeyFor(cfg: InsightsConfig): CredentialCacheKey? {
        val endpoint = cfg.resolvedEndpointSafely() ?: return null
        return CredentialCacheKey(
            provider = cfg.provider,
            endpointUrl = endpoint,
            apiKey = cfg.apiKey?.trim()?.takeIf { it.isNotEmpty() },
            model = cfg.model.trim(),
        )
    }

    suspend fun awaitCredentialRefreshForTest() {
        credentialJob?.join()
    }

    suspend fun awaitCopyCheckForTest() {
        copyJob?.join()
    }

    override fun close() {
        closed = true
        testRunId++
        credentialJob?.cancel()
        credentialJob = null
        testJob?.cancel()
        testJob = null
        cancelCopyCheck()
        backgroundScope.cancel()
        modelLister.close()
        evaluatorHolder?.close()
        evaluatorHolder = null
    }

    private suspend fun evaluateDocumentCopyInsights(
        doc: DeckDocument,
        spec: PendingCopyRun,
        themeName: String,
        config: InsightsConfig,
        evaluator: SystemOneInsightsEvaluator,
        ignoreStore: InsightsIgnoreStore?,
    ): List<DocumentLintIssue> {
        val slidesToCheck = doc.slides.withIndex().filter { (_, slide) ->
            !slide.skipped && (spec.fullDeck || slide.id == spec.slideId)
        }
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(doc, themeName)
        val collected = mutableListOf<DocumentLintIssue>()
        for ((slideIndex, stored) in slidesToCheck) {
            currentCoroutineContext().ensureActive()
            // A return slide stores no elements: read what the stage draws, without the texts that the hub shows too.
            val slide = doc.drawnSlide(stored.id) ?: stored
            val onHub = textsCheckedOnHub(doc, stored, themeSpec)
            val beatCount = slide.beats.size.coerceAtLeast(1)
            val seenNodeTexts = HashMap<String, MutableSet<String>>()
            for (beatIndex in 0 until beatCount) {
                currentCoroutineContext().ensureActive()
                val visibleTextEntries = visibleTextsAtBeat(slide, beatIndex, doc, themeSpec)
                for (entry in visibleTextEntries) {
                    currentCoroutineContext().ensureActive()
                    val node = entry.node
                    val text = node.text?.value?.plainText?.trim().orEmpty()
                    if (text.isEmpty() || (node.id to text) in onHub) continue
                    val nodeSeen = seenNodeTexts.getOrPut(node.id) { HashSet() }
                    if (!nodeSeen.add(text)) continue
                    for (checkId in COPY_CHECK_IDS) {
                        currentCoroutineContext().ensureActive()
                        val verdict = evaluator.verdict(
                            config = config,
                            checkId = checkId,
                            input = SlideInsightsInput(slideText = text),
                            slideId = slide.id,
                        )
                        if (verdict.isVisibleToUser) {
                            val check = evaluator.battery.checkById(checkId)
                            val draft = DocumentLintIssue(
                                id = "copy-insight:${slide.id}:$beatIndex:${node.id}:$checkId",
                                code = checkId,
                                severity = LintSeverity.Insight,
                                source = DocumentLintSource.CopyInsight,
                                slideIndex = slideIndex,
                                slideId = slide.id,
                                beatIndex = beatIndex,
                                nodeId = node.id,
                                title = check?.title ?: "Copy feedback",
                                detail = check?.message ?: "Review this slide copy.",
                                stageBounds = entry.bounds,
                            )
                            collected += draft.copy(
                                evaluatedContentFingerprint = copyInsightContentFingerprint(doc, draft),
                            )
                        }
                    }
                }
                val beatNotes = slide.beats.getOrNull(beatIndex)?.notes?.trim().orEmpty()
                val beatSlideText = visibleTextEntries
                    .mapNotNull { it.node.text?.value?.plainText?.trim()?.takeIf(String::isNotEmpty) }
                    .joinToString("\n")
                if (beatNotes.isNotEmpty() && beatSlideText.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val checkId = SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY
                    val verdict = evaluator.verdict(
                        config = config,
                        checkId = checkId,
                        input = SlideInsightsInput(slideText = beatSlideText, notesText = beatNotes),
                        slideId = slide.id,
                    )
                    if (verdict.isVisibleToUser) {
                        val check = evaluator.battery.checkById(checkId)
                        val draft = DocumentLintIssue(
                            id = "copy-insight:${slide.id}:$beatIndex:speaker-notes:$checkId",
                            code = checkId,
                            severity = LintSeverity.Insight,
                            source = DocumentLintSource.CopyInsight,
                            slideIndex = slideIndex,
                            slideId = slide.id,
                            beatIndex = beatIndex,
                            nodeId = null,
                            title = check?.title ?: "Speaker notes feedback",
                            detail = check?.message ?: "Speaker notes closely repeat slide text.",
                            stageBounds = Rect.Zero,
                        )
                        collected += draft.copy(
                            evaluatedContentFingerprint = copyInsightContentFingerprint(doc, draft),
                        )
                    }
                }
            }
        }
        return if (ignoreStore == null || collected.isEmpty()) {
            collected
        } else {
            ignoreStore.filterUnignored(
                items = collected,
                ruleOf = { it.code },
                slideIdOf = { it.slideId },
                nodeIdOf = { it.nodeId },
            )
        }
    }

    companion object {
        internal val COPY_CHECK_IDS: List<String> = listOf(
            SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
            SlideInsightCheckIds.FORMULAIC_ANTITHESIS,
            SlideInsightCheckIds.STAGE_PROSE_WALL,
        )
    }
}

sealed interface InsightsLogOpenResult {
    data object Opened : InsightsLogOpenResult
    data class Failed(val message: String) : InsightsLogOpenResult
}

internal fun defaultOpenInsightsLogLocation(
    logFile: Path,
    osName: String = System.getProperty("os.name").orEmpty(),
): InsightsLogOpenResult {
    val targetFile = logFile.toAbsolutePath().normalize()
    val targetDir = targetFile.parent ?: targetFile
    runCatching { Files.createDirectories(targetDir) }
    return try {
        val osLower = osName.lowercase()
        when {
            Desktop.isDesktopSupported() -> {
                val desktop = Desktop.getDesktop()
                when {
                    Files.exists(targetFile) && desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) -> {
                        desktop.browseFileDirectory(targetFile.toFile())
                        InsightsLogOpenResult.Opened
                    }
                    desktop.isSupported(Desktop.Action.OPEN) -> {
                        desktop.open(targetDir.toFile())
                        InsightsLogOpenResult.Opened
                    }
                    osLower.contains("mac") -> launchRevealProcess(listOf("open", targetDir.toString()))
                    osLower.contains("linux") -> launchRevealProcess(listOf("xdg-open", targetDir.toString()))
                    else -> InsightsLogOpenResult.Failed("Open folder manually: $targetDir")
                }
            }
            osLower.contains("mac") -> launchRevealProcess(listOf("open", targetDir.toString()))
            osLower.contains("linux") -> launchRevealProcess(listOf("xdg-open", targetDir.toString()))
            else -> InsightsLogOpenResult.Failed("Open folder manually: $targetDir")
        }
    } catch (err: Exception) {
        InsightsLogOpenResult.Failed(err.message ?: "Could not open logs folder: $targetDir")
    }
}

private fun launchRevealProcess(command: List<String>): InsightsLogOpenResult = try {
    ProcessBuilder(command).start()
    InsightsLogOpenResult.Opened
} catch (err: IOException) {
    InsightsLogOpenResult.Failed(err.message ?: "Could not open logs folder.")
}

fun showLogsButtonLabel(osName: String = System.getProperty("os.name").orEmpty()): String {
    val lower = osName.lowercase()
    return when {
        "mac" in lower -> "Show logs in Finder"
        "win" in lower -> "Show logs in Explorer"
        else -> "Show logs in file manager"
    }
}

internal fun supportsServerSelectedModel(provider: InsightsProviderKind): Boolean =
    provider == InsightsProviderKind.TypeSafeJev

private fun hasConfiguredEndpointAndModel(
    config: InsightsConfig,
    configSavedOnDisk: Boolean,
    connectionVerified: Boolean,
): Boolean {
    if (!connectionVerified && (!configSavedOnDisk || !config.hasExplicitBackendConfiguration())) return false
    if (!config.hasValidEndpoint()) return false
    return config.resolvedRequestModel() != null ||
        config.model.trim().isNotEmpty() ||
        supportsServerSelectedModel(config.provider)
}

internal fun isExternalCredentialSpec(spec: String): Boolean =
    spec.startsWith("op://") ||
        spec.startsWith("!") ||
        spec.startsWith("env:", ignoreCase = true) ||
        spec.startsWith("$") ||
        spec.startsWith("~/") ||
        spec.startsWith("~\\") ||
        spec == "~" ||
        spec.startsWith("file://", ignoreCase = true) ||
        spec.startsWith("/") ||
        spec.startsWith("./") ||
        spec.startsWith("../") ||
        spec.startsWith(".\\") ||
        spec.startsWith("..\\") ||
        spec.startsWith("\\\\") ||
        spec.startsWith("%") ||
        WINDOWS_DRIVE_PREFIX_REGEX.containsMatchIn(spec)

private val WINDOWS_DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:[/\\\\]")

internal fun formatConnectionErrorMessage(error: Throwable, config: InsightsConfig): String = when (error) {
    is SystemOneCalibrationException -> formatCalibrationFailureMessage(error.calibrationResult, config, checkStopped = true)
    is SystemOneCredentialException ->
        error.message?.takeIf { it.isNotBlank() }
            ?: "Missing or invalid API key for ${config.provider.displayName}. Check API key and insights.log."
    is SystemOneConfigurationException ->
        error.message?.takeIf { it.isNotBlank() }
            ?: "Invalid endpoint or model settings. Check Endpoint and insights.log."
    is SystemOneTimeoutException ->
        "Timed out waiting for ${config.provider.displayName}. Verify the server is running and check insights.log."
    is SystemOneHttpException -> when (error.statusCode) {
        401, 403 -> "Authentication failed (HTTP ${error.statusCode}). Check the API key and insights.log."
        404 -> "Endpoint returned HTTP 404. Verify the URL path and check insights.log."
        else -> "Server returned HTTP ${error.statusCode}. Check Endpoint and insights.log."
    }
    is SystemOneProtocolException ->
        "Studio could not read the answer of the server. Check Endpoint, Model, and insights.log."
    else -> {
        val root = generateSequence(error) { it.cause }.last()
        when (root) {
            is ConnectException ->
                "Could not connect to ${config.provider.displayName}. Make sure the server is running and check insights.log."
            is UnknownHostException ->
                "Studio could not find the server. Check the Endpoint URL and your network connection."
            is SSLException ->
                "Studio could not make a secure connection. Check the Endpoint URL and the certificate of the server. Details are in insights.log."
            else ->
                error.message?.takeIf { it.isNotBlank() }
                    ?: "Connection test failed. See insights.log for details."
        }
    }
}

/**
 * Says that the model is connected but did not do well in Ciacola's own tests, or that some test requests
 * failed. Each case is in [logFile]. A check does not run with such a model, so [checkStopped] says that.
 */
internal fun formatCalibrationFailureMessage(
    result: CalibrationResult,
    config: InsightsConfig,
    logFile: Path? = null,
    checkStopped: Boolean = false,
): String {
    val modelName = config.model.trim().ifEmpty { result.resolvedModel ?: "selected model" }
    val where = logFile?.toString() ?: INSIGHTS_LOG_FILE_NAME
    val failed = result.erroredCount
    val answered = result.totalCount - failed
    val allowedMisses = result.totalCount - result.requiredCorrectCount
    val stopped = if (checkStopped) " Studio did not run this check." else ""
    val more = "The full results are in $where."
    if (failed > 0 && answered - result.correctCount <= allowedMisses) {
        // The answers that arrived are good enough: the requests are the problem, not the model.
        return "Connected, but $failed of ${result.totalCount} test requests to \"$modelName\" failed.$stopped " +
            "Check the server and try again. $more"
    }
    val requests = when (failed) {
        0 -> ""
        1 -> " 1 test request failed."
        else -> " $failed test requests failed."
    }
    val vary = if (checkStopped) ".$stopped" else ", so its results may vary."
    return "Connected. \"$modelName\" did not do very well in our own tests$vary " +
        "It got ${result.correctCount} of ${result.totalCount} right, and Studio looks for at least " +
        "${result.requiredCorrectCount}.$requests $more"
}

private fun InsightsConfig.resolvedEndpointSafely(): String? =
    runCatching { resolvedEndpointUrl() }.getOrNull()
