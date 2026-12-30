package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.lint.DeckBriefResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckVisualInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.visual.SlideStillCaptureCoordinator
import dev.sebastiano.ciacola.inspector.visual.VisualCaptureRequest
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Observable state of an on-demand visual critique run. */
@Immutable
sealed interface VisualCritiqueRunState {
    data object Idle : VisualCritiqueRunState

    /** Rendering changed slide stills. */
    data class Capturing(val done: Int, val total: Int) : VisualCritiqueRunState

    /** Running (or reusing) the visual calibration battery. */
    data object Calibrating : VisualCritiqueRunState

    /** Asking the visual checks; cached verdicts count as done immediately. */
    data class Critiquing(val done: Int, val total: Int) : VisualCritiqueRunState

    data class Completed(
        val findingCount: Int,
        val usedDeckBrief: Boolean,
        /** Numbers of the slides that could not be drawn, so that nothing looked at them. */
        val undrawnSlides: List<Int> = emptyList(),
    ) : VisualCritiqueRunState

    /** Cancelled by the user, or silently paused by Present mode (resumes when it ends). */
    data class Cancelled(val byPresentMode: Boolean) : VisualCritiqueRunState

    data class Failed(val message: String) : VisualCritiqueRunState
}

/**
 * Runs Hector's on-demand **Visual critique…**: captures the deck's slide stills in the active
 * theme, gates the configured model on the visual calibration battery, critiques the stills
 * unanchored (against the speaker's picked style guide too, with the deck brief and speaker notes
 * overriding it), then publishes [DocumentLintSource.VisualInsight] findings deduplicated against the
 * Tier 1/2 issues already shown in Issues.
 *
 * Stills and verdicts are cached, so a rerun only renders and asks about slides that changed.
 */
