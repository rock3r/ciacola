package dev.sebastiano.ciacola.presenter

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
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.displaySlideTitle
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.document.stepAfterChange
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Full-stage blackout or whiteout curtain for live presenting pauses. */
enum class StageCurtain {
    None,
    Blackout,
    Whiteout,
}

/** Which window currently hosts the Quick Slide Jump dialog (`Cmd+G`). */
enum class JumpDialogHost {
    Story,
    Presenter,
}

/** Talk pacing status derived from elapsed talk time, target duration, and deck progress. */
enum class PaceStatus(val label: String) {
    OnPace("On pace"),
    Tight("Tight"),
    Over("Over"),
}

/** Run state of the presenter elapsed talk timer. */
enum class TimerRunState {
    Stopped,
    Running,
    Paused,
}

/** Snapshot of pre-show readiness hazards before entering a live talk. */
data class ReadinessStatus(
    val studioOpen: Boolean,
    val inspectOpen: Boolean,
    val openAuthoringTools: List<String> = emptyList(),
) {
    val hasAnyHazard: Boolean
        get() = studioOpen || inspectOpen || openAuthoringTools.isNotEmpty()

    val hasClosableAuthoringTools: Boolean
        get() = studioOpen || inspectOpen || openAuthoringTools.isNotEmpty()
}

/** Document address of one beat's speaker notes (`slides[slideId].beats[beatIndex].notes`). */
data class SpeakerNoteTarget(
    val slideId: String,
    val beatIndex: Int,
    /**
     * `DeckDocument.id` the target belongs to. A non-empty id must match `doc.id` exactly before a
     * draft is written; an empty id (synthetic/legacy targets) skips the deck-id check.
     */
    val deckId: String = "",
)

/**
 * Elapsed talk timer and pace calculator decoupled from UI composition.
 */
@Stable
class PresenterTimerState(
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    var runState: TimerRunState by mutableStateOf(TimerRunState.Stopped)
        private set

    private var accumulatedBeforeResumeMs by mutableLongStateOf(0L)
    private var startedAtMs by mutableLongStateOf(0L)

    var targetDurationMinutes: Int by mutableIntStateOf(DEFAULT_TARGET_MINUTES)
        private set

    fun elapsedSeconds(nowMs: Long = clockMillis()): Long = when (runState) {
        TimerRunState.Stopped -> 0L
        TimerRunState.Paused -> (accumulatedBeforeResumeMs / 1000L).coerceAtLeast(0L)
        TimerRunState.Running -> ((accumulatedBeforeResumeMs + (nowMs - startedAtMs).coerceAtLeast(0L)) / 1000L)
    }

    fun togglePlayPause() {
        val now = clockMillis()
        runState = when (runState) {
            TimerRunState.Stopped -> {
                accumulatedBeforeResumeMs = 0L
                startedAtMs = now
                TimerRunState.Running
            }

            TimerRunState.Running -> {
                accumulatedBeforeResumeMs += (now - startedAtMs).coerceAtLeast(0L)
                TimerRunState.Paused
            }

            TimerRunState.Paused -> {
                startedAtMs = now
                TimerRunState.Running
            }
        }
    }

    fun reset() {
        accumulatedBeforeResumeMs = 0L
        when (runState) {
            TimerRunState.Running -> startedAtMs = clockMillis()
            TimerRunState.Paused, TimerRunState.Stopped -> runState = TimerRunState.Stopped
        }
    }

    fun adjustTargetMinutes(deltaMinutes: Int) {
        targetDurationMinutes = (targetDurationMinutes + deltaMinutes)
            .coerceIn(MIN_TARGET_MINUTES, MAX_TARGET_MINUTES)
    }

    fun paceStatus(elapsedSeconds: Long, flatBeatIndex: Int, totalBeats: Int): PaceStatus {
        val targetSeconds = (targetDurationMinutes * 60L).coerceAtLeast(60L)
        val remainingSeconds = targetSeconds - elapsedSeconds
        if (remainingSeconds < 0L) return PaceStatus.Over
        if (elapsedSeconds == 0L) return PaceStatus.OnPace

        val elapsedFraction = elapsedSeconds.toFloat() / targetSeconds.toFloat()
        val deckFraction = if (totalBeats <= 1) 1f else flatBeatIndex.toFloat() / (totalBeats - 1).toFloat()
        val aheadOfScheduleTime = (elapsedFraction - deckFraction) > 0.15f
        val tightRemaining = remainingSeconds <= 180L &&
            flatBeatIndex < totalBeats - 1 &&
            (remainingSeconds.toFloat() / targetSeconds.toFloat()) < 0.20f
        return if (aheadOfScheduleTime || tightRemaining) PaceStatus.Tight else PaceStatus.OnPace
    }

    companion object {
        const val DEFAULT_TARGET_MINUTES = 35
        const val MIN_TARGET_MINUTES = 5
        const val MAX_TARGET_MINUTES = 180
        const val TARGET_STEP_MINUTES = 5

        fun formatMmSs(totalSeconds: Long): String {
            val safe = totalSeconds.coerceAtLeast(0L)
            val mins = safe / 60L
            val secs = safe % 60L
            return "${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
        }

        fun formatRemaining(elapsedSeconds: Long, targetMinutes: Int): String {
            val remaining = targetMinutes * 60L - elapsedSeconds
            return if (remaining >= 0L) {
                "${formatMmSs(remaining)} left"
            } else {
                "+${formatMmSs(-remaining)} over"
            }
        }
    }
}

