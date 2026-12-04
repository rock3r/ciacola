package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.EditTransaction
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType

/**
 * Document-backed controller for the analytical Timeline Studio and motion stagger editor.
 *
 * Binds directly to [DeckDocumentStore] + [DocumentTimelinePlannerCache] + [DeckSpecimenRegistry]
 * with zero offscreen `ImageComposeScene` stepping. Every interactive drag, slider scrub, bar move,
 * edge resize, curve drag, phase-bar drag, fragment-tick drag, and loop period edit uses explicit
 * [EditTransaction] (`store.begin` -> `update` -> `commit` / `cancel`).
 */
@Stable
class DocumentTimelineController(
    val store: DeckDocumentStore,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    val effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    val viewport: TimelineViewportState = TimelineViewportState(),
    private val themeNameProvider: () -> String? = { store.document.defaultTheme },
    private val reducedMotionProvider: () -> Boolean = { false },
    var onPlayheadChanged: ((Int) -> Unit)? = null,
    var onStepBeat: ((Int) -> Unit)? = null,
    var onTogglePlayback: (() -> Unit)? = null,
    var onUndoRequest: (() -> Unit)? = null,
    var onRedoRequest: (() -> Unit)? = null,
    var onBeforeBeginGesture: (() -> Unit)? = null,
) {
    var specimens: DeckSpecimenRegistry by mutableStateOf(specimens, referentialEqualityPolicy())
        private set

    val plannerCache: DocumentTimelinePlannerCache = DocumentTimelinePlannerCache()

    /** Looks up the `fvar` axes of a text node's font for the Animate inspector's axis controls. */
    var fontAxisCatalog: FontAxisCatalog = FontAxisCatalog.Empty

    var snapshot: DocumentTimelineSnapshot by mutableStateOf(DocumentTimelineSnapshot.Empty, referentialEqualityPolicy())
        private set

    private var selectionState: DocumentTimelineSelection by mutableStateOf(DocumentTimelineSelection.None)

    /**
     * The primary timeline selection: a track or loop row, a beat or transition header, or nothing.
     * With several rows selected it is the row clicked last; [selectedTrackIds] lists them all.
     * Every change through this setter drops the other rows, so only the multi-selection operations
     * keep them.
     */
    var selection: DocumentTimelineSelection
        get() = selectionState
        private set(value) {
            selectionState = value
            if (multiSelectedTrackIds.isNotEmpty()) multiSelectedTrackIds = emptyList()
            selectionAnchorTrackId = null
        }

    /** Every selected row (primary included) in timeline order when more than one is selected, else empty. */
    internal var multiSelectedTrackIds: List<String> by mutableStateOf(emptyList())
        private set

    /** The row a `Shift`-click range starts from; `null` means the primary row. */
    internal var selectionAnchorTrackId: String? = null
        private set

    var expandedTextTrackId: String? by mutableStateOf(null)
        private set

    var selectedFragmentAddress: String? by mutableStateOf(null)

    var playheadMs: Int by mutableIntStateOf(0)
        private set

    var isPlaying: Boolean by mutableStateOf(false)

    private var _playCurrentSlideOnly: Boolean by mutableStateOf(false)

    /** When `true`, Play, beat stepping, and ruler scrubbing stay locked inside the active slide. */
    var playCurrentSlideOnly: Boolean
        get() = _playCurrentSlideOnly
        set(value) {
            if (_playCurrentSlideOnly == value) return
            _playCurrentSlideOnly = value
            if (value) {
                val own = activeSlideOwnTimeRange()
                if (own != null && playheadMs !in own.first..own.second) {
                    seekToMs(playheadMs, isTimelineScrub = suppressAutoFrameFromScrub)
                }
            }
        }

    /** When `true`, ambient loops animate live at 60 fps on stage even while in Edit mode. */
    var previewLoopsLive: Boolean by mutableStateOf(false)

    /** `true` while actively dragging the master timeline ruler (temporarily pauses live loop preview). */
    var isScrubbingRuler: Boolean by mutableStateOf(false)

    /** `true` while master timeline playback is actively sweeping [playheadMs] (suspends live loop preview so loops follow [playheadMs]). */
    var isSweepingTimeline: Boolean by mutableStateOf(false)

    /**
     * `true` while a timeline-driven seek request is queued or being applied to the stage Animatic.
     */
    var isTimelineSeekInFlight: Boolean by mutableStateOf(false)

    /**
     * Whether the active slide presentation was reached via timeline ruler/header scrubbing.
     * When `true`, scope auto-framing must not yank the ruler zoom/scroll under the pointer.
     */
    var suppressAutoFrameFromScrub: Boolean by mutableStateOf(false)
        private set

    var trackSearchQuery: String by mutableStateOf("")

    var trackFilterMode: TimelineTrackFilterMode by mutableStateOf(TimelineTrackFilterMode.AllSlides)
        private set

    private var userOverrodeTrackFilter: Boolean = false

    /** Active slide & beat synced from the stage's Animatic (so `- Beat` targets the active slide). */
    var currentPresentedSlideId: String? by mutableStateOf(null)
        private set

    var currentPresentedSceneIndex: Int by mutableIntStateOf(0)
        private set

    var currentPresentedBeatIndex: Int by mutableIntStateOf(0)
        private set

    /** Active loop sub-composition id and scrub time (ms) fed into live `RenderSession`. */
    var activeSubCompLoopId: String? by mutableStateOf(null)
        private set

    var subCompositionScrubMillis: Long? by mutableStateOf(null)
        private set

    var lastRefreshDurationNanos: Long by mutableLongStateOf(0L)
        private set

    private var activeGestureTx: EditTransaction? = null
    private var lastSyncedDocument: DeckDocument? = null
    private var lastSyncedThemeName: String? = null
    private var lastSyncedReducedMotion: Boolean = false
    private var lastSyncedSpecimens: DeckSpecimenRegistry? = null

    val hasActiveGesture: Boolean
        get() = activeGestureTx?.isActive == true

    internal val activeThemeName: String? get() = themeNameProvider()
    internal val isReducedMotion: Boolean get() = reducedMotionProvider()

    init {
        refreshSnapshot(force = true)
    }

    /**
     * Replaces the active specimen registry (for example after Compose Hot Reload) and refreshes
     * the timeline snapshot in place while preserving selection, playhead, and presented location.
     */
    fun updateSpecimens(newSpecimens: DeckSpecimenRegistry) {
        if (specimens === newSpecimens) return
        specimens = newSpecimens
        refreshSnapshot(force = true)
    }

    /**
     * Synchronizes [snapshot] with [store.document] using incremental per-slide/per-transition
     * caching (re-planning ONLY changed slide `N` and transitions `N-1 -> N`, `N -> N+1`).
     */
    fun refreshSnapshot(force: Boolean = false): DocumentTimelineSnapshot {
        val doc = store.document
        val themeName = themeNameProvider()
        val reducedMotion = reducedMotionProvider()
        val currentSpecimens = specimens
        if (!force &&
            lastSyncedDocument === doc &&
            lastSyncedThemeName == themeName &&
            lastSyncedReducedMotion == reducedMotion &&
            lastSyncedSpecimens === currentSpecimens
        ) {
            return snapshot
        }
        val t0 = System.nanoTime()
        val built = plannerCache.buildSnapshot(
            document = doc,
            themeName = themeName,
            reducedMotion = reducedMotion,
            specimens = currentSpecimens,
            effects = effects,
        )
        snapshot = built
        lastSyncedDocument = doc
        lastSyncedThemeName = themeName
        lastSyncedReducedMotion = reducedMotion
        lastSyncedSpecimens = currentSpecimens
        lastRefreshDurationNanos = System.nanoTime() - t0
        viewport.contentDurationMs = built.snapshot.totalDurationMs.coerceAtLeast(1)
        playheadMs = playheadMs.coerceIn(0, built.snapshot.totalDurationMs.coerceAtLeast(0))

        // Auto-default large decks (> 80 tracks) to CurrentSlide unless the user chose explicitly.
        if (!userOverrodeTrackFilter) {
            trackFilterMode = if (built.snapshot.tracks.size > AUTO_CURRENT_SLIDE_TRACK_THRESHOLD) {
                TimelineTrackFilterMode.CurrentSlide
            } else {
                TimelineTrackFilterMode.AllSlides
            }
        }

        // Keep presented location valid when slides change or on initial load.
        val activeSlides = doc.slides.filter { !it.skipped }
        if (activeSlides.isNotEmpty()) {
            val existingIdx = currentPresentedSlideId?.let { id -> activeSlides.indexOfFirst { it.id == id } } ?: -1
            if (existingIdx >= 0) {
                currentPresentedSceneIndex = existingIdx
                currentPresentedBeatIndex = currentPresentedBeatIndex.coerceIn(0, activeSlides[existingIdx].beats.lastIndex.coerceAtLeast(0))
            } else {
                val clampedScene = currentPresentedSceneIndex.coerceIn(0, activeSlides.lastIndex)
                currentPresentedSceneIndex = clampedScene
                currentPresentedSlideId = activeSlides[clampedScene].id
                currentPresentedBeatIndex = currentPresentedBeatIndex.coerceIn(0, activeSlides[clampedScene].beats.lastIndex.coerceAtLeast(0))
            }
        } else {
            currentPresentedSlideId = null
            currentPresentedSceneIndex = 0
            currentPresentedBeatIndex = 0
        }

        // Exit sub-composition if its loop disappeared from the deck.
        val openLoop = activeSubCompLoopId
        if (openLoop != null && "doc:loop:$openLoop" !in built.trackRefsByTrackId) {
            exitLoopSubComp()
        }

        return built
    }

    fun setTrackFilter(mode: TimelineTrackFilterMode) {
        userOverrodeTrackFilter = true
        suppressAutoFrameFromScrub = false
        if (mode == trackFilterMode) return
        // Per-scope zoom memory: toggling Slide -> All -> Slide restores each scope's zoom.
        scopeZoomMemory[trackFilterMode] = currentPresentedSceneIndex to viewport.captureZoom()
        trackFilterMode = mode
        val saved = scopeZoomMemory[mode]
        val restorable = saved != null &&
            (mode == TimelineTrackFilterMode.AllSlides || saved.first == currentPresentedSceneIndex)
        scopeZoomRestoredPending = restorable
        if (restorable) viewport.restoreZoom(saved!!.second)
    }

    /** Zoom levels remembered per scope (with the scene they were captured on). */
    private val scopeZoomMemory = HashMap<TimelineTrackFilterMode, Pair<Int, TimelineZoomMemento>>()
    private var scopeZoomRestoredPending: Boolean = false

    /** Returns (and clears) whether the last scope toggle restored a remembered zoom. */
    internal fun consumeScopeZoomRestored(): Boolean = scopeZoomRestoredPending.also { scopeZoomRestoredPending = false }

    /** Fired with the node id when the user selects a node's track or loop in the timeline. */
    var onSelectedNodeChanged: ((String?) -> Unit)? = null

    /**
     * The elements selected on stage, primary first, mirrored by the Studio. With more than one,
     * the Animate tab shows them all instead of only the primary (#177).
     */
    var stageSelectionIds: List<String> by mutableStateOf(emptyList())

    /**
     * Fired after the user selects something in the timeline with the pointer (a track row or bar,
     * a beat tick, a slide segment, a transition), never for selections driven from the stage or
     * the keyboard. The Studio opens the Animate inspector on it (#171).
     */
    var onPointerSelection: (() -> Unit)? = null

    /**
     * Opens the Add Animation menu for a node, as `⇧⌘A` does: the Studio wires it to switch to the
     * Animate inspector first. Timeline menus offer "Add Animation…" only while it is set (#170).
     */
    var onAddAnimationRequest: ((nodeId: String) -> Unit)? = null

    /** Node whose tracks are highlighted (from stage/Design selection or a track click). */
    /** Builds held by "Copy builds" for pasting onto other nodes (see [DocumentTimelineBuildClipboard]). */
    var copiedBuilds: CopiedBuilds? by mutableStateOf(null)
    var highlightedNodeId: String? by mutableStateOf(null)
        internal set

    internal fun clearTrackSelectionForBuildDelete() {
        selection = DocumentTimelineSelection.None
        expandedTextTrackId = null
        selectedFragmentAddress = null
    }

    /** Bumped whenever the current selection should be scrolled into view (rows + time bar). */
    var revealRequestNonce: Int by mutableIntStateOf(0)
        private set

    /** Bumped when an external shortcut or context menu asks the Animate tab to open the Add Animation menu. */
    var addAnimationMenuRequestNonce: Int by mutableIntStateOf(0)
        private set

    /** True while an Add Animation menu open request has not yet been consumed by the Animate inspector. */
    var pendingAddAnimationMenuRequest: Boolean by mutableStateOf(false)
        private set

    fun requestOpenAddAnimationMenu() {
        pendingAddAnimationMenuRequest = true
        addAnimationMenuRequestNonce++
    }

    fun consumeAddAnimationMenuRequest(): Boolean {
        if (!pendingAddAnimationMenuRequest) return false
        pendingAddAnimationMenuRequest = false
        return true
    }

    /**
     * Track row currently under the pointer in the timeline (null at rest). The stage overlay only
     * shows its floating track label pill while this is set, never for a plain stage selection.
     */
    var hoveredTrackId: String? by mutableStateOf(null)

    /**
     * Stage/Design -> Timeline selection sync: highlights every track of [nodeId] on [slideId],
     * selects its primary track (the one on the presented beat, else the earliest) and scrolls it
     * into view. Does NOT fire [onSelectedNodeChanged], so the two selections never ping-pong.
     */
    fun selectTracksForNode(slideId: String, nodeId: String?) {
        pendingAddAnimationMenuRequest = false
        if (nodeId == null) {
            highlightedNodeId = null
            clearNodeScopedSelection()
            return
        }
        highlightedNodeId = nodeId
        val beat = if (slideId == currentPresentedSlideId) currentPresentedBeatIndex else 0
        val primary = DocumentTimelineSelectionSupport.trackIdsForNode(snapshot, slideId, nodeId, beat).firstOrNull()
        if (primary == null) {
            // A stage element was selected with no track or loop of its own: drop any prior
            // Track, Loop, BeatHeader, or TransitionHeader selection so the Animate inspector
            // shows this element's own animations/empty state rather than a stale selection.
            if (selection != DocumentTimelineSelection.None) {
                selection = DocumentTimelineSelection.None
                expandedTextTrackId = null
                selectedFragmentAddress = null
            }
            return
        }
        val ref = snapshot.trackRefsByTrackId[primary]
        suppressAutoFrameFromScrub = false
        selection = if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
            DocumentTimelineSelection.Loop(ref.loopId)
        } else {
            DocumentTimelineSelection.Track(primary, snapshot.snapshot.tracks.firstOrNull { it.trackId == primary }?.blocks?.firstOrNull()?.id)
        }
        expandedTextTrackId = if (isExpandableTextTrack(ref)) primary else null
        selectedFragmentAddress = null
        revealRequestNonce++
    }

    private fun clearNodeScopedSelection() {
        if (selection is DocumentTimelineSelection.Track || selection is DocumentTimelineSelection.Loop) {
            selection = DocumentTimelineSelection.None
            expandedTextTrackId = null
            selectedFragmentAddress = null
        }
    }

    /**
     * Tells the stage which element the selected row belongs to. Coming back to one row from several
     * ([fromMultiSelection]) goes through [onSelectedNodesChanged] when set, so the stage drops the
     * other elements even when the primary one stays the same.
     */
    private fun notifyNodeSelected(ref: DocumentTimelineTrackRef?, fromMultiSelection: Boolean = false) {
        val nodeId = ref?.referencedNodeId()
        highlightedNodeId = nodeId
        revealRequestNonce++
        val multi = onSelectedNodesChanged
        if (fromMultiSelection && multi != null) multi(nodeId, listOfNotNull(nodeId)) else onSelectedNodeChanged?.invoke(nodeId)
    }

    fun updatePresentedLocation(slideId: String?, sceneIndex: Int, beatIndex: Int) {
        val activeSlides = store.document.slides.filter { !it.skipped }
        val resolvedIdx = when {
            slideId != null -> activeSlides.indexOfFirst { it.id == slideId }.takeIf { it >= 0 }
                ?: sceneIndex.coerceIn(0, activeSlides.lastIndex.coerceAtLeast(0))
            else -> sceneIndex.coerceIn(0, activeSlides.lastIndex.coerceAtLeast(0))
        }
        val slide = activeSlides.getOrNull(resolvedIdx)
        val nextSlideId = slide?.id ?: slideId
        val nextBeat = beatIndex.coerceIn(0, (slide?.beats?.lastIndex ?: 0).coerceAtLeast(0))
        if (resolvedIdx != currentPresentedSceneIndex) {
            suppressAutoFrameFromScrub = false
        }
        currentPresentedSceneIndex = resolvedIdx
        currentPresentedSlideId = nextSlideId
        currentPresentedBeatIndex = nextBeat
        syncSelectionIfStaleForSlide(nextSlideId, nextBeat)
    }

    /** Returns the time span `[startMs, endMs]` covering the active slide and its outgoing transition. */
    fun activeSlideTimeRange(): Pair<Int, Int>? {
        val slideBar = snapshot.snapshot.slides.firstOrNull { it.sceneIndex == currentPresentedSceneIndex }
            ?: return null
        val transEnd = snapshot.transitionHeaders
            .firstOrNull { it.fromSceneIndex == currentPresentedSceneIndex }
            ?.let { it.startMs + it.segmentMs }
            ?: slideBar.endMs
        return slideBar.startMs to maxOf(slideBar.endMs, transEnd)
    }

    /**
     * Returns the inclusive scrub range `[ownStartMs, ownEndMs]` strictly inside the active slide's
     * own beats (excluding incoming/outgoing cross-slide transitions), guaranteed never to step
     * across into a neighboring slide when [playCurrentSlideOnly] is enabled.
     */
    fun activeSlideOwnTimeRange(): Pair<Int, Int>? {
        val slideBar = snapshot.snapshot.slides.firstOrNull { it.sceneIndex == currentPresentedSceneIndex }
            ?: return null
        val ownStart = (slideBar.startMs + slideBar.overlapInMs).coerceAtLeast(0)
        val holdEnd = (slideBar.endMs - slideBar.overlapOutMs).coerceAtLeast(ownStart)
        val isLastSlide = slideBar.sceneIndex >= snapshot.snapshot.slides.lastIndex
        val ownEnd = if (isLastSlide) holdEnd else (holdEnd - 1).coerceAtLeast(ownStart)
        return ownStart to ownEnd
    }

    /** Fits the active slide in `CurrentSlide` mode, or the entire deck in `AllSlides` mode. */
    fun fitCurrentScope(surface: TimelineSurface? = viewport.activeSurface) {
        if (trackFilterMode == TimelineTrackFilterMode.CurrentSlide) {
            val range = activeSlideTimeRange()
            if (range != null) {
                viewport.zoomToRange(range.first, range.second, surface = surface)
                return
            }
        }
        viewport.zoomToFit(surface)
    }

    private fun syncSelectionIfStaleForSlide(slideId: String?, beatIndex: Int) {
        if (slideId == null || selection == DocumentTimelineSelection.None) return
        val matches = DocumentTimelineSelectionSupport.selectionMatchesSlide(
            selection, snapshot, slideId, currentPresentedSceneIndex,
        )
        if (!matches) {
            selection = DocumentTimelineSelection.BeatHeader(slideId, beatIndex)
            expandedTextTrackId = null
            selectedFragmentAddress = null
            highlightedNodeId = null
        }
    }

    /**
     * Resolves the `(slideId, beatIndex)` targeted by beat insert/delete actions: honors an explicit
     * beat/track selection first, otherwise targets the active presented slide & beat (NEVER
     * falling back to slide 1's last beat when editing another slide).
     */
    fun activeBeatTarget(): Pair<String, Int>? = DocumentTimelineSelectionSupport.activeBeatTarget(
        doc = store.document,
        snapshot = snapshot,
        selection = selection,
        presentedSlideId = currentPresentedSlideId,
        presentedBeatIndex = currentPresentedBeatIndex,
        presentedTarget = ::currentPresentedTarget,
    )

    private fun currentPresentedTarget(): Pair<String, Int>? {
        val activeSlides = store.document.slides.filter { !it.skipped }
        if (activeSlides.isEmpty()) return null
        val slide = currentPresentedSlideId?.let { id -> activeSlides.firstOrNull { it.id == id } }
            ?: activeSlides.getOrNull(currentPresentedSceneIndex)
            ?: activeSlides.first()
        return slide.id to currentPresentedBeatIndex.coerceIn(0, slide.beats.lastIndex.coerceAtLeast(0))
    }

    fun seekToMs(timeMs: Int, allowCrossSlide: Boolean = false, isTimelineScrub: Boolean = false) {
        suppressAutoFrameFromScrub = isTimelineScrub
        val prevMs = playheadMs
        val prevScene = currentPresentedSceneIndex
        val maxTotal = snapshot.snapshot.totalDurationMs.coerceAtLeast(0)
        val clamped = if (playCurrentSlideOnly && !allowCrossSlide) {
            val own = activeSlideOwnTimeRange()
            if (own != null) timeMs.coerceIn(own.first, own.second) else timeMs.coerceIn(0, maxTotal)
        } else {
            timeMs.coerceIn(0, maxTotal)
        }
        playheadMs = clamped
        syncPresentedLocationFromTime(clamped, allowCrossSlide = allowCrossSlide)
        if (!isTimelineScrub || clamped != prevMs || currentPresentedSceneIndex != prevScene) {
            onPlayheadChanged?.invoke(clamped)
        }
    }

    /** Updates [playheadMs] to reflect external stage navigation without re-invoking [onPlayheadChanged]. */
    fun syncPlayheadFromStage(timeMs: Int) {
        suppressAutoFrameFromScrub = false
        val clamped = timeMs.coerceIn(0, snapshot.snapshot.totalDurationMs.coerceAtLeast(0))
        playheadMs = clamped
        syncPresentedLocationFromTime(clamped, allowCrossSlide = true)
    }

    private fun syncPresentedLocationFromTime(timeMs: Int, allowCrossSlide: Boolean = true) {
        val spans = snapshot.snapshot.stateSpans
        if (spans.isEmpty()) return
        val lockSlide = playCurrentSlideOnly && !allowCrossSlide
        val candidateSpans = if (lockSlide) {
            spans.filter { it.sceneIndex == currentPresentedSceneIndex }.ifEmpty { spans }
        } else {
            spans
        }
        val span = candidateSpans.firstOrNull { s ->
            (s.durationMs > 0 || s == candidateSpans.last()) &&
                (timeMs < s.startMs + s.durationMs || s == candidateSpans.last())
        } ?: candidateSpans.last()
        val activeSlides = store.document.slides.filter { !it.skipped }
        val resolvedSceneIdx = if (lockSlide) {
            currentPresentedSceneIndex.coerceIn(0, activeSlides.lastIndex.coerceAtLeast(0))
        } else {
            span.sceneIndex
        }
        val slide = activeSlides.getOrNull(resolvedSceneIdx) ?: return
        val nextBeat = span.frameIndex.coerceIn(0, slide.beats.lastIndex.coerceAtLeast(0))
        currentPresentedSceneIndex = resolvedSceneIdx
        currentPresentedSlideId = slide.id
        currentPresentedBeatIndex = nextBeat
        syncSelectionIfStaleForSlide(slide.id, nextBeat)
    }

    fun stepBeat(delta: Int) {
        if (delta == 0) return
        val external = onStepBeat
        if (external != null) {
            external(delta)
            return
        }
        val allBeats = snapshot.snapshot.eventBeats
        val beats = if (playCurrentSlideOnly) {
            allBeats.filter { it.sceneIndex == currentPresentedSceneIndex }
        } else {
            allBeats
        }
        if (beats.isEmpty()) return
        val target = if (delta > 0) {
            beats.firstOrNull { it.timeMs > playheadMs + 2 } ?: beats.last()
        } else {
            beats.lastOrNull { it.timeMs < playheadMs - 2 } ?: beats.first()
        }
        seekToMs(target.timeMs)
    }

    fun togglePlayback() {
        val external = onTogglePlayback
        if (external != null) {
            external()
        } else {
            isPlaying = !isPlaying
        }
    }

    // ── Loop Sub-Composition Scrubbing ───────────────────────────────────────────────────────────

    fun enterLoopSubComp(loopId: String) {
        val ref = snapshot.trackRefsByTrackId["doc:loop:$loopId"] as? DocumentTimelineTrackRef.LoopTrackBar
            ?: return
        isPlaying = false
        selection = DocumentTimelineSelection.Loop(loopId)
        activeSubCompLoopId = loopId
        subCompositionScrubMillis = (subCompositionScrubMillis ?: 0L).coerceIn(0L, ref.effectivePeriodMs.coerceAtLeast(1L))
        expandedTextTrackId = null
        selectedFragmentAddress = null
    }

    fun exitLoopSubComp() {
        isPlaying = false
        activeSubCompLoopId = null
        subCompositionScrubMillis = null
    }

    fun scrubLoopSubComp(millis: Long) {
        val ref = activeSubCompLoopRef()
        val maxMs = ref?.effectivePeriodMs?.coerceAtLeast(1L) ?: Long.MAX_VALUE
        subCompositionScrubMillis = millis.coerceIn(0L, maxMs)
    }

    fun activeSubCompLoopRef(): DocumentTimelineTrackRef.LoopTrackBar? {
        val id = activeSubCompLoopId ?: return null
        return snapshot.trackRefsByTrackId["doc:loop:$id"] as? DocumentTimelineTrackRef.LoopTrackBar
    }

    // ── Selection & Text Track Expansion ─────────────────────────────────────────────────────────

    fun isExpandableTextTrack(ref: DocumentTimelineTrackRef?): Boolean = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> (ref.isTextMorph || ref.isTextDelivery) && ref.trackPlan.pieces != null
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.isTextMorph && ref.trackPlan.pieces != null
        else -> false
    }

    fun selectTrack(trackId: String, blockId: String? = null) {
        pendingAddAnimationMenuRequest = false
        val previous = selection
        val wasMulti = hasMultiRowSelection
        suppressAutoFrameFromScrub = false
        selection = DocumentTimelineSelection.Track(trackId, blockId)
        val ref = snapshot.trackRefsByTrackId[trackId]
        expandedTextTrackId = if (isExpandableTextTrack(ref)) trackId else null
        selectedFragmentAddress = null
        if (wasMulti || previous != selection) notifyNodeSelected(ref, fromMultiSelection = wasMulti)
    }

    fun toggleExpandTextTrack(trackId: String) {
        val ref = snapshot.trackRefsByTrackId[trackId]
        if (!isExpandableTextTrack(ref)) return
        if (expandedTextTrackId == trackId) {
            expandedTextTrackId = null
        } else {
            selection = DocumentTimelineSelection.Track(trackId)
            expandedTextTrackId = trackId
        }
    }

    fun selectBeatHeader(slideId: String, beatIndex: Int) {
        pendingAddAnimationMenuRequest = false
        selection = DocumentTimelineSelection.BeatHeader(slideId, beatIndex)
        expandedTextTrackId = null
        selectedFragmentAddress = null
        highlightedNodeId = null
        snapshot.beatHeader(slideId, beatIndex)?.let { viewport.ensureTimeVisible(it.startMs.toFloat()) }
        // Header / cleared timeline selections clear the stage element selection too (no drift).
        onSelectedNodeChanged?.invoke(null)
    }

    fun selectTransitionHeader(fromSlideId: String, toSlideId: String) {
        pendingAddAnimationMenuRequest = false
        selection = DocumentTimelineSelection.TransitionHeader(fromSlideId, toSlideId)
        expandedTextTrackId = null
        selectedFragmentAddress = null
        highlightedNodeId = null
        snapshot.transitionHeader(fromSlideId, toSlideId)?.let { viewport.ensureTimeVisible(it.startMs.toFloat()) }
        // Header / cleared timeline selections clear the stage element selection too (no drift).
        onSelectedNodeChanged?.invoke(null)
    }

    fun selectLoop(loopId: String) {
        pendingAddAnimationMenuRequest = false
        val previous = selection
        val wasMulti = hasMultiRowSelection
        suppressAutoFrameFromScrub = false
        selection = DocumentTimelineSelection.Loop(loopId)
        expandedTextTrackId = null
        selectedFragmentAddress = null
        if (wasMulti || previous != selection) {
            notifyNodeSelected(snapshot.trackRefsByTrackId["doc:loop:$loopId"], fromMultiSelection = wasMulti)
        }
    }

    fun clearSelection() {
        pendingAddAnimationMenuRequest = false
        selection = DocumentTimelineSelection.None
        expandedTextTrackId = null
        selectedFragmentAddress = null
        highlightedNodeId = null
        // Header / cleared timeline selections clear the stage element selection too (no drift).
        onSelectedNodeChanged?.invoke(null)
    }

    // ── Multi-Row Selection ──────────────────────────────────────────────────────────────────────

    /**
     * Every selected track or loop row, primary included: the multi-selection in timeline order, or
     * the single selected row, or nothing when no row (or a header) is selected. Loop rows use their
     * `doc:loop:<id>` row id.
     */
    val selectedTrackIds: List<String>
        get() = multiSelectedTrackIds.ifEmpty { listOfNotNull(primarySelectedRowId()) }

    /** Whether more than one row is selected. */
    val hasMultiRowSelection: Boolean
        get() = multiSelectedTrackIds.size > 1

    private fun primarySelectedRowId(): String? = when (val sel = selection) {
        is DocumentTimelineSelection.Track -> sel.trackId
        is DocumentTimelineSelection.Loop -> "doc:loop:${sel.loopId}"
        else -> null
    }

    /**
     * Fired with the primary element and every selected element when the user selects several rows
     * at once (`⌘`/`Ctrl`-click, `Shift`-click, `⌘A`), so the stage can select them all. When unset,
     * [onSelectedNodeChanged] gets the primary element only.
     */
    var onSelectedNodesChanged: ((primaryNodeId: String?, nodeIds: List<String>) -> Unit)? = null

    /**
     * `⌘`-click (`Ctrl`-click on Linux and Windows): adds [trackId] to the row selection, or removes
     * it when it is already selected. [orderedRowIds] are the rows the panel shows, in order; the
     * selection keeps that order. Removing the last row clears the selection.
     */
    fun toggleTrackInSelection(trackId: String, orderedRowIds: List<String>) {
        val current = selectedTrackIds
        if (trackId in current) {
            val remaining = current - trackId
            if (remaining.isEmpty()) {
                clearSelection()
                return
            }
            val primary = primarySelectedRowId()?.takeIf { it in remaining } ?: remaining.last()
            applyRowSelection(primary, remaining, orderedRowIds, anchor = primary)
        } else {
            applyRowSelection(trackId, current + trackId, orderedRowIds, anchor = trackId)
        }
    }

    /**
     * `Shift`-click: selects every row of [orderedRowIds] from the anchor (the row last clicked
     * without `Shift`) to [trackId]. Without an anchor in [orderedRowIds] it selects [trackId] alone.
     */
    fun selectTrackRange(trackId: String, orderedRowIds: List<String>) {
        val anchor = (selectionAnchorTrackId ?: primarySelectedRowId())?.takeIf { it in orderedRowIds }
        val to = orderedRowIds.indexOf(trackId)
        if (anchor == null || to < 0) {
            selectRow(trackId)
            return
        }
        val from = orderedRowIds.indexOf(anchor)
        val range = orderedRowIds.subList(minOf(from, to), maxOf(from, to) + 1)
        applyRowSelection(trackId, range, orderedRowIds, anchor = anchor)
    }

    /**
     * `⌘A` / `Ctrl+A`: selects every row in [rowIds] (the rows the panel shows on the presented
     * slide). Keeps the primary row when it is among them. Returns `false` when there is no row.
     */
    fun selectAllTracks(rowIds: List<String>): Boolean {
        if (rowIds.isEmpty()) return false
        val primary = primarySelectedRowId()?.takeIf { it in rowIds } ?: rowIds.first()
        applyRowSelection(primary, rowIds, rowIds, anchor = rowIds.first())
        return true
    }

    /** Selects one track or loop row by its row id, as a plain click does. */
    fun selectRow(trackId: String) {
        val ref = snapshot.trackRefsByTrackId[trackId]
        if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
            selectLoop(ref.loopId)
        } else {
            selectTrack(trackId, snapshot.snapshot.tracks.firstOrNull { it.trackId == trackId }?.blocks?.firstOrNull()?.id)
        }
    }

    private fun applyRowSelection(primary: String, rows: List<String>, orderedRowIds: List<String>, anchor: String) {
        val distinct = rows.distinct()
        if (distinct.size <= 1) {
            selectRow(primary)
            return
        }
        val order = orderedRowIds.withIndex().associate { (index, id) -> id to index }
        val ordered = distinct.sortedBy { order[it] ?: Int.MAX_VALUE }
        pendingAddAnimationMenuRequest = false
        suppressAutoFrameFromScrub = false
        val ref = snapshot.trackRefsByTrackId[primary]
        selection = if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
            DocumentTimelineSelection.Loop(ref.loopId)
        } else {
            DocumentTimelineSelection.Track(primary, snapshot.snapshot.tracks.firstOrNull { it.trackId == primary }?.blocks?.firstOrNull()?.id)
        }
        multiSelectedTrackIds = ordered
        selectionAnchorTrackId = anchor
        expandedTextTrackId = null
        selectedFragmentAddress = null
        val primaryNode = ref?.referencedNodeId()
        highlightedNodeId = primaryNode
        revealRequestNonce++
        val nodeIds = ordered.mapNotNull { snapshot.trackRefsByTrackId[it]?.referencedNodeId() }.distinct()
        val multi = onSelectedNodesChanged
        if (multi != null) multi(primaryNode, nodeIds) else onSelectedNodeChanged?.invoke(primaryNode)
    }

    /** The references of every selected row, in [selectedTrackIds] order. */
    fun selectedTrackRefs(): List<DocumentTimelineTrackRef> =
        selectedTrackIds.mapNotNull { snapshot.trackRefsByTrackId[it] }

    /**
     * Keeps several selected rows in step with the stage. When the stage selection on [slideId] no
     * longer matches the elements of the selected rows (for example, the stage went from two
     * elements to one and kept the same primary), the rows collapse to the row of [primaryNodeId].
     * Only elements for which [isOnStage] is true take part in the comparison, so rows on other
     * slides do not collapse the selection. Returns whether the selection changed.
     */
    fun reconcileRowsWithStageSelection(
        slideId: String,
        stageNodeIds: Set<String>,
        primaryNodeId: String?,
        isOnStage: (String) -> Boolean,
    ): Boolean {
        if (!hasMultiRowSelection) return false
        val rowNodeIds = selectedTrackRefs().mapNotNull { it.referencedNodeId() }.filter(isOnStage).toSet()
        if (rowNodeIds == stageNodeIds) return false
        selectTracksForNode(slideId, primaryNodeId)
        if (hasMultiRowSelection) clearNodeScopedSelection()
        return true
    }

    fun selectedTrackRef(): DocumentTimelineTrackRef? = when (val sel = selection) {
        is DocumentTimelineSelection.Track -> snapshot.trackRefsByTrackId[sel.trackId]
        is DocumentTimelineSelection.Loop -> snapshot.trackRefsByTrackId["doc:loop:${sel.loopId}"]
        else -> null
    }

    /** Returns draggable fragment slots (excluding `@size`) for [ref], if it is a text morph or delivery track. */
    fun fragmentSlotsFor(ref: DocumentTimelineTrackRef?): List<Slot> =
        DocumentTimelineMutationSupport.fragmentSlotsFor(ref)

    /** Resolves actual effective [TransitionSpec] for [fromSlideId] without mutating the document. */
    fun effectiveTransitionSpec(fromSlideId: String): TransitionSpec =
        DocumentTimelineMutationSupport.effectiveTransitionSpec(store.document, themeNameProvider(), fromSlideId)

    /** Resolves actual [ResolvedPhaseTimings] for a beat header from the active theme & beat phases. */
    fun resolvedBeatPhases(slideId: String, beatIndex: Int): ResolvedPhaseTimings =
        DocumentTimelineMutationSupport.resolvedBeatPhases(store.document, themeNameProvider(), snapshot, slideId, beatIndex)

    /** Resolves actual [ResolvedPhaseTimings] for a cross-slide transition header. */
    fun resolvedTransitionPhases(fromSlideId: String): ResolvedPhaseTimings =
        DocumentTimelineMutationSupport.resolvedTransitionPhases(store.document, themeNameProvider(), fromSlideId)

    /** Resolves actual [ResolvedPhaseTimings] for an expanded text morph track from its real [Slot]s. */
    fun resolvedTextMorphPhases(ref: DocumentTimelineTrackRef): ResolvedPhaseTimings =
        DocumentTimelineMutationSupport.resolvedTextMorphPhases(store.document, themeNameProvider(), ref)

    /** Returns the current effective auto/manual stagger delay for [nodeId] on a beat. */
    fun plannedNodeDelayMs(slideId: String, beatIndex: Int, nodeId: String): Int =
        DocumentTimelineMutationSupport.plannedNodeDelayMs(store.document, snapshot, slideId, beatIndex, nodeId)

    /** Returns the current effective auto/manual stagger delay for [nodeId] on a transition. */
    fun plannedTransitionNodeDelayMs(fromSlideId: String, toSlideId: String, nodeId: String): Int =
        DocumentTimelineMutationSupport.plannedTransitionNodeDelayMs(
            store.document, themeNameProvider(), snapshot, fromSlideId, toSlideId, nodeId,
        )

    // ── Explicit Gesture Transactions ─────────────────────────────────────────────────────────────

    fun beginGesture(label: String): Boolean {
        if (activeGestureTx?.isActive == true) return true
        onBeforeBeginGesture?.invoke()
        val tx = store.begin(label) ?: return false
        activeGestureTx = tx
        return true
    }

    fun performUndo() {
        val external = onUndoRequest
        if (external != null) {
            external()
        } else {
            cancelActiveGesture()
            store.undo()
            refreshSnapshot()
        }
    }

    fun performRedo() {
        val external = onRedoRequest
        if (external != null) {
            external()
        } else {
            cancelActiveGesture()
            store.redo()
            refreshSnapshot()
        }
    }

    fun commitActiveGesture() {
        val tx = activeGestureTx ?: return
        activeGestureTx = null
        tx.commit()
        refreshSnapshot()
    }

    fun cancelActiveGesture(): Boolean {
        val tx = activeGestureTx
        if (tx != null && tx.isActive) {
            activeGestureTx = null
            tx.cancel()
            refreshSnapshot()
            return true
        }
        if (store.hasOpenTransaction) {
            store.cancelActiveTransaction()
            refreshSnapshot()
            return true
        }
        return false
    }

    internal fun applyDocumentMutation(
        label: String,
        useActiveGesture: Boolean,
        transform: (DeckDocument) -> DeckDocument,
    ): Boolean {
        val tx = activeGestureTx
        if (useActiveGesture && tx != null && tx.isActive) {
            tx.update(transform)
            refreshSnapshot()
            return true
        }
        val ok = store.edit(label, transform)
        if (ok) refreshSnapshot()
        return ok
    }

    // ── Beat Header Motion Stagger & Phases ───────────────────────────────────────────────────────

    fun updateBeatStagger(
        slideId: String,
        beatIndex: Int,
        ms: Int? = null,
        order: StaggerOrder? = null,
        reverse: Boolean? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = updateBeatStaggerImpl(slideId, beatIndex, ms, order, reverse, useActiveGesture)

    fun updateBeatPhaseTiming(
        slideId: String,
        beatIndex: Int,
        phase: SlotPhase,
        delayMs: Int? = null,
        durationMs: Int? = null,
        curve: Curve? = null,
        keepExistingDelay: Boolean = true,
        keepExistingDuration: Boolean = true,
        keepExistingCurve: Boolean = true,
        useActiveGesture: Boolean = false,
    ): Boolean = updateBeatPhaseTimingImpl(
        slideId,
        beatIndex,
        phase,
        delayMs,
        durationMs,
        curve,
        keepExistingDelay,
        keepExistingDuration,
        keepExistingCurve,
        useActiveGesture,
    )

    fun setBeatNodeManualDelay(
        slideId: String,
        beatIndex: Int,
        nodeId: String,
        delayMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = setBeatNodeManualDelayImpl(slideId, beatIndex, nodeId, delayMs, useActiveGesture)

    fun resetBeatNodeManualDelay(
        slideId: String,
        beatIndex: Int,
        nodeId: String,
    ): Boolean = resetBeatNodeManualDelayImpl(slideId, beatIndex, nodeId)

    // ── Transition Header Motion Stagger & Phases ─────────────────────────────────────────────────

    fun updateTransitionType(
        fromSlideId: String,
        type: TransitionType,
    ): Boolean = updateTransitionTypeImpl(fromSlideId, type)

    fun updateTransitionDirection(
        fromSlideId: String,
        direction: String?,
    ): Boolean = updateTransitionDirectionImpl(fromSlideId, direction)

    fun updateTransitionDuration(
        fromSlideId: String,
        durationMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = updateTransitionDurationImpl(fromSlideId, durationMs, useActiveGesture)

    fun updateTransitionStagger(
        fromSlideId: String,
        ms: Int? = null,
        order: StaggerOrder? = null,
        reverse: Boolean? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = updateTransitionStaggerImpl(fromSlideId, ms, order, reverse, useActiveGesture)

    fun updateTransitionPhaseTiming(
        fromSlideId: String,
        phase: SlotPhase,
        delayMs: Int? = null,
        durationMs: Int? = null,
        curve: Curve? = null,
        keepExistingDelay: Boolean = true,
        keepExistingDuration: Boolean = true,
        keepExistingCurve: Boolean = true,
        useActiveGesture: Boolean = false,
    ): Boolean = updateTransitionPhaseTimingImpl(
        fromSlideId,
        phase,
        delayMs,
        durationMs,
        curve,
        keepExistingDelay,
        keepExistingDuration,
        keepExistingCurve,
        useActiveGesture,
    )

    fun setTransitionNodeManualDelay(
        fromSlideId: String,
        nodeId: String,
        delayMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = setTransitionNodeManualDelayImpl(fromSlideId, nodeId, delayMs, useActiveGesture)

    fun resetTransitionNodeManualDelay(
        fromSlideId: String,
        nodeId: String,
    ): Boolean = resetTransitionNodeManualDelayImpl(fromSlideId, nodeId)

    // ── Track Bar Direct Manipulation (Move Start, Resize Duration, Curve) ───────────────────────

    /** Adjusts a track bar's start offset (see [DocumentTimelineTrackEdits.dragTrackBarStart]). */
    fun dragTrackBarStart(
        ref: DocumentTimelineTrackRef,
        newRelativeStartMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = DocumentTimelineTrackEdits.dragTrackBarStart(this, ref, newRelativeStartMs, useActiveGesture)

    /** Resizes a track bar's right edge to [newDurationMs]. */
    fun resizeTrackBarDuration(
        ref: DocumentTimelineTrackRef,
        newDurationMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = DocumentTimelineTrackEdits.resizeTrackBarDuration(this, ref, newDurationMs, useActiveGesture)

    fun updateTrackCurve(
        ref: DocumentTimelineTrackRef,
        curve: Curve,
        useActiveGesture: Boolean = false,
    ): Boolean = DocumentTimelineTrackEdits.updateTrackCurve(this, ref, curve, useActiveGesture)

    fun updateBuildTiming(
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        delayMs: Int? = null,
        durationMs: Int? = null,
        curve: Curve? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = applyDocumentMutation("Update build timing", useActiveGesture) { doc ->
        DocumentTimelineMutationSupport.updateBuildTimingDoc(doc, slideId, nodeId, buildIndex, delayMs, durationMs, curve)
    }

    fun updateSpecimenTrack(
        slideId: String,
        nodeId: String,
        trackName: String,
        delayMs: Int? = null,
        durationMs: Int? = null,
        curve: Curve? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = applyDocumentMutation("Update specimen track timing", useActiveGesture) { doc ->
        DocumentTimelineMutationSupport.updateSpecimenTrackDoc(doc, slideId, nodeId, trackName, delayMs, durationMs, curve)
    }

    // ── Intra-Text Fragment Stagger & Morph Phases ────────────────────────────────────────────────

    fun currentFragmentManualDelays(ref: DocumentTimelineTrackRef): Map<String, Int> =
        DocumentTimelineMutationSupport.currentFragmentManualDelays(store.document, ref)

    fun currentTextMorphSpec(ref: DocumentTimelineTrackRef): TextMorphSpec? =
        DocumentTimelineMutationSupport.currentTextMorphSpec(store.document, ref)

    fun setFragmentManualDelay(
        ref: DocumentTimelineTrackRef,
        fragmentAddress: String,
        delayMs: Int,
        useActiveGesture: Boolean = false,
    ): Boolean = setFragmentManualDelayImpl(ref, fragmentAddress, delayMs, useActiveGesture)

    fun resetFragmentManualDelay(
        ref: DocumentTimelineTrackRef,
        fragmentAddress: String,
    ): Boolean = resetFragmentManualDelayImpl(ref, fragmentAddress)

    fun updateTextMorphStagger(
        ref: DocumentTimelineTrackRef,
        ms: Int? = null,
        order: StaggerOrder? = null,
        reverse: Boolean? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = updateTextMorphStaggerImpl(ref, ms, order, reverse, useActiveGesture)

    fun updateTextMorphPhaseTiming(
        ref: DocumentTimelineTrackRef,
        phase: SlotPhase,
        delayMs: Int? = null,
        durationMs: Int? = null,
        curve: Curve? = null,
        useActiveGesture: Boolean = false,
    ): Boolean = updateTextMorphPhaseTimingImpl(ref, phase, delayMs, durationMs, curve, useActiveGesture)

    fun setLoopPeriodMs(loopId: String, periodMs: Long, useActiveGesture: Boolean = false): Boolean =
        DocumentTimelineTrackEdits.setLoopPeriodMs(this, loopId, periodMs, useActiveGesture)

    fun setLoopPauseMs(loopId: String, pauseMs: Long, useActiveGesture: Boolean = false): Boolean =
        DocumentTimelineTrackEdits.setLoopPauseMs(this, loopId, pauseMs, useActiveGesture)

    fun setLoopIterations(loopId: String, iterations: Int?, useActiveGesture: Boolean = false): Boolean =
        DocumentTimelineTrackEdits.setLoopIterations(this, loopId, iterations, useActiveGesture)

    fun resetLoopPeriodMs(loopId: String): Boolean =
        DocumentTimelineTrackEdits.resetLoopPeriodMs(this, loopId)

    fun resetLoopConfig(loopId: String): Boolean =
        DocumentTimelineTrackEdits.resetLoopConfig(this, loopId)

    fun insertBeat(slideId: String, atBeat: Int): Boolean = insertBeatImpl(slideId, atBeat)

    fun deleteBeat(slideId: String, beatIndex: Int): Boolean = deleteBeatImpl(slideId, beatIndex)

    fun deleteBuild(slideId: String, nodeId: String, buildIndex: Int): Boolean =
        deleteBuildImpl(slideId, nodeId, buildIndex)

    fun addBuild(
        slideId: String,
        nodeId: String,
        build: Build,
        insertBeatIfNeeded: Boolean = false,
    ): Boolean = addBuildImpl(slideId, nodeId, build, insertBeatIfNeeded)

    fun moveBuild(
        slideId: String,
        nodeId: String,
        fromIndex: Int,
        toIndex: Int,
        targetBeat: Int? = null,
    ): Boolean = moveBuildImpl(slideId, nodeId, fromIndex, toIndex, targetBeat)

    fun duplicateBuild(
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        targetBeat: Int? = null,
    ): Boolean = duplicateBuildImpl(slideId, nodeId, buildIndex, targetBeat)

    fun handleKeyEvent(
        ev: KeyEvent,
        textInputHasFocus: Boolean = false,
        osName: String = System.getProperty("os.name").orEmpty(),
    ): Boolean = handleTimelineKeyEventImpl(ev, textInputHasFocus, osName)

    fun handleShortcut(
        key: Key,
        isCommandDown: Boolean = false,
        isShiftDown: Boolean = false,
        textInputHasFocus: Boolean = false,
    ): Boolean = handleTimelineShortcut(
        controller = this,
        key = key,
        isCommandDown = isCommandDown,
        isShiftDown = isShiftDown,
        textInputHasFocus = textInputHasFocus,
    )
}