@Stable
class StudioVisualCritiqueController(
    private val insights: StudioInsightsController,
    private val coordinator: SlideStillCaptureCoordinator,
    private val specimens: DeckSpecimenRegistry,
    private val deckFileProvider: () -> Path?,
    /** Theme Studio is showing; `null` or a name the deck lacks falls back to the deck's active theme. */
    private val themeNameProvider: () -> String? = { null },
    private val evaluatorFactory: (CiacolaAppPaths, InsightsCredentialResolver) -> VisualCritiqueEvaluator =
        { paths, resolver -> VisualCritiqueEvaluator(appPaths = paths, credentialResolver = resolver) },
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AutoCloseable {

    private var runState: VisualCritiqueRunState by mutableStateOf(VisualCritiqueRunState.Idle)

    /** Where the last run is. A completed one counts the findings that Issues shows now, so Hide, Unhide and edits change it. */
    val state: VisualCritiqueRunState
        get() = when (val current = runState) {
            is VisualCritiqueRunState.Completed -> current.copy(findingCount = shownFindingCount())
            else -> current
        }

    private fun shownFindingCount(): Int = insights.lintController.issues.count { it.source == DocumentLintSource.VisualInsight }

    /** Guards [evaluatorHolder] and the change of [closed]: runs ask for the evaluator on the background dispatcher. */
    private val evaluatorLock = Any()
    private var evaluatorHolder: VisualCritiqueEvaluator? = null

    /**
     * The one evaluator of this controller, made when a run first needs it. A cancelled run can still get
     * here after [close]. It then stops, because nothing would close an evaluator made for it.
     */
    private val evaluator: VisualCritiqueEvaluator
        get() = synchronized(evaluatorLock) {
            if (closed) throw CancellationException("The visual critique is closed")
            evaluatorHolder
                ?: evaluatorFactory(insights.appPaths, insights.credentialResolver).also { evaluatorHolder = it }
        }

    private var job: Job? = null
    private var runId = 0L
    private var resumeAfterPresent = false
    private var closed = false

    val isRunning: Boolean
        get() = job?.isActive == true

    /** `true` when Hector is at `All` with a configured model, so a critique can run. */
    val canRun: Boolean
        get() = !closed && insights.level == InsightsLevel.All && insights.isModelConfigured

    /** Starts a full-deck visual critique, replacing a running one. No-op while presenting. */
    fun start(scope: CoroutineScope) {
        if (closed) return
        if (insights.isPaused || insights.lintController.isPaused || insights.credentialGate.isPresenting) {
            resumeAfterPresent = true
            return
        }
        if (!canRun) {
            runState = VisualCritiqueRunState.Failed("Set Insights to All and configure a model to run a visual critique.")
            return
        }
        job?.cancel()
        resumeAfterPresent = false
        val currentRun = ++runId
        val lintController = insights.lintController
        val config = insights.config.normalized()
        val (doc, _) = lintController.store.committedSnapshot()
        val themeName = themeNameProvider()?.takeIf { it.isNotBlank() && it in doc.themes }
            ?: DocumentThemeResolver.resolveActiveThemeName(doc)
        // Hidden findings count too: the author does not want to read the same problem in other words.
        val mechanical = lintController.allIssues.filter { it.source != DocumentLintSource.VisualInsight }
        val deckFile = deckFileProvider()
        val styleGuide = insights.styleGuides.selected
        runState = VisualCritiqueRunState.Capturing(0, 0)

        val launched = scope.launch(start = CoroutineStart.LAZY) {
            // Progress arrives on the background dispatcher. This scope's thread, which also cancels runs,
            // checks the run and writes the state: a cancel can never land between the two and be overwritten.
            fun update(next: VisualCritiqueRunState) {
                launch { if (runId == currentRun) runState = next }
            }

            try {
                val (findings, usedBrief, undrawn) = withContext(backgroundDispatcher) {
                    val capture = coordinator.capture(doc, VisualCaptureRequest(themeNames = listOf(themeName))) { done, total ->
                        update(VisualCritiqueRunState.Capturing(done, total))
                    }
                    update(VisualCritiqueRunState.Calibrating)
                    val calibration = evaluator.calibrate(config)
                    if (!calibration.passed) {
                        throw SystemOneCalibrationException(
                            calibration,
                            formatCalibrationFailureMessage(calibration, config, evaluator.logger.logFile, checkStopped = true),
                        )
                    }
                    val brief = DeckBriefResolver.resolve(deckFile, doc.id)
                    val issues = DocumentDeckVisualInsights.evaluate(
                        document = doc,
                        themeName = themeName,
                        stills = capture.allStills,
                        config = config,
                        evaluator = evaluator,
                        specimens = specimens,
                        deckBrief = brief,
                        styleGuide = styleGuide?.criticExcerpt,
                        mechanicalIssues = mechanical,
                        // The lint controller hides matching findings itself and keeps them for Show Hidden.
                        ignoreStore = null,
                        assetFingerprints = { _, index -> capture.assetFingerprints[index].orEmpty() },
                        onProgress = { done, total -> update(VisualCritiqueRunState.Critiquing(done, total)) },
                    )
                    val failedIds = capture.failed.keys.mapTo(HashSet()) { it.slideId }
                    Triple(issues, brief != null, doc.slides.indices.filter { doc.slides[it].id in failedIds }.map { it + 1 })
                }
                if (runId == currentRun && !closed) {
                    if (insights.level == InsightsLevel.All) {
                        insights.lintController.replaceVisualInsights(findings)
                        // Count what Issues shows: hidden findings and those of slides edited meanwhile are not there.
                        runState = VisualCritiqueRunState.Completed(shownFindingCount(), usedBrief, undrawn)
                    } else {
                        runState = VisualCritiqueRunState.Idle
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (deferred: SystemOneCredentialDeferredException) {
                // Presenting started before the credential was known: stop silently and rerun afterwards.
                if (runId == currentRun && !closed) {
                    resumeAfterPresent = true
                    runState = VisualCritiqueRunState.Cancelled(byPresentMode = true)
                }
            } catch (t: Throwable) {
                if (runId == currentRun && !closed) {
                    val message = formatConnectionErrorMessage(t, config)
                    runState = VisualCritiqueRunState.Failed(message)
                    runCatching {
                        withContext(backgroundDispatcher) { evaluator.logger.warn("Visual critique stopped: $message") }
                    }
                }
            } finally {
                if (runId == currentRun) job = null
            }
        }
        job = launched
        launched.start()
    }

    /** User cancel. Completed stills and verdicts stay cached for the next run. */
    fun cancel() {
        if (!isRunning) return
        runId++
        job?.cancel()
        job = null
        resumeAfterPresent = false
        runState = VisualCritiqueRunState.Cancelled(byPresentMode = false)
    }

    /**
     * Insights left `All`: stops a running critique and returns to idle, since visual findings
     * only exist at `All`.
     */
    fun stopForLevelChange() {
        runId++
        job?.cancel()
        job = null
        resumeAfterPresent = false
        runState = VisualCritiqueRunState.Idle
    }

    /** Silent pause when Present mode starts; the run restarts from its caches afterwards. */
    fun pauseForPresenting() {
        if (!isRunning) return
        runId++
        job?.cancel()
        job = null
        resumeAfterPresent = true
        runState = VisualCritiqueRunState.Cancelled(byPresentMode = true)
    }

    fun resumeAfterPresenting(scope: CoroutineScope) {
        if (!resumeAfterPresent || closed) return
        resumeAfterPresent = false
        if (canRun) start(scope) else runState = VisualCritiqueRunState.Idle
    }

    override fun close() {
        runId++
        job?.cancel()
        job = null
        val open = synchronized(evaluatorLock) {
            closed = true
            evaluatorHolder.also { evaluatorHolder = null }
        }
        open?.close()
    }
}
