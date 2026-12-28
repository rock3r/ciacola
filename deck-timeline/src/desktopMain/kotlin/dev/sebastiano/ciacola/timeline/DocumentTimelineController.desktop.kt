package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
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
import dev.sebastiano.ciacola.ui.EditDrags
import dev.sebastiano.ciacola.ui.StudioChangeCue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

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

    /** Runs before an edit that can add, delete or move Build Steps or animations: typed text is saved while their numbers are still right. */
    var onBeforeBuildStepEdit: (() -> Unit)? = null

    /** Looks up the `fvar` axes of a text node's font for the Animate inspector's axis controls. */
    var fontAxisCatalog: FontAxisCatalog = FontAxisCatalog.Empty

    /** The Google Fonts families the Font cycle pickers offer and embed; `null` offers none. */
    var googleFonts: dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource? = null

    var snapshot: DocumentTimelineSnapshot by mutableStateOf(DocumentTimelineSnapshot.Empty, referentialEqualityPolicy())
        private set

    private var selectionState: DocumentTimelineSelection by mutableStateOf(DocumentTimelineSelection.None)

    /**
     * The primary timeline selection: a track or loop row, a beat or transition header, or nothing.
     * With several rows selected it is the row clicked last; [selectedTrackIds] lists them all.
     * Every change through this setter drops the other rows, so only the multi-selection operations
     * (see `TimelineRowSelection.desktop.kt`) keep them.
     */
    var selection: DocumentTimelineSelection
        get() = selectionState
        internal set(value) {
            selectionState = value
            rowSelection.reset()
        }

    /** The extra rows of a multi-row selection; see `TimelineRowSelection.desktop.kt`. */
    internal val rowSelection = TimelineRowSelection()

    var expandedTextTrackId: String? by mutableStateOf(null)
        internal set

    var selectedFragmentAddress: String? by mutableStateOf(null)

    /** The Exit, Move or Enter bar picked on a text morph (track id to phase): the timeline and Animate show the same one. */
    var selectedMorphPhase: Pair<String, SlotPhase>? by mutableStateOf(null)

    private var playheadState by mutableIntStateOf(0)

    var playheadMs: Int
        get() = playheadState
        private set(value) {
            playheadState = value
            if (followingPlayhead) followPlayhead()
        }

    private var playingState by mutableStateOf(false)

    /**
     * Whether the timeline plays. Every Play entry point (the transport button, the `Space` and `K`
     * shortcuts, and the Studio playback driver) sets it, so starting playback here reveals the
     * playhead and starts following it; see [followPlayhead].
     */
    var isPlaying: Boolean
        get() = playingState
        set(value) {
            if (playingState == value) return
            playingState = value
            if (value) startFollowingPlayhead() else followingPlayhead = false
        }

    /**
     * `true` while playback should keep the playhead in view. Plain fields, not snapshot state:
     * nothing draws them, and the per-frame check must not cause recomposition.
     */
    private var followingPlayhead = false
    internal var followStartUserNavigationCount = 0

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
        internal set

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

    // Snapshot state, so effects that wait for a gesture to end wake up when it commits or cancels.
    private var activeGestureTx: EditTransaction? by mutableStateOf(null)

    // Decides when [snapshot] is out of date and plans it; see TimelineSnapshotSync.desktop.kt.
    internal val snapshotSync = TimelineSnapshotSync(this)
    internal val editedTimings = EditedTimings()

    val hasActiveGesture: Boolean
        get() = activeGestureTx?.isActive == true

    private var gestureBaseSnapshot: DocumentTimelineSnapshot? = null

    /** The bars an edit is planned from: as the open gesture found them, because each of its steps is written onto that document. */
    internal val editBaseSnapshot: DocumentTimelineSnapshot get() = gestureBaseSnapshot?.takeIf { hasActiveGesture } ?: snapshot

    internal val activeThemeName: String? get() = themeNameProvider()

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
     * caching (re-planning ONLY changed slide `N` and transitions `N-1 -> N`, `N -> N+1`). Plans on
     * the calling thread; [keepSnapshotInSync] plans reloads of the deck file off the UI thread instead.
     */
    fun refreshSnapshot(force: Boolean = false): DocumentTimelineSnapshot = snapshotSync.refreshNow(force)

    /** Re-plans [snapshot] after every document change until cancelled: reloads on [planningDispatcher], local edits at once. */
    suspend fun keepSnapshotInSync(planningDispatcher: CoroutineDispatcher = Dispatchers.Default) {
        snapshotSync.keepInSync(planningDispatcher)
    }

    /** Shows [built], planned from [doc], and keeps the playhead and presented location valid in it. */
    internal fun applyPlannedSnapshot(doc: DeckDocument, built: DocumentTimelineSnapshot, planNanos: Long): DocumentTimelineSnapshot {
        snapshot = built
        lastRefreshDurationNanos = planNanos
        updateViewportLength(built.snapshot.totalDurationMs)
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
    internal val motionPathPoints = MotionPathPointSelection() // The selected motion path point on the stage (#375).

    /** The cue on build steps that a re-plan changed ([cueReplanSince], #514). The header band draws it. */
    val replanCue: StudioChangeCue<List<TimelineCueSpan>> = StudioChangeCue()

    /**
     * Opens the Add Animation menu for a node, as `⇧⌘A` does: the Studio wires it to switch to the
     * Animate inspector first. Timeline menus offer "Add Animation…" only while it is set (#170).
     */
    var onAddAnimationRequest: ((nodeId: String) -> Unit)? = null
    var effectPreviewRenderer: EffectPreviewRenderer? by mutableStateOf(null) // Effect browser previews; null shows placeholders.
    var stagePreview: StagePreview? by mutableStateOf(null) // Motion the stage plays over itself from a picker; never saved.

    /** Node whose tracks are highlighted (from stage/Design selection or a track click). */
    /** Builds held by "Copy builds" for pasting onto other nodes (see [DocumentTimelineBuildClipboard]). */
    var copiedBuilds: CopiedBuilds? by mutableStateOf(null)
    internal var buildClipboardReport: BuildClipboardReport? by mutableStateOf(null)
    var highlightedNodeId: String? by mutableStateOf(null)
        internal set

    internal fun clearTrackSelectionForBuildDelete() {
        selection = DocumentTimelineSelection.None
        expandedTextTrackId = null
        selectedFragmentAddress = null
    }

    /** Bumped whenever the current selection should be scrolled into view (rows + time bar). */
    var revealRequestNonce: Int by mutableIntStateOf(0)
        internal set

    /** Bumped when an external shortcut or context menu asks the Animate tab to open the Add Animation menu. */
    var addAnimationMenuRequestNonce: Int by mutableIntStateOf(0)
        private set

    /** True while an Add Animation menu open request has not yet been consumed by the Animate inspector. */
    var pendingAddAnimationMenuRequest: Boolean by mutableStateOf(false)
        internal set

    /** The transition (from, to) whose Type picker Add Transition asked to open, until that picker opens. */
    var transitionPickerRequest: Pair<String, String>? by mutableStateOf(null)
        internal set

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

    internal fun clearNodeScopedSelection() {
        if (selection is DocumentTimelineSelection.Track || selection is DocumentTimelineSelection.Loop) {
            selection = DocumentTimelineSelection.None
            expandedTextTrackId = null
            selectedFragmentAddress = null
        }
    }

    /**
     * Tells the stage which element the selected row belongs to. Picking one row while several rows or
     * several stage elements are selected ([fromMultiSelection]) goes through [onSelectedNodesChanged]
     * when set, so the stage drops the other elements even when the primary one stays the same.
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
        viewport.noteUserNavigation()
        val range = if (trackFilterMode == TimelineTrackFilterMode.CurrentSlide) activeSlideTimeRange() else null
        viewport.animated(surface) {
            if (range != null) zoomToRange(range.first, range.second, surface = surface) else zoomToFit(surface)
        }
    }

    private var selectionCheckedForSlideId: String? = null // Not snapshot state: nothing draws it.

    private fun syncSelectionIfStaleForSlide(slideId: String?, beatIndex: Int) {
        if (slideId == null) return
        val sameSlide = slideId == selectionCheckedForSlideId
        selectionCheckedForSlideId = slideId
        if (DocumentTimelineSelectionSupport.staysSelected(selection, snapshot, slideId, currentPresentedSceneIndex, sameSlide)) return
        selection = DocumentTimelineSelection.BeatHeader(slideId, beatIndex)
        expandedTextTrackId = null
        selectedFragmentAddress = null
        highlightedNodeId = null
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

    /**
     * Starts following the playhead for this playback: reveals it if it is off screen, without
     * changing zoom. Follow stops for the rest of the playback once the user scrolls or zooms.
     */
    private fun startFollowingPlayhead() {
        followStartUserNavigationCount = viewport.userNavigationCount
        followingPlayhead = activeSubCompLoopId == null
        if (followingPlayhead) {
            viewport.pageToTimeIfNeeded(playheadMs.toFloat(), offscreenOnly = true)
        }
    }

    /**
     * Pages the timeline while playback moves the playhead: when the playhead reaches the right-hand
     * margin, or jumps off screen, it lands near the left edge again. Runs on every playhead update,
     * so it only reads a few numbers and allocates nothing.
     */
    private fun followPlayhead() {
        if (viewport.userNavigationCount != followStartUserNavigationCount) {
            followingPlayhead = false
            return
        }
        if (isScrubbingRuler || activeSubCompLoopId != null) return
        viewport.pageToTimeIfNeeded(playheadMs.toFloat())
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

    /** Opens the timeline of [loopId], on a slide and a build step that show it (see [showLoopOnStage]). */
    fun enterLoopSubComp(loopId: String) {
        val ref = snapshot.trackRefsByTrackId["doc:loop:$loopId"] as? DocumentTimelineTrackRef.LoopTrackBar
            ?: return
        isPlaying = false
        showLoopOnStage(ref)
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

    /**
     * Selects one row. When the author picks it ([picked]), only its element stays selected on stage, also
     * when the row was selected already. An edit that selects the row it changed keeps the other elements.
     */
    fun selectTrack(trackId: String, blockId: String? = null, picked: Boolean = true) {
        pendingAddAnimationMenuRequest = false
        val previous = selection
        val wasMulti = hasMultiRowSelection || (picked && stageSelectionIds.size > 1)
        suppressAutoFrameFromScrub = false
        selection = DocumentTimelineSelection.Track(trackId, blockId)
        val ref = snapshot.trackRefsByTrackId[trackId]
        // The fragment rows open from the Animate pane; selecting a bar never adds rows.
        expandedTextTrackId = null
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
        snapshot.beatHeader(slideId, beatIndex)?.let { viewport.animated { ensureTimeVisible(it.startMs.toFloat()) } }
        // Header / cleared timeline selections clear the stage element selection too (no drift).
        onSelectedNodeChanged?.invoke(null)
    }

    fun selectTransitionHeader(fromSlideId: String, toSlideId: String) {
        pendingAddAnimationMenuRequest = false
        transitionPickerRequest = null
        selection = DocumentTimelineSelection.TransitionHeader(fromSlideId, toSlideId)
        expandedTextTrackId = null
        selectedFragmentAddress = null
        highlightedNodeId = null
        snapshot.transitionHeader(fromSlideId, toSlideId)?.let { viewport.animated { ensureTimeVisible(it.startMs.toFloat()) } }
        // Header / cleared timeline selections clear the stage element selection too (no drift).
        onSelectedNodeChanged?.invoke(null)
    }

    fun selectLoop(loopId: String) {
        pendingAddAnimationMenuRequest = false
        val previous = selection
        val wasMulti = hasMultiRowSelection || stageSelectionIds.size > 1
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

    // ── Multi-Row Selection (operations in TimelineRowSelection.desktop.kt) ──────────────────────

    /**
     * Fired with the primary element and every selected element when the user selects several rows
     * at once (`⌘`/`Ctrl`-click, `Shift`-click, `⌘A`), so the stage can select them all. When unset,
     * [onSelectedNodeChanged] gets the primary element only.
     */
    var onSelectedNodesChanged: ((primaryNodeId: String?, nodeIds: List<String>) -> Unit)? = null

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

    /** Opens a gesture. One with a non-null [mergeKey] joins the edit before it that has the same key ([DeckDocumentStore.edit]). */
    fun beginGesture(label: String, mergeKey: Any? = null): Boolean {
        if (activeGestureTx?.isActive == true) return true
        // A gesture reads its refs from the snapshot on every move, so bring the snapshot up to date first.
        if (snapshotSync.isBehindStore()) refreshSnapshot()
        onBeforeBeginGesture?.invoke()
        val tx = store.begin(label, mergeKey) ?: return false
        activeGestureTx = tx
        gestureBaseSnapshot = refreshSnapshot()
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
            pruneMissingSelection()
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
            pruneMissingSelection()
        }
    }

    fun commitActiveGesture() {
        val tx = activeGestureTx ?: return
        activeGestureTx = null
        tx.commit()
        refreshSnapshot()
    }

    /** Rolls back the open gesture, and stops the pointer drag that writes through it ([EditDrags]). */
    fun cancelActiveGesture(): Boolean {
        val tx = activeGestureTx
        when {
            tx != null && tx.isActive -> tx.cancel()
            store.hasOpenTransaction -> store.cancelActiveTransaction()
            else -> return false
        }
        activeGestureTx = null
        EditDrags.cancel()
        refreshSnapshot()
        return true
    }

    internal fun applyDocumentMutation(
        label: String,
        useActiveGesture: Boolean,
        mergeKey: Any? = null, // Joins the previous edit with the same key into one undo step (DeckDocumentStore.edit).
        transform: (DeckDocument) -> DeckDocument,
    ): Boolean {
        if (refuseEditOnStaleSnapshot()) return false
        val tx = activeGestureTx
        if (useActiveGesture && tx != null && tx.isActive) {
            tx.update(transform)
            refreshSnapshot()
            return true
        }
        val ok = store.edit(label, mergeKey, transform)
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
    ): Boolean = applyDocumentMutation("Update animation timing", useActiveGesture) { doc ->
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
        DocumentTimelineMutationSupport.currentFragmentManualDelays(store.document, themeNameProvider(), ref)

    fun currentTextMorphSpec(ref: DocumentTimelineTrackRef): TextMorphSpec? =
        DocumentTimelineMutationSupport.currentTextMorphSpec(store.document, themeNameProvider(), ref)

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

    fun resetLoopConfig(loopId: String): Boolean = DocumentTimelineTrackEdits.resetLoopConfig(this, loopId)

    fun insertBeat(slideId: String, atBeat: Int): Boolean = insertBeatImpl(slideId, atBeat)

    fun deleteBeat(slideId: String, beatIndex: Int): Boolean = deleteBeatImpl(slideId, beatIndex)

    fun deleteBuild(slideId: String, nodeId: String, buildIndex: Int): Boolean =
        deleteBuildImpl(slideId, nodeId, buildIndex)

    fun addBuild(
        slideId: String,
        nodeId: String,
        build: Build,
        insertBeatIfNeeded: Boolean = false,
    ): Boolean = addBuildImpl(slideId, nodeId, build, insertBeatIfNeeded) != null

    fun moveBuild(
        slideId: String,
        nodeId: String,
        fromIndex: Int,
        toIndex: Int,
    ): Boolean = moveBuildImpl(slideId, nodeId, fromIndex, toIndex)

    fun duplicateBuild(
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        targetBeat: Int? = null,
    ): Boolean = duplicateBuildImpl(slideId, nodeId, buildIndex, targetBeat)
}
