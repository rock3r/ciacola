package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKeyEdits
import dev.sebastiano.ciacola.document.render.DocumentFontFilesRevision
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDocument
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Compose-observable controller wrapping [DocumentDeckLintEngine] and [DeckDocumentStore] for
 * single-slide and cancellable time-sliced full-deck audits, with pause/resume support while
 * presenting.
 *
 * The checks that the user starts from the Issues panel ([checkDeck], [checkSlide]) run in a scope
 * that this controller owns, on [ownerContext]. They keep running when the panel leaves
 * composition, and [close] cancels them.
 */
@Stable
class DocumentDeckLintController(
    val store: DeckDocumentStore,
    engine: DocumentDeckLintEngine = DocumentDeckLintEngine(),
    var deckDir: Path? = null,
    var assetsDir: Path? = null,
    ignoreStore: InsightsIgnoreStore? = null,
    private val externalEditWarningsProvider: () -> List<DocumentIssue> = { emptyList() },
    ownerContext: CoroutineContext = Dispatchers.Main,
) : AutoCloseable {

    // Owns the checks that the Issues panel and the Linter window start, so they outlive the UI's
    // composition. [close] cancels it.
    internal val ownScope: CoroutineScope = CoroutineScope(SupervisorJob() + ownerContext)

    private var ignoreStoreBacking: InsightsIgnoreStore? by mutableStateOf(ignoreStore)

    // Checks run without hide rules: this controller sorts hidden findings into [hiddenIssues].
    private val unfilteredIgnoreStore: InsightsIgnoreStore = InsightsIgnoreStore.readOnly(warn = {})

    var ignoreStore: InsightsIgnoreStore?
        get() = ignoreStoreBacking
        set(value) {
            if (ignoreStoreBacking !== value) {
                ignoreStoreBacking = value
                ignoreRevision++
                reloadHideRules()
            }
        }

    var engine: DocumentDeckLintEngine = engine
        private set

    var specimensEpoch: Long by mutableLongStateOf(0L)
        private set

    private data class PendingFullDeckAudit(
        val themeNames: List<String>,
        val sliceBudgetMs: Double,
    )

    constructor(
        store: DeckDocumentStore,
        specimens: DeckSpecimenRegistry,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
        deckDir: Path? = null,
        assetsDir: Path? = null,
        ignoreStore: InsightsIgnoreStore? = null,
        externalEditWarningsProvider: () -> List<DocumentIssue> = { emptyList() },
        ownerContext: CoroutineContext = Dispatchers.Main,
    ) : this(
        store = store,
        engine = DocumentDeckLintEngine(specimens = specimens, effects = effects),
        deckDir = deckDir,
        assetsDir = assetsDir,
        ignoreStore = ignoreStore,
        externalEditWarningsProvider = externalEditWarningsProvider,
        ownerContext = ownerContext,
    )

    var severityFilter: LintSeverityFilter by mutableStateOf(LintSeverityFilter.All)
    var isAuditing: Boolean by mutableStateOf(false)
        private set
    var isPaused: Boolean by mutableStateOf(false)
        private set
    var hasPausedAudit: Boolean by mutableStateOf(false)
        private set
    var progress: Float by mutableFloatStateOf(0f)
        private set
    var auditedSlides: Int by mutableIntStateOf(0)
        private set
    var totalSlidesToAudit: Int by mutableIntStateOf(0)
        private set
    /** Every finding from the last checks, hidden ones included. */
    var allIssues: List<DocumentLintIssue> by mutableStateOf(emptyList())
        private set

    /**
     * What the fixes of [allIssues] know about the last checks. Each check replaces it, also when it finds
     * the same: the rows then offer their fixes again.
     */
    internal var fixBasis: LintFixBasis by mutableStateOf(LintFixBasis(), referentialEqualityPolicy())
        private set

    /**
     * Hide rules loaded from the deck's `<deckId>.insights-ignores.json` sidecar. An Insight that
     * matches one of them stays in [allIssues] but moves from [issues] to [hiddenIssues].
     */
    var hideRules: InsightsIgnoreDocument by mutableStateOf(InsightsIgnoreDocument.Empty)
        private set

    private val hideRuleFollower = HideRuleFollower()

    /** Why the hide rules of a renamed element are not saved yet, for the Issues list; `null` when they are. */
    var hideRulesNotice: String? by mutableStateOf(null)
        private set

    private val issuePartition by derivedStateOf {
        val rules = hideRules
        allIssues.partition { !isHiddenBy(it, rules) }
    }

    /** Findings the Issues list shows: [allIssues] without the hidden Insights. */
    val issues: List<DocumentLintIssue>
        get() = issuePartition.first

    /** Insights hidden by a rule in [hideRules]; the Issues list shows them only on request. */
    val hiddenIssues: List<DocumentLintIssue>
        get() = issuePartition.second
    var lastStats: DocumentDeckLintStats by mutableStateOf(DocumentDeckLintStats())
        private set
    var lastError: String? by mutableStateOf(null)
        private set
    var selectedIssueId: String? by mutableStateOf(null)

    /** Monotonic counter bumped whenever the bound [ignoreStore] or its entries mutate in Studio. */
    var ignoreRevision: Long by mutableLongStateOf(0L)
        private set

    /** What has been checked so far; `None` until the first slide or deck audit completes. */
    var auditScope: LintAuditScope by mutableStateOf(LintAuditScope.None)
        private set

    var lastAuditedSlideIndex: Int? by mutableStateOf(null)
        private set
    /** Whether Tier 1 structural Insights are included when running lint passes. */
    var includeStructuralInsights: Boolean by mutableStateOf(true)
    var showStageOverlay: Boolean by mutableStateOf(true)

    private var activeJob: Job? = null
    private var activeAuditSpec: PendingFullDeckAudit? = null
    private var pausedAuditSpec: PendingFullDeckAudit? = null
    private var activeRunId: Long = 0L
    private var closed: Boolean = false
    private var reauditScheduledForEpoch: Long = -1L
    private val singleSlideLock = Any()
    private val activeSingleSlideJobs = LinkedHashSet<CompletableJob>()

    // Guarded by singleSlideLock. One ticket sequence orders every publication of findings. A
    // single-slide check takes a ticket when it starts and publishes only if no publication with a
    // later ticket happened meanwhile. A full-deck audit takes a fresh ticket when it publishes, so
    // every slide check that started before that moment is older and is dropped.
    private var publicationTickets: Long = 0L
    private var lastPublishedTicket: Long = 0L

    // Serializes engine work. Single-slide checks and full-deck audits both run off the UI thread.
    private val engineLock = Mutex()

    private class SingleSlideOutcome(
        val report: DocumentLintReport,
        val hadDeckSummaries: Boolean,
        val hideRules: InsightsIgnoreDocument,
        /** The issues of the return slides of the checked slide; empty before a deck check. */
        val returnSlides: Map<String, List<DocumentLintIssue>>,
    )

    /** Test hook: runs in a single-slide check off the caller's thread, before the engine, with the check's ticket. */
    internal var beforeSingleSlideCheck: (suspend (ticket: Long) -> Unit)? = null

    /** Test hook: runs in a single-slide check off the caller's thread, after the engine and the sidecar read. */
    internal var afterSingleSlideCheck: (suspend (ticket: Long) -> Unit)? = null

    /** Where full-deck checks run. Tests replace it; Studio keeps the low-priority [DeckCheckDispatcher]. */
    internal var fullDeckCheckContext: CoroutineContext = DeckCheckDispatcher.dispatcher

    /**
     * Test hook: runs on the full-deck check's thread after each slide, with the progress so far, before the
     * check looks for edits. A test can block in it to hold a check in flight.
     */
    var fullDeckCheckProgressHook: ((Float) -> Unit)? = null

    /** Test hook: runs on the publishing thread after a full-deck check's engine work, before the check looks for edits. */
    internal var beforeFullDeckPublish: (suspend () -> Unit)? = null

    /**
     * How long the automatic check of the current slide waits after the last edit before it runs.
     * Bursts of edits (repeated nudges, Undo held down) cost one check at the end, not one per edit.
     */
    var autoCheckSettleMs: Long = DEFAULT_AUTO_CHECK_SETTLE_MS

    /** Claims the right to publish the findings of a single-slide check that started with [ticket]. */
    private fun claimPublication(ticket: Long): Boolean = synchronized(singleSlideLock) {
        if (ticket < lastPublishedTicket) {
            false
        } else {
            lastPublishedTicket = ticket
            true
        }
    }

    /** Records a publication that replaces every slide's findings. Slide checks started before it are dropped. */
    private fun supersedeSlideChecks() {
        synchronized(singleSlideLock) {
            lastPublishedTicket = ++publicationTickets
        }
    }

    internal fun shouldAutoAuditOnSpecimensEpoch(epoch: Long): Boolean = reauditScheduledForEpoch != epoch

    val filteredIssues: List<DocumentLintIssue>
        get() = when (severityFilter) {
            LintSeverityFilter.All -> issues
            LintSeverityFilter.ErrorsOnly -> issues.filter { it.severity == LintSeverity.Error }
            LintSeverityFilter.WarningsOnly -> issues.filter { it.severity == LintSeverity.Warning }
            LintSeverityFilter.InsightsOnly -> issues.filter { it.severity == LintSeverity.Insight }
        }

    val errorCount: Int
        get() = issues.count { it.severity == LintSeverity.Error }

    val warningCount: Int
        get() = issues.count { it.severity == LintSeverity.Warning }

    val insightCount: Int
        get() = issues.count { it.severity == LintSeverity.Insight }

    /** Resolves the effective [InsightsIgnoreStore] (explicit override or deck-resolved default). */
    fun effectiveIgnoreStore(): InsightsIgnoreStore? =
        ignoreStore ?: DocumentDeckStructuralInsights.resolveDefaultIgnoreStore(
            deckId = store.document.id,
            deckDir = deckDir,
            assetsDir = assetsDir,
        )

    /** Loads the canonicalized ignore entries from [effectiveIgnoreStore]. */
    fun loadSuppressedIgnores(): InsightsIgnoreDecodeResult {
        val resolved = effectiveIgnoreStore() ?: return InsightsIgnoreDecodeResult.Loaded(InsightsIgnoreDocument.Empty)
        return resolved.loadWithResult()
    }

    /** Re-reads [hideRules] from the sidecar, so edits made outside Studio apply on the next check. */
    fun reloadHideRules() {
        val loaded = loadHideRulesDocument()
        if (loaded != hideRules) hideRules = loaded
    }

    private fun loadHideRulesDocument(): InsightsIgnoreDocument =
        hideRuleFollower.withWaiting {
            (loadSuppressedIgnores() as? InsightsIgnoreDecodeResult.Loaded)?.document ?: InsightsIgnoreDocument.Empty
        }

    /**
     * Keeps the hidden Insights of an element that a committed change of the deck renamed
     * ([DeckDocumentStore.onDocumentCommitted]). It returns at once: the file is written in this
     * controller's scope. After [close] it is written here, because a field can save when it is disposed.
     */
    fun followDeckChange(before: DeckDocument, after: DeckDocument) {
        val rename = NodeKeyEdits.renameBetween(before, after) ?: return
        hideRuleFollower.add(rename)
        if (closed) return saveFollowedHideRules()
        ownScope.launch {
            // The last checks named the element by its old id, and the rules no longer do.
            allIssues = allIssues.map { if (it.slideId in rename.slideIds && it.nodeId == rename.from) it.copy(nodeId = rename.to) else it }
            saveFollowedHideRules()
        }
    }

    private fun saveFollowedHideRules() {
        if (!hideRuleFollower.isWaiting) return
        hideRulesNotice = hideRuleFollower.save(effectiveIgnoreStore())
        ignoreRevision++
        reloadHideRules()
    }

    /** Returns `true` when [issue] is an Insight that a rule in [hideRules] hides. */
    fun isHidden(issue: DocumentLintIssue): Boolean = isHiddenBy(issue, hideRules)

    /**
     * Hides [issue] from the Issues list with one click. The rule targets the element when the
     * finding has one, otherwise the slide.
     */
    fun hideInsight(issue: DocumentLintIssue): InsightsIgnoreUpdateResult =
        suppressInsight(issue, defaultHideScope(issue))

    /**
     * Suppresses [issue] at [scope] with an optional [note] in the deck's `<deckId>.insights-ignores.json`
     * sidecar. Matching Insights move from [issues] to [hiddenIssues].
     */
    fun suppressInsight(
        issue: DocumentLintIssue,
        scope: InsightsIgnoreScope,
        note: String? = null,
    ): InsightsIgnoreUpdateResult {
        saveFollowedHideRules()
        val storeTarget = effectiveIgnoreStore()
            ?: return InsightsIgnoreUpdateResult.ReadOnly(HIDING_UNAVAILABLE)
        val entry = InsightsIgnoreEntry(
            rule = issue.code,
            scope = scope,
            slideId = issue.slideId,
            nodeId = issue.nodeId,
            note = note,
        ).normalized()
        if (!entry.isApplicable()) {
            return InsightsIgnoreUpdateResult.Rejected(cannotHideReason(scope))
        }
        val result = storeTarget.update { current ->
            current.copy(ignores = current.ignores + entry)
        }
        if (result is InsightsIgnoreUpdateResult.Updated) {
            ignoreRevision++
            hideRules = hideRuleFollower.withWaiting { result.document }
        }
        return result
    }

    /**
     * Unhides [issue] by removing every hide rule that matches it, so it returns to [issues]
     * at once. Returns `false` when the sidecar is read-only or could not be saved.
     */
    fun unhideInsight(issue: DocumentLintIssue): Boolean {
        saveFollowedHideRules()
        val storeTarget = effectiveIgnoreStore() ?: return false
        val removed = storeTarget.restoreWhere { entry ->
            entry.normalized().matches(issue.code, issue.slideId, issue.nodeId)
        }
        if (!removed) return false
        ignoreRevision++
        reloadHideRules()
        return true
    }

    /**
     * Returns filtered issues with non-empty [DocumentLintIssue.stageBounds] matching the active
     * slide and beat for stage callout rendering ([DocumentDeckLintStageOverlay]).
     */
    fun overlayIssuesFor(slideId: String?, beatIndex: Int): List<DocumentLintIssue> {
        if (slideId == null) return emptyList()
        return filteredIssues.filter { issue ->
            issue.slideId == slideId &&
                issue.beatIndex == beatIndex &&
                issue.stageBounds.width > 0.5f &&
                issue.stageBounds.height > 0.5f
        }
    }

    /**
     * Pauses or resumes edit-time linting (for example when entering or leaving Present mode).
     * Returns the resumed full-deck audit [Job] when unpausing restarts an interrupted audit.
     */
    fun setPaused(paused: Boolean, resumeScope: CoroutineScope): Job? =
        if (paused) {
            pauseForPresenting()
            null
        } else {
            resumeAfterPresenting(resumeScope)
        }

    /**
     * Pauses edit-time linting while presenting: cancels any in-flight audit without recording an
     * error, remembers an interrupted full-deck audit so [resumeAfterPresenting] can continue it,
     * and prevents new lint runs while paused. Calling this repeatedly while already paused is a
     * no-op so any remembered audit parameters are preserved.
     */
    fun pauseForPresenting() {
        if (closed || isPaused) return
        isPaused = true
        cancelActiveSingleSlideJobs()
        val interruptedSpec = if (activeJob?.isActive == true || isAuditing) activeAuditSpec else null
        if (interruptedSpec != null) {
            pausedAuditSpec = interruptedSpec
            hasPausedAudit = true
        }
        activeRunId++
        activeJob?.cancel()
        activeJob = null
        activeAuditSpec = null
        isAuditing = false
    }

    /**
     * Resumes edit-time linting after presenting ends. If a full-deck audit was interrupted by
     * [pauseForPresenting] (and not cancelled or closed since), restarts it on [scope] so
     * already-audited slides reuse [DocumentDeckLintEngine]'s cache. Stays idle otherwise.
     */
    fun resumeAfterPresenting(scope: CoroutineScope): Job? {
        if (closed) {
            isPaused = false
            pausedAuditSpec = null
            hasPausedAudit = false
            return null
        }
        isPaused = false
        val pending = pausedAuditSpec
        pausedAuditSpec = null
        hasPausedAudit = false
        if (pending == null) return null
        return startFullDeckAudit(
            scope = scope,
            themeNames = pending.themeNames,
            sliceBudgetMs = pending.sliceBudgetMs,
        )
    }

    // The specimens epoch the automatic check saw last, so a specimens change it already re-checked
    // through [updateSpecimens] is not checked twice.
    private var lastObservedSpecimensEpoch: Long? = null

    private data class AutoCheckTrigger(
        val revision: Long,
        val isPaused: Boolean,
        val specimensEpoch: Long,
        val gestureOpen: Boolean,
        val imageReloads: Int,
        val fontFiles: Int,
    )

    /**
     * Checks slide [slideIndex] now, then again after every edit, every image reloaded from disk
     * and every font file put back, until cancelled. Only does the checks when [enabled]. The Issues
     * panel runs this for the current slide.
     *
     * A check waits until no gesture is open (a drag, a scrub, a live text edit). After an edit it
     * also waits until the edits pause for [autoCheckSettleMs], so a burst of edits costs one check
     * at its end. A newer edit cancels a pending or running check.
     */
    suspend fun followSlide(slideIndex: Int, enabled: Boolean, themeNames: () -> List<String>) {
        if (lastObservedSpecimensEpoch == null) lastObservedSpecimensEpoch = specimensEpoch
        var lastContent: Triple<Long, Int, Int>? = null
        snapshotFlow {
            AutoCheckTrigger(
                store.revision, isPaused, specimensEpoch, store.hasOpenTransaction,
                DocumentImageReloads.count, DocumentFontFilesRevision.current,
            )
        }
            .collectLatest { trigger ->
                val epochChanged = trigger.specimensEpoch != lastObservedSpecimensEpoch
                lastObservedSpecimensEpoch = trigger.specimensEpoch
                // Only an edit or a reloaded file waits for more of them to settle; opening the panel,
                // a slide change or a resume checks at once.
                val content = Triple(trigger.revision, trigger.imageReloads, trigger.fontFiles)
                val settle = lastContent != null && content != lastContent
                lastContent = content
                if (!enabled || trigger.isPaused || trigger.gestureOpen) return@collectLatest
                if (epochChanged && !shouldAutoAuditOnSpecimensEpoch(trigger.specimensEpoch)) return@collectLatest
                if (settle && autoCheckSettleMs > 0) delay(autoCheckSettleMs)
                if (!isPaused && !isAuditing) lintSlideNow(slideIndex = slideIndex, themeNames = themeNames())
            }
    }

    /**
     * Checks one slide and publishes its findings.
     *
     * The engine work and the hide-rule file read run on [Dispatchers.Default], not on the caller's
     * thread, so a check started from the UI does not hold up a frame. Two parts still touch the UI
     * thread: the merge into [allIssues], and the pixel backdrop render that some text needs on a
     * cache miss (Compose lays out offscreen scenes on the AWT event thread). [allIssues] uses structural equality, so an equal
     * result changes nothing on screen. When checks overlap, a check never replaces the findings
     * of a check that started after it.
     */
    suspend fun lintSlideNow(
        slideIndex: Int,
        themeNames: List<String> = emptyList(),
    ): DocumentLintReport {
        if (isPaused || closed) {
            return DocumentLintReport(emptyList(), DocumentDeckLintStats())
        }
        val parentJob = currentCoroutineContext()[Job]
        val singleJob = Job(parentJob)
        val targetEngine: DocumentDeckLintEngine
        val startEpoch: Long
        val ticket: Long
        synchronized(singleSlideLock) {
            if (isPaused || closed) {
                singleJob.complete()
                return DocumentLintReport(emptyList(), DocumentDeckLintStats())
            }
            targetEngine = engine
            startEpoch = specimensEpoch
            ticket = ++publicationTickets
            activeSingleSlideJobs += singleJob
        }
        // Everything the background work needs is read here, on the caller's thread.
        val document = store.document
        val checkDeckDir = deckDir
        val checkAssetsDir = assetsDir
        val externalEditWarnings = externalEditWarningsProvider()
        val isFullDeckRefresh = auditScope == LintAuditScope.Deck
        // Hide and Unhide publish their rules at once; a sidecar read that started before them is older.
        val startIgnoreRevision = ignoreRevision
        val activeTheme = DocumentThemeResolver.resolveActiveThemeName(document)
        val primaryTheme = if (themeNames.isEmpty() || activeTheme in themeNames) {
            activeTheme
        } else {
            themeNames.first()
        }
        val effectiveIncludeStructural = includeStructuralInsights
        return try {
            val outcome = withContext(singleJob + Dispatchers.Default) {
                beforeSingleSlideCheck?.invoke(ticket)
                // One check at a time per engine: its caches are not thread-safe.
                engineLock.withLock {
                    val hadSummaries = targetEngine.hasFullDeckSummarySnapshot(document, primaryTheme)
                    val report = targetEngine.lintSingleSlide(
                        document = document,
                        slideIndex = slideIndex,
                        themeNames = themeNames,
                        deckDir = checkDeckDir,
                        assetsDir = checkAssetsDir,
                        externalEditWarnings = externalEditWarnings,
                        ignoreStore = unfilteredIgnoreStore,
                        reevaluateDeckWideContext = isFullDeckRefresh,
                        includeStructuralInsights = effectiveIncludeStructural,
                    )
                    // The return slides of this slide draw its elements, so an edit of it changes their issues.
                    val returnSlides = if (isFullDeckRefresh) {
                        targetEngine.lintReturnSlidesOf(
                            document, slideIndex, themeNames, checkDeckDir, checkAssetsDir, effectiveIncludeStructural,
                        )
                    } else {
                        emptyMap()
                    }
                    SingleSlideOutcome(report, hadSummaries, loadHideRulesDocument(), returnSlides)
                }.also { afterSingleSlideCheck?.invoke(ticket) }
            }
            val report = outcome.report
            val hadDeckSummaries = outcome.hadDeckSummaries
            if (isPaused || closed || specimensEpoch != startEpoch) {
                return DocumentLintReport(emptyList(), DocumentDeckLintStats())
            }
            // A later slide check or a full-deck audit has already published: this result is older, so it is
            // dropped. Its hide rules are dropped too: the newer publication read the sidecar later.
            if (!claimPublication(ticket)) return report
            // Rules read off the thread replace the current ones only if no Hide or Unhide happened since the
            // read started. Either way the list filters with the newest rules, through [issuePartition].
            if (ignoreRevision == startIgnoreRevision && outcome.hideRules != hideRules) hideRules = outcome.hideRules
            val currentIncludeStructural = includeStructuralInsights
            val publishedReportIssues = if (currentIncludeStructural) {
                report.issues
            } else {
                report.issues.filterNot { it.severity == LintSeverity.Insight }
            }
            // After a full-deck audit, re-checking one slide refreshes this slide's issues, the static
            // issues of every slide (a new last slide makes one on the slide before it out of date),
            // adjacent active transition boundaries, and reevaluated deck-wide Structural Insights.
            allIssues = if (isFullDeckRefresh && auditScope == LintAuditScope.Deck) {
                val refreshedIds = publishedReportIssues.mapTo(HashSet()) { it.id }
                val invalidatedBoundaryPrefixes = targetEngine.crossSlideRefreshedBoundaryPrefixes(document, slideIndex)
                val invalidatedNeighborhood = if (hadDeckSummaries) {
                    null
                } else {
                    DocumentDeckStructuralInsights
                        .deckWideNeighborhoodSlideIndices(document, slideIndex)
                        .toHashSet()
                }
                val listed = allIssues.withoutOutdated(document).withReturnSlideIssues(outcome.returnSlides)
                val merged = listed.atCurrentPositions(document).withCurrentModelInsights().filterNot { existing ->
                    (!currentIncludeStructural && existing.severity == LintSeverity.Insight) ||
                        (
                            !existing.isModelInsight() &&
                                existing.source != DocumentLintSource.PlaybackPerformance &&
                                (
                                    existing.slideIndex == slideIndex ||
                                        existing.isStaticOnAnySlide() ||
                                        existing.id in refreshedIds ||
                                        existing.isAboutPairIn(invalidatedBoundaryPrefixes) ||
                                        (
                                            (existing.code == StructuralInsightRules.TEMPLATE_REPETITION ||
                                                existing.code == StructuralInsightRules.MARGIN_JITTER) &&
                                                (invalidatedNeighborhood == null || existing.slideIndex in invalidatedNeighborhood)
                                            )
                                    )
                            )
                } + publishedReportIssues + report.staticIssuesOnSlides
                merged.atCurrentPositions(store.document).distinctBy { it.id }.sortedWith(LintIssueOrder)
            } else {
                val preservedExternalInsights = if (currentIncludeStructural) {
                    allIssues.withCurrentModelInsights().filter { existing ->
                        existing.severity == LintSeverity.Insight &&
                            (
                                existing.isModelInsight() ||
                                    (existing.source == DocumentLintSource.PlaybackPerformance && store.document.slides.any { it.id == existing.slideId })
                                )
                    }
                } else {
                    emptyList()
                }
                (publishedReportIssues + preservedExternalInsights).atCurrentPositions(store.document).distinctBy { it.id }.sortedWith(LintIssueOrder)
            }
            // [document] is what was checked, also when an edit came in the meantime.
            fixBasis = fixBasis.afterSlideCheck(document, slideIndex, keepOthers = isFullDeckRefresh && auditScope == LintAuditScope.Deck)
            lastStats = report.stats
            lastError = null
            lastAuditedSlideIndex = slideIndex
            if (auditScope != LintAuditScope.Deck) auditScope = LintAuditScope.Slide
            report
        } catch (c: CancellationException) {
            if ((isPaused || closed || specimensEpoch != startEpoch) && parentJob?.isActive != false) {
                DocumentLintReport(emptyList(), DocumentDeckLintStats())
            } else {
                throw c
            }
        } finally {
            synchronized(singleSlideLock) {
                activeSingleSlideJobs -= singleJob
            }
            singleJob.complete()
        }
    }

    /**
     * Starts a full-deck audit in this controller's own scope. The audit keeps running when the UI
     * that started it leaves composition; [cancelAudit] or [close] stops it.
     */
    fun checkDeck(themeNames: List<String> = emptyList()): Job =
        startFullDeckAudit(scope = ownScope, themeNames = themeNames)

    /**
     * Checks one slide in this controller's own scope. The check keeps running when the UI that
     * started it leaves composition; [close] cancels it.
     */
    fun checkSlide(slideIndex: Int, themeNames: List<String> = emptyList()): Job =
        ownScope.launch { lintSlideNow(slideIndex = slideIndex, themeNames = themeNames) }

    fun startFullDeckAudit(
        scope: CoroutineScope,
        themeNames: List<String> = emptyList(),
        sliceBudgetMs: Double = DEFAULT_LINT_SLICE_BUDGET_MS,
    ): Job {
        if (isPaused || closed) {
            return Job().apply { complete() }
        }
        cancelAudit()
        var slideTotal = store.document.slides.size.coerceAtLeast(1)
        val runId = ++activeRunId
        val targetEngine = engine
        val spec = PendingFullDeckAudit(
            themeNames = themeNames.toList(),
            sliceBudgetMs = sliceBudgetMs,
        )
        activeAuditSpec = spec
        isAuditing = true
        progress = 0f
        auditedSlides = 0
        totalSlidesToAudit = slideTotal
        lastError = null
        val effectiveIncludeStructural = includeStructuralInsights
        val job = scope.launch {
            try {
                // The engine works off the UI thread on a snapshot of the document. An edit while it runs
                // makes that snapshot stale: the run stops and starts again on the edited document. Slides
                // that the stopped run finished come from the engine's cache, so a restart is cheap.
                var checked: DocumentLintReport? = null
                var checkedDocument = store.document
                while (checked == null) {
                    val document = store.document
                    slideTotal = document.slides.size.coerceAtLeast(1)
                    totalSlidesToAudit = slideTotal
                    val progressSink = FullDeckProgressSink(this) { p ->
                        if (activeRunId == runId && !isPaused && !closed) {
                            progress = p
                            auditedSlides = (p * slideTotal).roundToInt().coerceIn(0, slideTotal)
                        }
                    }
                    val input = FullDeckCheckInput(
                        document = document,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                        externalEditWarnings = externalEditWarningsProvider(),
                    )
                    val outcome = runFullDeckCheckOffUiThread(targetEngine, input, spec, effectiveIncludeStructural, progressSink)
                    progressSink.close()
                    beforeFullDeckPublish?.invoke()
                    // Checked here, on the publishing thread: no edit can land between this check and the
                    // publication below.
                    if (outcome != null && store.document === document) {
                        checked = outcome
                        checkedDocument = document
                    } else {
                        if (activeRunId != runId || isPaused || closed) return@launch
                        progress = 0f
                        auditedSlides = 0
                    }
                }
                val report: DocumentLintReport = checked
                if (activeRunId == runId && !isPaused && !closed) {
                    val currentIncludeStructural = includeStructuralInsights
                    val structuralAndLintIssues = if (currentIncludeStructural) {
                        report.issues
                    } else {
                        report.issues.filterNot { it.severity == LintSeverity.Insight }
                    }
                    val preservedExternalInsights = if (currentIncludeStructural) {
                        allIssues.withCurrentModelInsights().filter { existing ->
                            existing.severity == LintSeverity.Insight &&
                                (
                                    existing.isModelInsight() ||
                                        (existing.source == DocumentLintSource.PlaybackPerformance && store.document.slides.any { it.id == existing.slideId })
                                    )
                        }
                    } else {
                        emptyList()
                    }
                    supersedeSlideChecks()
                    reloadHideRules()
                    allIssues = (structuralAndLintIssues + preservedExternalInsights).atCurrentPositions(checkedDocument)
                        .distinctBy { it.id }
                        .sortedWith(LintIssueOrder)
                    fixBasis = LintFixBasis.afterDeckCheck(checkedDocument)
                    lastStats = report.stats
                    progress = 1f
                    auditedSlides = slideTotal
                    auditScope = LintAuditScope.Deck
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (activeRunId == runId && !isPaused && !closed) {
                    lastError = checkFailureText(t)
                }
            } finally {
                if (activeRunId == runId) {
                    activeJob = null
                    activeAuditSpec = null
                    isAuditing = false
                }
            }
        }
        if (job.isActive && activeRunId == runId) {
            activeJob = job
        } else if (activeRunId == runId) {
            activeJob = null
            activeAuditSpec = null
            isAuditing = false
        }
        return job
    }

    /**
     * Runs [engine]'s full-deck check on [fullDeckCheckContext], away from the UI thread. Returns `null`
     * when an edit made [input]'s document stale before the check finished.
     *
     * Only the pixel backdrop render that some text needs on a cache miss still runs on the UI thread:
     * Compose lays out offscreen scenes on the AWT event thread (see [DocumentDeckLintBackdropRenderer]).
     * [EventThreadRenderPacer] spaces those renders so that Studio frames run between them.
     */
    private suspend fun runFullDeckCheckOffUiThread(
        engine: DocumentDeckLintEngine,
        input: FullDeckCheckInput,
        spec: PendingFullDeckAudit,
        includeStructural: Boolean,
        progressSink: FullDeckProgressSink,
    ): DocumentLintReport? = try {
        withContext(fullDeckCheckContext) {
            // One check at a time per engine: its caches are not thread-safe.
            engineLock.withLock {
                engine.lintFullDeck(
                    document = input.document,
                    themeNames = spec.themeNames,
                    deckDir = input.deckDir,
                    assetsDir = input.assetsDir,
                    externalEditWarnings = input.externalEditWarnings,
                    sliceBudgetMs = spec.sliceBudgetMs,
                    ignoreStore = unfilteredIgnoreStore,
                    includeStructuralInsights = includeStructural,
                    onProgress = { p ->
                        fullDeckCheckProgressHook?.invoke(p)
                        if (store.document !== input.document) throw StaleFullDeckCheck()
                        progressSink.post(p)
                    },
                )
            }
        }
    } catch (_: StaleFullDeckCheck) {
        null
    }

    /**
     * Applies the automatic fix [fixId] for [issue] (see [lintFixOptions]; its first fix when `null`)
     * as ONE undo step, then drops the issues it solves from the list (see [afterFix]). It writes to the beat where the
     * problem starts (see [lintFixPlan]), or to the element's own values when it first shows there (see [lintFixBeat]).
     *
     * Returns `false` when it changed nothing. An issue that an edit already solved leaves the list. A fix
     * that cannot work, or not before a new check, is not offered until the next check of the slide.
     */
    fun fixIssue(issue: DocumentLintIssue, fixId: String? = null): Boolean {
        if (store.isReadOnly) return false
        val nodeId = issue.nodeId ?: return false
        val fix = fixId ?: lintFixOptions(issue).firstOrNull()?.id ?: return false
        val fontsDir = lintFontsDir(deckDir, assetsDir)
        val now = fixBasis.upToDate(issue, store.document, fontsDir)
        if (now == LintFindingNow.Solved) {
            allIssues = allIssues.filterNot { it.id == issue.id }
            return false
        }
        val plan = (now as? LintFindingNow.Present)?.let { lintFixPlan(issue, it, allIssues, fixBasis, store.document, fix, fontsDir) }
        if (plan == null) {
            fixBasis = fixBasis.refusing(issue, fix)
            return false
        }
        val ok = store.edit(lintFixUndoLabel(issue, fix, store.document)) { doc ->
            val slide = doc.slides.firstOrNull { it.id == issue.slideId } ?: return@edit doc
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
            DocumentThemeResolver.updateNodeInSlide(doc, issue.slideId, nodeId) { node ->
                JsonMergePatch.applyEditAtBeat(node, plan.beat, plan.patch, anchorBeats)
            }
        }
        if (ok) allIssues = plan.solved.fold(allIssues) { left, found -> left.afterFix(found.listed, found.now) }
        return ok
    }

    /**
     * Updates [includeStructuralInsights]. When disabled, drops existing [LintSeverity.Insight]
     * entries immediately so stale insights do not linger in the Issues panel or App Bar badge.
     */
    fun updateIncludeStructuralInsights(include: Boolean) {
        if (includeStructuralInsights == include) return
        includeStructuralInsights = include
        if (!include) {
            allIssues = allIssues.filterNot { it.severity == LintSeverity.Insight }
        }
    }

    /**
     * Replaces any existing copy-level [LintSeverity.Insight] issues ([DocumentLintSource.CopyInsight])
     * with [newCopyInsights], preserving deterministic lint issues and structural insights while
     * filtering any copy findings that no longer match the live document state.
     */
    fun replaceCopyInsights(newCopyInsights: List<DocumentLintIssue>) {
        if (closed || !includeStructuralInsights) return
        reloadHideRules()
        val kept = allIssues.filterNot { it.severity == LintSeverity.Insight && it.source == DocumentLintSource.CopyInsight }
        val validIncoming = newCopyInsights.withCurrentModelInsights().atCurrentPositions(store.document)
        val merged = (kept + validIncoming).distinctBy { it.id }
        allIssues = merged.sortedWith(
            compareBy<DocumentLintIssue> { it.severity.ordinal }
                .thenBy { it.slideIndex }
                .thenBy { it.beatIndex }
                .thenBy { it.code }
                .thenBy { it.id },
        )
    }

    /**
     * Publishes runtime playback performance [LintSeverity.Insight] findings
     * ([DocumentLintSource.PlaybackPerformance]) after Present mode exits or mechanical playback
     * finishes, merging by issue ID and honoring [ignoreStore].
     */
    fun mergePlaybackPerformanceInsights(newPlaybackInsights: List<DocumentLintIssue>) {
        if (closed || !includeStructuralInsights || newPlaybackInsights.isEmpty()) return
        reloadHideRules()
        val incoming = newPlaybackInsights.filter {
            it.severity == LintSeverity.Insight && it.source == DocumentLintSource.PlaybackPerformance
        }.map { it.copy(evaluatedContentFingerprint = playedContent(it)) }.atCurrentPositions(store.document)
        if (incoming.isEmpty()) return
        val incomingIds = incoming.mapTo(HashSet(incoming.size)) { it.id }
        val kept = allIssues.filterNot { it.id in incomingIds }
        allIssues = (kept + incoming).sortedWith(LintIssueOrder)
    }

    /**
     * Replaces existing [DocumentLintSource.VisualInsight] findings on [slideIds] (every slide when
     * `null`) with [newVisualInsights], dropping incoming findings whose slides changed meanwhile.
     */
    fun replaceVisualInsights(newVisualInsights: List<DocumentLintIssue>, slideIds: Set<String>? = null) {
        if (closed || !includeStructuralInsights) return
        val kept = allIssues.filterNot {
            it.source == DocumentLintSource.VisualInsight && (slideIds == null || it.slideId in slideIds)
        }
        val validIncoming = newVisualInsights.filter {
            it.source == DocumentLintSource.VisualInsight && isVisualInsightStillValid(it)
        }.atCurrentPositions(store.document)
        reloadHideRules()
        allIssues = (kept + validIncoming).distinctBy { it.id }
            .sortedWith(
                compareBy<DocumentLintIssue> { it.severity.ordinal }
                    .thenBy { it.slideIndex }
                    .thenBy { it.beatIndex }
                    .thenBy { it.code }
                    .thenBy { it.id },
            )
    }

    /** Drops all [LintSeverity.Insight] entries when Insights are turned Off or cleared. */
    /** Content fingerprints of the assets `document.slides[slideIndex]` references, from this deck's folders. */
    fun assetFingerprints(document: dev.sebastiano.ciacola.document.DeckDocument, slideIndex: Int): Map<String, String> =
        engine.computeAssetFingerprints(deckDir, document, slideIndex, assetsDir).withOldImages(document.id, lintAssetsRootDir(deckDir, assetsDir))

    fun clearInsightIssues() {
        allIssues = allIssues.filterNot { it.severity == LintSeverity.Insight }
    }

    /**
     * Replaces [engine] with one backed by [newSpecimens] (preserving `effects`, `deckDir`,
     * `assetsDir`, `ignoreStore`, `externalEditWarningsProvider`, and filter state), closes the old
     * engine, and triggers a re-audit when [reauditScope] is supplied and an audit was previously
     * active or completed.
     */
    fun updateSpecimens(
        newSpecimens: DeckSpecimenRegistry,
        reauditScope: CoroutineScope? = null,
        currentSlideIndex: Int = 0,
        themeNames: List<String> = store.document.themes.keys.toList(),
    ): Job? {
        if (closed || engine.specimens === newSpecimens) return null
        val previousScope = auditScope
        val wasFullDeckActive = isAuditing || activeJob?.isActive == true
        val prevFullDeckJob = activeJob
        val activeSpec = activeAuditSpec
        val rememberedPausedSpec = pausedAuditSpec

        cancelAudit()
        val cancelledSingleJobs = cancelActiveSingleSlideJobs()

        val oldEngine = engine
        engine = DocumentDeckLintEngine(
            specimens = newSpecimens,
            effects = oldEngine.effects,
            fontResolverTag = oldEngine.fontResolverTag,
            maxCacheEntries = oldEngine.maxCacheEntries,
        )
        closeEngineAfterJobs(oldEngine, cancelledSingleJobs + listOfNotNull(prevFullDeckJob))
        lastError = null
        val updatedEpoch = specimensEpoch + 1L
        specimensEpoch = updatedEpoch

        if (isPaused) {
            val pendingToResume = rememberedPausedSpec
                ?: activeSpec?.takeIf { wasFullDeckActive }
                ?: PendingFullDeckAudit(
                    themeNames = themeNames.toList(),
                    sliceBudgetMs = DEFAULT_LINT_SLICE_BUDGET_MS,
                ).takeIf { previousScope == LintAuditScope.Deck }
            if (pendingToResume != null) {
                pausedAuditSpec = pendingToResume
                hasPausedAudit = true
            }
            return null
        }

        if (reauditScope == null) return null
        return when {
            wasFullDeckActive || previousScope == LintAuditScope.Deck -> {
                reauditScheduledForEpoch = updatedEpoch
                startFullDeckAudit(
                    scope = reauditScope,
                    themeNames = activeSpec?.themeNames ?: themeNames,
                    sliceBudgetMs = activeSpec?.sliceBudgetMs ?: DEFAULT_LINT_SLICE_BUDGET_MS,
                )
            }
            previousScope == LintAuditScope.Slide -> {
                reauditScheduledForEpoch = updatedEpoch
                reauditScope.launch {
                    lintSlideNow(slideIndex = currentSlideIndex, themeNames = themeNames)
                }
            }
            else -> null
        }
    }

    fun cancelAudit() {
        activeRunId++
        activeJob?.cancel()
        activeJob = null
        activeAuditSpec = null
        pausedAuditSpec = null
        hasPausedAudit = false
        isAuditing = false
    }

    override fun close() {
        closed = true
        saveFollowedHideRules()
        isPaused = false
        val prevFullDeckJob = activeJob
        cancelAudit()
        // Cancel the own scope first. A check started with [checkSlide] then sees its parent job
        // cancelled when its slide job is cancelled, so it ends cancelled. In the other order the
        // check can resume between the two calls, find its parent still active, and return an
        // empty report as if it had completed.
        ownScope.cancel()
        val cancelledSingleJobs = cancelActiveSingleSlideJobs()
        closeEngineAfterJobs(engine, cancelledSingleJobs + listOfNotNull(prevFullDeckJob))
    }

    private fun DocumentLintIssue.isModelInsight(): Boolean =
        source == DocumentLintSource.CopyInsight || source == DocumentLintSource.VisualInsight

    /** These issues without the model findings that no longer match the deck. The others on text follow it to its place. */
    private fun List<DocumentLintIssue>.withCurrentModelInsights(): List<DocumentLintIssue> = mapNotNull { issue ->
        when (issue.source) {
            DocumentLintSource.CopyInsight -> issue.withCurrentCopy(store.document)
            DocumentLintSource.VisualInsight -> issue.takeIf(::isVisualInsightStillValid)
            DocumentLintSource.PlaybackPerformance -> issue.takeIf { it.evaluatedContentFingerprint == playedContent(it) }
            else -> issue
        }
    }

    private fun isVisualInsightStillValid(issue: DocumentLintIssue): Boolean {
        val expected = issue.evaluatedContentFingerprint ?: return false
        return visualInsightContentFingerprint(store.document, issue, engine.specimens, ::assetFingerprints) == expected
    }

    private fun playedContent(issue: DocumentLintIssue): String? =
        playbackInsightContentFingerprint(store.document, issue, engine.specimens, ::assetFingerprints)

    private fun closeEngineAfterJobs(
        targetEngine: DocumentDeckLintEngine,
        jobs: List<Job>,
    ) {
        val pendingJobs = jobs.filter { !it.isCompleted }
        if (pendingJobs.isEmpty()) {
            targetEngine.close()
            return
        }
        val remaining = AtomicInteger(pendingJobs.size)
        pendingJobs.forEach { job ->
            job.invokeOnCompletion {
                if (remaining.decrementAndGet() == 0) {
                    targetEngine.close()
                }
            }
        }
    }

    private fun cancelActiveSingleSlideJobs(): List<CompletableJob> {
        val jobs = synchronized(singleSlideLock) {
            activeSingleSlideJobs.toList().also { activeSingleSlideJobs.clear() }
        }
        jobs.forEach { it.cancel() }
        return jobs
    }
}

/** The pause after the last edit before the automatic slide check runs. */
const val DEFAULT_AUTO_CHECK_SETTLE_MS: Long = 120L

/** The order the Issues list uses: severity, then slide, beat, rule and ID. */
internal val LintIssueOrder: Comparator<DocumentLintIssue> =
    compareBy<DocumentLintIssue> { it.severity.ordinal }
        .thenBy { it.slideIndex }
        .thenBy { it.beatIndex }
        .thenBy { it.code }
        .thenBy { it.id }

/** The scope one-click Hide uses: the element when the finding has one, otherwise the slide. */
fun defaultHideScope(issue: DocumentLintIssue): InsightsIgnoreScope =
    if (issue.nodeId.isNullOrBlank()) InsightsIgnoreScope.Slide else InsightsIgnoreScope.Element

private fun isHiddenBy(issue: DocumentLintIssue, rules: InsightsIgnoreDocument): Boolean =
    issue.severity == LintSeverity.Insight &&
        rules.ignores.isNotEmpty() &&
        rules.isIgnored(rule = issue.code, slideId = issue.slideId, nodeId = issue.nodeId)