/**
 * Presenter/coordinator for Ciacola's `F2` Presenter View, live stage curtain (`B`/`W`),
 * quick slide jump (`Cmd+G`), display routing, and pre-show readiness checks.
 */
@Stable
class PresenterController(
    initialAnimatic: Animatic,
    speakerNotesProvider: (Storyboard) -> DeckSpeakerNotes? = {
        StoryboardSpeakerNotesRegistry.forStoryboard(it)
    },
    isStudioOpenProvider: () -> Boolean = { false },
    isStageAuthoringChromeOpenProvider: (() -> Boolean)? = null,
    isInspectOpenProvider: () -> Boolean = { false },
    openAuthoringToolsProvider: () -> List<String> = { emptyList() },
    onEnterCleanShowModeAction: () -> Unit = {},
    /** Whether a show runs. By default a host has no shows of its own: a chosen screen only moves the slides. */
    isShowRunningProvider: () -> Boolean = { true },
    /** Starts a show as the host's own command does. Returns `false` when it cannot start one now. */
    onStartShow: () -> Boolean = { false },
    isExternalTextInputActiveProvider: () -> Boolean = { false },
    onRestoreStageFocus: () -> Unit = {},
    previewStoryboardProvider: (() -> Storyboard)? = null,
    nextPreviewStoryboardProvider: (() -> Storyboard)? = null,
    documentProvider: (() -> DeckDocument?)? = null,
    /**
     * The open deck itself: the same object for as long as it stays open, also when another program changes the
     * deck's id. Without it, a deck with another id is another deck.
     */
    openDeckProvider: (() -> Any?)? = null,
    /** The deck's title as the App Bar shows it (the deck catalog's name), or `null` to use the storyboard's title. */
    deckTitleProvider: (() -> String?)? = null,
    /**
     * Persists an inline speaker-notes edit into `beats[beatIndex].notes` of slide `slideId`
     * (`null` clears the note). When `null`, notes are read-only in Presenter View.
     */
    onSaveSpeakerNote: ((slideId: String, beatIndex: Int, note: String?) -> Boolean)? = null,
    /** `true` while notes editing is temporarily unavailable (e.g. a deck switch/quit is in flight). */
    notesEditingBlockedProvider: () -> Boolean = { false },
    initialNotesFontSizeSp: Float = DEFAULT_NOTES_FONT_SP,
    onNotesFontSizeChanged: ((Float) -> Unit)? = null,
    private val displayRouter: DisplayRoutingAdapter = AwtDisplayRouter(),
    timerClockMillis: () -> Long = System::currentTimeMillis,
    private val wallClockProvider: () -> String = { LocalTime.now().format(WALL_CLOCK_FORMATTER) },
) {
    var animatic: Animatic by mutableStateOf(initialAnimatic)
        internal set

    // Snapshot state, so composition follows a change that [rememberPresenterWindow] makes once the
    // frame is applied (#228). They compare by identity: a lambda has no other equality.
    internal var speakerNotesProvider: (Storyboard) -> DeckSpeakerNotes? by mutableStateOf(speakerNotesProvider, referentialEqualityPolicy())
    internal var isStudioOpenProvider: () -> Boolean by mutableStateOf(isStudioOpenProvider, referentialEqualityPolicy())
    internal var isStageAuthoringChromeOpenProvider: (() -> Boolean)? by mutableStateOf(isStageAuthoringChromeOpenProvider, referentialEqualityPolicy())
    internal var isInspectOpenProvider: () -> Boolean by mutableStateOf(isInspectOpenProvider, referentialEqualityPolicy())
    internal var openAuthoringToolsProvider: () -> List<String> by mutableStateOf(openAuthoringToolsProvider, referentialEqualityPolicy())
    internal var onEnterCleanShowModeAction: () -> Unit by mutableStateOf(onEnterCleanShowModeAction, referentialEqualityPolicy())
    internal var isShowRunningProvider: () -> Boolean by mutableStateOf(isShowRunningProvider, referentialEqualityPolicy())
    internal var onStartShow: () -> Boolean by mutableStateOf(onStartShow, referentialEqualityPolicy())
    internal var isExternalTextInputActiveProvider: () -> Boolean by mutableStateOf(isExternalTextInputActiveProvider, referentialEqualityPolicy())
    internal var onRestoreStageFocus: () -> Unit by mutableStateOf(onRestoreStageFocus, referentialEqualityPolicy())
    internal var previewStoryboardProvider: (() -> Storyboard)? by mutableStateOf(previewStoryboardProvider, referentialEqualityPolicy())
    internal var nextPreviewStoryboardProvider: (() -> Storyboard)? by mutableStateOf(nextPreviewStoryboardProvider, referentialEqualityPolicy())
    internal var documentProvider: (() -> DeckDocument?)? by mutableStateOf(documentProvider, referentialEqualityPolicy())
    internal var openDeckProvider: (() -> Any?)? by mutableStateOf(openDeckProvider, referentialEqualityPolicy())
    internal var deckTitleProvider: (() -> String?)? by mutableStateOf(deckTitleProvider, referentialEqualityPolicy())

    /** The deck title the top bar shows: the App Bar's title, else the storyboard's, else `Untitled Deck`. */
    fun deckTitle(): String =
        deckTitleProvider?.invoke()?.takeIf { it.isNotBlank() } ?: animatic.storyboard.title.ifBlank { "Untitled Deck" }
    internal var onSaveSpeakerNote: ((slideId: String, beatIndex: Int, note: String?) -> Boolean)? by mutableStateOf(onSaveSpeakerNote, referentialEqualityPolicy())
    internal var notesEditingBlockedProvider: () -> Boolean by mutableStateOf(notesEditingBlockedProvider, referentialEqualityPolicy())
    internal var onNotesFontSizeChanged: ((Float) -> Unit)? by mutableStateOf(onNotesFontSizeChanged, referentialEqualityPolicy())

    val timer = PresenterTimerState(timerClockMillis)

    var curtain: StageCurtain by mutableStateOf(StageCurtain.None)
        internal set

    var notesFontSizeSp: Float by mutableFloatStateOf(
        initialNotesFontSizeSp.coerceIn(MIN_NOTES_FONT_SP, MAX_NOTES_FONT_SP),
    )
        internal set

    var jumpDialogHost: JumpDialogHost? by mutableStateOf(null)
        internal set

    val jumpDialogOpen: Boolean
        get() = jumpDialogHost != null

    var isOverviewOpen: Boolean by mutableStateOf(false)
        internal set

    /** `true` while the speaker is typing notes inline (navigation shortcuts are suspended). */
    var isEditingNotes: Boolean by mutableStateOf(false)
        private set

    /** Whether the Presenter window has the keyboard. The dashboard follows its window's focus. */
    internal var isPresenterWindowFocused: Boolean by mutableStateOf(true)

    /**
     * `true` while the keys go to the open notes editor. In the Story window they do not: keys pressed
     * there work as usual, and a step made there saves the draft.
     */
    val notesEditorTakesKeys: Boolean
        get() = isEditingNotes && isPresenterWindowFocused

    /** `(slideId, beatIndex)` captured when inline notes editing started. */
    var editingNoteTarget: SpeakerNoteTarget? by mutableStateOf(null)
        private set

    /** Incremented per [beginEditingNotes] so reopening the same target starts a fresh editor session. */
    var editingSessionId: Long by mutableLongStateOf(0L)
        private set

    /** Normalized stored note captured by [beginEditingNotes]; drafts equal to it are not written. */
    private var editingNoteInitial: String? = null

    /** The edited slide when the author began to type, to find the note's step again. See [editedStepNow]. */
    private var editingNoteSlide: SlideSpec? = null

    /** What [openDeckProvider] gave when the author began to type. */
    private var editingNoteDeck: Any? = null

    /** The text a new editor starts with, and the draft while no editor shows it (see [activeDraftProvider]). */
    internal var editingNoteDraft: String = ""
        private set

    /**
     * `true` after the deck refused to save the draft while the editor was closing: during a drag in Studio,
     * in a deck that became read-only, or when the slide or Build Step of the note is gone ([isEditedNoteGone]).
     * The draft is kept until [saveRefusedNotes] can save it.
     */
    var hasRefusedNotes: Boolean by mutableStateOf(false)
        private set

    /** The draft that the deck refused to save, as it is now, or `null`. See [hasRefusedNotes]. */
    val refusedNotes: String?
        get() = if (hasRefusedNotes) currentEditingDraft() else null

    /**
     * Reads the live editor text synchronously (registered by the notes editor while composed), so
     * auto-commit on navigation never lags a frame behind the latest keystroke.
     */
    internal var activeDraftProvider: (() -> String)? = null

    val isExternalTextInputActive: Boolean
        get() = isExternalTextInputActiveProvider()

    var availableDisplays: List<DisplayScreenInfo> by mutableStateOf(displayRouter.screens())
        private set

    /** Remembers which screen shows the slides, per set of connected screens (#330). */
    internal var presentScreenMemory: PresentScreenMemory = InMemoryPresentScreenMemory()

    /** `true` after [startPresenting] put the Story window in full screen, until [stopPresenting]. */
    private var presentingFullscreen = false

    /** The screen the slides were last sent to while presenting, or `null` before any. */
    private var slidesScreenId: String? = null

    private var advanceJob: Job? = null

    /**
     * The Story window's scope, while that window shows the stage. Steps and jumps run in it, so closing
     * the Presenter window during a transition does not stop the stage half-way between two slides.
     */
    internal var stageScope: CoroutineScope? = null

    /**
     * The step that the stage heads for, so the notes change at the press of Next. A playhead that the author
     * parked at the start of a transition heads nowhere yet: then it is the step on stage.
     */
    val currentIndex: Storyboard.Index
        get() = if (animatic.restedAtBoundaryBySeek) animatic.presentedStageIndex() else animatic.targetIndex

    val slideCount: Int
        get() = animatic.storyboard.scenes.size

    val currentSceneIndex: Int
        get() = currentIndex.sceneIndex.coerceIn(0, (slideCount - 1).coerceAtLeast(0))

    val currentBeatIndex: Int
        get() = currentIndex.frameIndex.coerceAtLeast(0)

    val currentBeatCount: Int
        get() = animatic.storyboard.scenes.getOrNull(currentSceneIndex)?.frames?.size?.coerceAtLeast(1) ?: 1

    val isTransitioning: Boolean
        get() {
            if (animatic.restedAtBoundaryBySeek) return false
            val inFlightFraction = animatic.activeFraction in 0.001f..0.999f &&
                animatic.activeFromStateIndex != animatic.activeToStateIndex
            return animatic.currentIndex != animatic.targetIndex || inFlightFraction
        }

    val transitionProgress: Float
        get() = if (isTransitioning) {
            animatic.activeFraction.coerceIn(0f, 1f)
        } else {
            1f
        }

    val canStepBackward: Boolean
        get() = animatic.storyboard.indices.firstOrNull()?.let { currentIndex > it } == true

    val canStepForward: Boolean
        get() = animatic.storyboard.indices.lastOrNull()?.let { currentIndex < it } == true

    val nextIndex: Storyboard.Index?
        get() {
            val indices = animatic.storyboard.indices
            val pos = indices.binarySearch(currentIndex)
            return if (pos >= 0) indices.getOrNull(pos + 1) else null
        }

    /**
     * Effective next step for the Presenter "Next" preview card: skips transient
     * `autoAdvanceMs == 0` bridge beats (and landing beat 0 while the stage moves through a
     * `0 ms` bridge beat into it) so the Next card always shows the step where the next press rests.
     */
    val nextPreviewIndex: Storyboard.Index? by derivedStateOf { findNextPreviewIndex() }

    /** `true` from a press of Next until its step rests. */
    private val movesForward: Boolean
        get() = !animatic.restedAtBoundaryBySeek && animatic.currentIndex < animatic.targetIndex

    private fun findNextPreviewIndex(): Storyboard.Index? {
        val indices = animatic.storyboard.indices
        val pos = indices.binarySearch(currentIndex)
        if (pos < 0 || pos + 1 >= indices.size) return null

        val nonSkipped = documentProvider?.invoke()?.slides?.filterNot { it.skipped }
            ?: return indices[pos + 1]

        fun beatAutoAdvanceMs(idx: Storyboard.Index): Int? =
            nonSkipped.getOrNull(idx.sceneIndex)?.beats?.getOrNull(idx.frameIndex)?.autoAdvanceMs

        var candidatePos = pos + 1
        // A forward step into a 0ms bridge beat goes on to the next slide's beat 0 by itself; advance
        // past it if another beat/slide follows. A bridge that the stage rests on (after Previous, a
        // jump, or at the start of the show) goes nowhere by itself, so the next press shows beat 0.
        if (movesForward &&
            beatAutoAdvanceMs(currentIndex) == 0 &&
            candidatePos + 1 < indices.size &&
            indices[candidatePos].sceneIndex != currentIndex.sceneIndex &&
            indices[candidatePos].frameIndex == 0
        ) {
            candidatePos += 1
        }

        // Skip over any 0ms auto-advance bridge beats along the forward path to show the true
        // resting beat/slide the presenter will land on after advancing.
        while (candidatePos + 1 < indices.size && beatAutoAdvanceMs(indices[candidatePos]) == 0) {
            candidatePos += 1
        }
        return indices[candidatePos]
    }

    val flatBeatIndex: Int
        get() = animatic.storyboard.indices.binarySearch(currentIndex).coerceAtLeast(0)

    val totalFlatBeats: Int
        get() = animatic.storyboard.indices.size.coerceAtLeast(1)

    // The Presenter window shows these few values of the document. They are derived, so an edit that
    // leaves them equal, such as each move of a Timeline bar, does not recompose its panes.
    private val speakerNotes: DeckSpeakerNotes by derivedStateOf {
        // Without `this`, the name means the constructor parameter here, which never changes.
        this.speakerNotesProvider(animatic.storyboard) ?: DeckSpeakerNotes.Empty
    }
    private val zoomLine: String? by derivedStateOf { findCurrentZoomLine() }
    private val noteTarget: SpeakerNoteTarget? by derivedStateOf { findCurrentNoteTarget() }

    fun currentSpeakerNotes(): DeckSpeakerNotes = speakerNotes

    fun resolvedCurrentNotes(): ResolvedSpeakerNotes =
        currentSpeakerNotes().resolve(animatic.storyboard, currentIndex)

    /** "Zooms into <target>" / "Returns to <hub>" when the current slide leaves by a zoom transition. */
    fun currentZoomLine(): String? = zoomLine

    private fun findCurrentZoomLine(): String? {
        val all = documentProvider?.invoke()?.slides ?: return null
        val nonSkipped = all.filterNot { it.skipped }
        val slide = nonSkipped.getOrNull(currentSceneIndex) ?: return null
        // Play order from the slides that play; titles and reprised hubs from every slide (a hub can
        // be skipped while its reprises play).
        return ZoomNavigation.departureLine(slide, nonSkipped.getOrNull(currentSceneIndex + 1), all)
    }

    fun currentSlideTitle(): String =
        humanizePresenterSlideTitle(resolvedCurrentNotes().sceneTitle, currentSceneIndex)

    fun nextStepLabel(): String {
        val next = nextPreviewIndex ?: return "End of Deck"
        return if (next.sceneIndex == currentSceneIndex) {
            "Next Build Step (${next.frameIndex + 1} of $currentBeatCount)"
        } else {
            val rawTitle = currentSpeakerNotes().sceneTitle(next.sceneIndex)
            val cleanTitle = humanizePresenterSlideTitle(rawTitle, next.sceneIndex)
            val num = next.sceneIndex + 1
            if (cleanTitle.equals("Slide $num", ignoreCase = true) || cleanTitle.isBlank()) {
                "Next Slide (#$num)"
            } else {
                "Next Slide (#$num) · $cleanTitle"
            }
        }
    }

    /** Returns `(oneBasedNumber, title)` entries for every non-skipped slide in the deck. */
    fun slideJumpEntries(): List<Pair<Int, String>> {
        val notes = currentSpeakerNotes()
        val nonSkipped = documentProvider?.invoke()?.slides?.filterNot { it.skipped }
        return (0 until slideCount).map { sceneIndex ->
            val docTitle = nonSkipped?.getOrNull(sceneIndex)?.title.orEmpty()
            val rawTitle = notes.sceneTitle(sceneIndex).ifBlank { docTitle }
            (sceneIndex + 1) to humanizePresenterSlideTitle(rawTitle, sceneIndex)
        }
    }

    fun wallClockText(): String = wallClockProvider()

    /** The `(slideId, beatIndex)` the current slide/beat's notes live at in the document. */
    fun currentNoteTarget(): SpeakerNoteTarget? = noteTarget

    private fun findCurrentNoteTarget(): SpeakerNoteTarget? {
        val doc = documentProvider?.invoke() ?: return null
        val slide = doc.slides.filterNot { it.skipped }.getOrNull(currentSceneIndex) ?: return null
        if (slide.beats.isEmpty()) return null
        return SpeakerNoteTarget(
            slideId = slide.id,
            beatIndex = currentBeatIndex.coerceIn(0, slide.beats.lastIndex),
            deckId = doc.id,
        )
    }

    /** `true` when inline notes editing is available for the current slide. */
    val canEditNotes: Boolean
        get() = onSaveSpeakerNote != null && !notesEditingBlockedProvider() && currentNoteTarget() != null

    /** `true` when this deck's notes can never be edited here (as opposed to temporarily blocked). */
    val isNotesReadOnly: Boolean
        get() = onSaveSpeakerNote == null

    /** The raw note stored at [target] (empty when unset). */
    fun storedNote(target: SpeakerNoteTarget?): String {
        val t = target ?: return ""
        val doc = documentProvider?.invoke() ?: return ""
        return doc.slides.firstOrNull { it.id == t.slideId }?.beats?.getOrNull(t.beatIndex)?.notes.orEmpty()
    }

    /** The raw note of each step of the slide of [target]: empty when the shown deck does not have it. */
    internal fun notesOfSlide(target: SpeakerNoteTarget?): List<String?> = slideOf(target)?.beats?.map { it.notes }.orEmpty()

    /** The slide of [target], or `null` when the shown deck does not have it. */
    private fun slideOf(target: SpeakerNoteTarget?): SlideSpec? {
        val document = documentProvider?.invoke() ?: return null
        if (target == null) return null
        if (target.deckId.isNotEmpty() && document.id != target.deckId && !isEditedDeckOpen()) return null
        return document.slides.firstOrNull { it.id == target.slideId }
    }

    /** Whether the deck in which the author began to type is known to be the open one, whatever its id is now. */
    private fun isEditedDeckOpen(): Boolean = editingNoteDeck != null && editingNoteDeck === openDeckProvider?.invoke()

    /**
     * Whether another program removed the slide or the Build Step of the note being edited, or gave the slide
     * another id. The text then has no safe place in the deck. The editor keeps it, so the author can copy it.
     */
    internal val isEditedNoteGone: Boolean
        get() {
            val target = editingNoteTarget ?: return false
            return isEditedDeckOpen() && documentProvider?.invoke() != null && editedStepNow(target) == null
        }

    /** Starts inline editing of the current slide/beat's notes. Returns `false` when unavailable. */
    fun beginEditingNotes(): Boolean {
        if (hasRefusedNotes) {
            reopenRefusedNotes()
            return true
        }
        if (onSaveSpeakerNote == null || notesEditingBlockedProvider()) return false
        val target = currentNoteTarget() ?: return false
        val stored = storedNote(target)
        editingNoteInitial = stored.normalizedNote()
        editingNoteDeck = openDeckProvider?.invoke()
        editingNoteSlide = slideOf(target)
        editingNoteDraft = stored
        editingNoteTarget = target
        editingSessionId++
        isEditingNotes = true
        return true
    }

    /** Updates the draft for callers without a live editor (the editor's text wins when composed). */
    fun updateEditingNoteDraft(text: String) {
        editingNoteDraft = text
    }

    /**
     * The note changed elsewhere (Studio's notes field, an undo) while the editor shows [text]. Returns
     * the new note for the editor to show, or `null` to leave it alone: the author changed the text
     * here, the note is the same, or it is gone or in another deck.
     */
    fun followStoredNote(text: String): String? {
        val target = editingNoteTarget ?: return null
        if (text.normalizedNote() != editingNoteInitial) return null
        val slide = slideOf(target) ?: return null
        val step = editedStepNow(target) ?: target.beatIndex
        val stored = (slide.beats.getOrNull(step) ?: return null).notes.orEmpty()
        val normalized = stored.normalizedNote()
        editingNoteTarget = target.copy(beatIndex = step)
        editingNoteSlide = slide
        if (normalized == editingNoteInitial) return null
        editingNoteInitial = normalized
        editingNoteDraft = stored
        return stored
    }

    private fun currentEditingDraft(): String = activeDraftProvider?.invoke() ?: editingNoteDraft

    private fun clearEditingState() {
        isEditingNotes = false
        editingNoteTarget = null
        activeDraftProvider = null
        editingNoteInitial = null
        editingNoteSlide = null
        editingNoteDeck = null
        editingNoteDraft = ""
        hasRefusedNotes = false
    }

    /** Discards the inline notes draft (explicit `Esc` / `Cancel`). */
    fun cancelEditingNotes() {
        clearEditingState()
    }

    /**
     * Closes an open inline editor, writing the draft back to the note it was opened on when it
     * changed and that note still exists in the same deck. Unchanged drafts add no history entry,
     * and a draft is never written into a different deck or a slide/build that disappeared.
     * When the deck refuses the save, or the note's place is gone from the open deck, the editor stays open
     * with its draft (see [hasRefusedNotes]). Returns `true` when the draft is done with and its editor is closed.
     */
    fun commitEditingNotesIfDirty(): Boolean {
        if (!isEditingNotes && !hasRefusedNotes) return false
        val note = currentEditingDraft().normalizedNote()
        if (note != null && note != editingNoteInitial && isEditedNoteGone) {
            if (!hasRefusedNotes) CiacolaLoggers.Present.warn("Keeping a typed note in its editor: its slide or Build Step is not in the deck any more")
            hasRefusedNotes = true
            return false
        }
        val target = if (note != editingNoteInitial) editedNoteNow() else null
        if (target != null && onSaveSpeakerNote?.invoke(target.slideId, target.beatIndex, note) != true) {
            hasRefusedNotes = true
            return false
        }
        clearEditingState()
        return true
    }

    /** Saves the draft that the deck refused before, and closes its editor. Call it when the deck takes edits again. */
    fun saveRefusedNotes() {
        if (hasRefusedNotes) commitEditingNotesIfDirty()
    }

    /** The Presenter window closed while the deck refuses the draft [text]: keeps it for [reopenRefusedNotes]. */
    internal fun keepRefusedNotesWithoutEditor(text: String) {
        editingNoteDraft = text
        isEditingNotes = false
    }

    /** The Presenter window opened again: shows the draft that the deck still refuses. */
    internal fun reopenRefusedNotes() {
        if (!hasRefusedNotes || isEditingNotes) return
        editingSessionId++
        isEditingNotes = true
    }

    /**
     * Saves a changed draft and closes its editor, as [commitEditingNotesIfDirty] does. An editor whose
     * text is unchanged stays open: it follows the note (see [followStoredNote]). Call it before an edit
     * that can renumber the Build Steps, because the draft knows its note by the step's number.
     * The editor also stays open when the deck refuses the save, for example during a drag or in a read-only deck,
     * and when the note's place is gone from the deck.
     * Returns `true` when an editor was closed.
     */
    fun commitChangedEditingNotes(): Boolean {
        val note = currentEditingDraft().normalizedNote()
        if ((!isEditingNotes && !hasRefusedNotes) || note == editingNoteInitial) return false
        if (note != null && isEditedNoteGone) return false
        val target = editedNoteNow()
        if (target != null && onSaveSpeakerNote?.invoke(target.slideId, target.beatIndex, note) != true) return false
        clearEditingState()
        return true
    }

    /**
     * Where the edited note is now, or `null` when the shown deck does not have its Build Step any more.
     * Another program can add or remove steps while the author types, and the step then has another number.
     */
    private fun editedNoteNow(): SpeakerNoteTarget? {
        val target = editingNoteTarget ?: return null
        val step = editedStepNow(target)
        if (step == null) CiacolaLoggers.Present.warn("Not saving a typed note: its Build Step is not in the deck any more")
        return step?.let { target.copy(beatIndex = it) }
    }

    /** The number that the step of [target] has now. The stage finds its step by its content, so the note does so first too. */
    private fun editedStepNow(target: SpeakerNoteTarget): Int? {
        val before = editingNoteSlide ?: return null
        val now = slideOf(target) ?: return null
        val byContent = if (before.beats.size == now.beats.size) null else stepAfterChange(before, target.beatIndex, now)
        return byContent ?: stepOfNote(before.beats.map { it.notes }, target.beatIndex, now.beats.map { it.notes })
    }

    /**
     * Closes the inline editor when the presented slide/build moved away from the note being edited
     * (Story-window navigation, deck switch), auto-committing a changed draft to the note it was
     * opened on (see [commitEditingNotesIfDirty]). When only the number of the note's step or the deck's id
     * changed, the editor stays open and goes along. Returns `true` when the editor was closed.
     */
    fun commitOrCancelEditingNotesIfTargetMoved(): Boolean {
        if (!isEditingNotes) return false
        val target = editingNoteTarget
        val current = currentNoteTarget()
        if (current == target) return false
        // The step is only found in the deck where the author began to type, so the deck's id says nothing more.
        if (target != null && current != null && editedStepNow(target)?.let { target.copy(beatIndex = it, deckId = current.deckId) } == current) {
            editingNoteTarget = current
            editingNoteSlide = slideOf(current)
            return false
        }
        return commitEditingNotesIfDirty()
    }

    /**
     * Saves [text] (blank clears the note) to the target captured by [beginEditingNotes]. Text that was
     * not changed is not written: the note can have changed elsewhere since the editor opened.
     * The editor stays open, and this returns `false`, when the text cannot be saved: the deck refuses it
     * or is read-only, or the note's Build Step is gone.
     */
    fun commitEditingNotes(text: String): Boolean {
        if (editingNoteTarget == null) {
            clearEditingState()
            return false
        }
        val note = text.normalizedNote()
        if (note != editingNoteInitial) {
            val target = editedNoteNow() ?: return false
            if (onSaveSpeakerNote?.invoke(target.slideId, target.beatIndex, note) != true) return false
        }
        clearEditingState()
        return true
    }

    fun readinessStatus(): ReadinessStatus = ReadinessStatus(
        studioOpen = isStudioOpenProvider(),
        inspectOpen = isInspectOpenProvider(),
        openAuthoringTools = openAuthoringToolsProvider(),
    )

    fun enterCleanShowMode() {
        onEnterCleanShowModeAction()
    }

    /**
     * `true` while the stage shows only the slides: no authoring tools and no Overview. A curtain stays
     * down for that long. Typing in the Presenter window or in the quick slide jump must not lift it.
     */
    fun isStageClean(): Boolean =
        !(isStageAuthoringChromeOpenProvider?.invoke() ?: isStudioOpenProvider()) &&
            !isInspectOpenProvider() &&
            openAuthoringToolsProvider().isEmpty() &&
            !isOverviewOpen

    /** `true` while the single-key show commands work: the stage is clean and no text field takes the keys. */
    fun isShowModeActive(): Boolean = isStageClean() && !isExternalTextInputActive && !jumpDialogOpen

    fun refreshDisplays(): List<DisplayScreenInfo> {
        val screens = displayRouter.screens()
        availableDisplays = screens
        return screens
    }

    /**
     * Presents on [screen]: starts a show there, or moves the slides of the show that runs. The menu
     * that lists the screens can be older than the last change to them, so this reads them again: a
     * screen that is gone is refused, and one that moved or changed size is used as it is now.
     *
     * A new show starts as with the host's own command. The choice is remembered, so
     * [startPresenting] plans that show with [screen] for the slides.
     *
     * When the presenter view is on the screen that the slides of a running show move to, it first
     * moves to the screen the slides leave, or else to another one. The slides would cover it otherwise.
     */
    fun presentOnDisplay(screen: DisplayScreenInfo): Boolean {
        val connected = refreshDisplays().firstOrNull { it.id == screen.id }
        if (connected == null) {
            CiacolaLoggers.Present.warn("Not presenting there: {} is not connected any more", screen.logDescription())
            return false
        }
        if (!isShowRunningProvider()) {
            val started = onStartShow()
            CiacolaLoggers.Present.info("Starting a show on {} (started: {})", connected.logDescription(), started)
            // The show itself starts when the mode change reaches the host, after this.
            if (started) rememberSlidesScreen(connected.id)
            return started
        }
        if (displayRouter.presenterScreenId() == connected.id) {
            val others = availableDisplays.filter { it.id != connected.id }
            (others.firstOrNull { it.id == slidesScreenId } ?: others.firstOrNull())?.let { displayRouter.placePresenterOn(it) }
        }
        val moved = displayRouter.presentStoryOn(connected)
        CiacolaLoggers.Present.info("Moving the slides to {} (moved: {})", connected.logDescription(), moved)
        if (moved) rememberSlidesScreen(connected.id)
        return moved
    }

    fun swapAudienceAndPresenterDisplays(): Boolean {
        // The choice is remembered for the connected screens, and the last list can be older than an unplug.
        refreshDisplays()
        val newSlidesScreenId = displayRouter.swapSlidesDestinationId()
        val swapped = displayRouter.swapAudienceAndPresenter()
        CiacolaLoggers.Present.info(
            "Swapping the slides and the presenter view (slides to {}, swapped: {})",
            newSlidesScreenId ?: "unknown",
            swapped,
        )
        if (swapped && newSlidesScreenId != null) rememberSlidesScreen(newSlidesScreenId)
        return swapped
    }

    private fun rememberSlidesScreen(screenId: String) {
        slidesScreenId = screenId
        val screens = availableDisplays
        if (screens.size < 2 || screens.none { it.id == screenId }) return
        presentScreenMemory.rememberSlidesScreen(PresentScreenPlanner.layoutKey(screens), screenId)
    }

    /**
     * Remembers the screen the presenter view is on while presenting, so the next start puts it
     * back there when the speaker moved it. Call it only while presenting; it runs until cancelled.
     * It waits [settleMs] first, so the start's own move of the presenter view finishes, then
     * checks every [pollMs] and remembers a screen only when it is seen twice in a row and does not
     * show the slides.
     */
    suspend fun rememberPresenterScreenWhilePresenting(settleMs: Long = 3_000L, pollMs: Long = 1_000L) {
        delay(settleMs)
        var lastSeen: String? = null
        while (true) {
            val seen = displayRouter.presenterScreenId()
            if (seen != null && seen == lastSeen) rememberPresenterScreen(seen)
            lastSeen = seen
            delay(pollMs)
        }
    }

    private fun rememberPresenterScreen(screenId: String) {
        if (screenId == slidesScreenId) return
        val screens = displayRouter.screens()
        if (screens.size < 2 || screens.none { it.id == screenId }) return
        val key = PresentScreenPlanner.layoutKey(screens)
        if (presentScreenMemory.presenterScreenIdFor(key) == screenId) return
        CiacolaLoggers.Present.info("Remembering the presenter view screen {} for these screens", screenId)
        presentScreenMemory.rememberPresenterScreen(key, screenId)
    }

    /**
     * Starts presenting: the slides go full screen on the chosen screen and, with two or more
     * screens, the presenter view opens on another one. With a single screen the presenter view
     * closes. [setPresenterViewVisible] shows or hides the presenter view window.
     */
    fun startPresenting(setPresenterViewVisible: (Boolean) -> Unit): PresentScreenPlan? {
        val screens = refreshDisplays()
        val plan = PresentScreenPlanner.plan(screens, presentScreenMemory)
        if (plan == null) {
            CiacolaLoggers.Present.warn("Entering Present: no screen found ({} screens reported)", screens.size)
            return null
        }
        CiacolaLoggers.Present.info(
            "Entering Present with {} screens: slides on {}, presenter view on {}",
            screens.size,
            plan.slides.logDescription(),
            plan.presenter?.logDescription() ?: "none",
        )
        slidesScreenId = plan.slides.id
        setPresenterViewVisible(plan.presenter != null)
        plan.presenter?.let { displayRouter.placePresenterOn(it) }
        presentingFullscreen = displayRouter.presentStoryOn(plan.slides)
        if (!presentingFullscreen) {
            CiacolaLoggers.Present.warn("Entering Present: the slides window was not found, so it stays as it is")
        }
        return plan
    }

    /** Leaves the full screen that [startPresenting] entered. Does nothing otherwise. */
    fun stopPresenting(): Boolean {
        if (!presentingFullscreen) return false
        presentingFullscreen = false
        val exited = displayRouter.exitStoryFullscreen()
        CiacolaLoggers.Present.info("Leaving Present full screen (slides window found: {})", exited)
        return exited
    }

    /**
     * Logs each slide and beat change at DEBUG until cancelled. Call it only while presenting; it
     * writes one line per step, never per frame, and only ids and numbers.
     */
    suspend fun logNavigation() {
        val log = CiacolaLoggers.Present
        if (!log.isDebugEnabled) return
        snapshotFlow { currentIndex }.distinctUntilChanged().collect { index ->
            val slideId = documentProvider?.invoke()?.slides?.filterNot { it.skipped }
                ?.getOrNull(index.sceneIndex)?.id
            log.debug(
                "Present at slide {} ({} of {}), beat {}",
                slideId ?: "unknown",
                index.sceneIndex + 1,
                slideCount,
                index.frameIndex,
            )
        }
    }

    /** Moves one build step. It runs in [scope] only when no Story window shows the stage. */
    fun step(scope: CoroutineScope, direction: AdvanceDirection) {
        if (isEditingNotes) commitEditingNotesIfDirty()
        if (curtain != StageCurtain.None) {
            curtain = StageCurtain.None
        }
        // Animatic.advance supersedes the running press itself. Cancelling the previous press's
        // job here instead would drop that press if it had not started yet.
        val job = (stageScope ?: scope).launch { animatic.advance(direction) }
        advanceJob = job
        job.invokeOnCompletion { if (advanceJob === job) advanceJob = null }
    }

    /** Jumps to a slide by its number. It runs in [scope] only when no Story window shows the stage. */
    fun jumpToSlide(scope: CoroutineScope, oneBasedSlide: Int): Boolean {
        val targetScene = oneBasedSlide - 1
        if (targetScene !in 0 until slideCount) return false
        val targetIdx = Storyboard.Index(targetScene, 0)
        if (targetIdx !in animatic.storyboard.indices) return false
        if (isEditingNotes) commitEditingNotesIfDirty()
        val host = jumpDialogHost
        curtain = StageCurtain.None
        jumpDialogHost = null
        advanceJob?.cancel()
        advanceJob = (stageScope ?: scope).launch {
            animatic.jumpTo(targetIdx)
            advanceJob = null
        }
        if (host == JumpDialogHost.Story) {
            onRestoreStageFocus()
        }
        return true
    }

    fun toggleCurtain(target: StageCurtain) {
        curtain = if (curtain == target) StageCurtain.None else target
    }

    fun clearCurtain() {
        curtain = StageCurtain.None
    }

    fun openJumpDialog(host: JumpDialogHost = JumpDialogHost.Story) {
        jumpDialogHost = host
    }

    fun closeJumpDialog() {
        val host = jumpDialogHost
        jumpDialogHost = null
        if (host == JumpDialogHost.Story) {
            onRestoreStageFocus()
        }
    }

    fun increaseNotesFontSize() {
        val next = (notesFontSizeSp + NOTES_FONT_STEP_SP).coerceIn(MIN_NOTES_FONT_SP, MAX_NOTES_FONT_SP)
        if (next != notesFontSizeSp) {
            notesFontSizeSp = next
            onNotesFontSizeChanged?.invoke(next)
        }
    }

    fun decreaseNotesFontSize() {
        val next = (notesFontSizeSp - NOTES_FONT_STEP_SP).coerceIn(MIN_NOTES_FONT_SP, MAX_NOTES_FONT_SP)
        if (next != notesFontSizeSp) {
            notesFontSizeSp = next
            onNotesFontSizeChanged?.invoke(next)
        }
    }

    companion object {
        const val DEFAULT_NOTES_FONT_SP = 20f
        const val MIN_NOTES_FONT_SP = 14f
        const val MAX_NOTES_FONT_SP = 36f
        const val NOTES_FONT_STEP_SP = 2f

        private val WALL_CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        /** The title as the Overview shows it too ([displaySlideTitle]), or `Slide N` when there is none. */
        fun humanizePresenterSlideTitle(rawTitle: String, sceneIndex: Int): String =
            displaySlideTitle(rawTitle, sceneIndex) ?: "Slide ${sceneIndex + 1}"
    }
}

private fun String.normalizedNote(): String? = trimEnd().takeIf { it.isNotBlank() }
