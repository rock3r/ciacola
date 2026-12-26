package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StudioSessionState
import dev.sebastiano.ciacola.document.StudioSessionStore
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext

/** How long the slide and beat must stay still before Studio writes them to `session.json`. */
internal const val SESSION_POSITION_SAVE_DEBOUNCE_MS: Long = 250L

/** A deck's slide and build step, as `session.json` stores it. In Studio, [deckId] is the deck's [sessionKeyFor]. */
internal data class DeckSessionPosition(val deckId: String, val slideId: String, val beatIndex: Int)

/** The navigation that [DeckSessionNavigationController] reads and moves. [Animatic] in the app. */
internal interface DeckSessionNavigator {
    /** The current storyboard index. Snapshot state, so a change reaches [snapshotFlow]. */
    val currentIndex: Storyboard.Index

    /** `true` when [index] exists in the storyboard that is shown now. */
    fun canJumpTo(index: Storyboard.Index): Boolean

    suspend fun jumpTo(index: Storyboard.Index)
}

/**
 * Restores and saves the slide and build step of each deck in `session.json`.
 *
 * It is plain code with no composition. The app launch owns one instance for its whole life.
 * [run] first restores the saved position (only on the first deck of a launch), and then saves each
 * new position. It saves only when the deck, slide or build step changes, never on a document edit
 * that leaves them alone. It waits [saveDebounceMs] after the last change, so stepping quickly
 * through a deck writes the file once. A position that is still waiting is written by [flush], and
 * when [run] stops (a deck switch or a closed window).
 *
 * @param loadSession Reads `session.json`. Runs on [ioDispatcher].
 * @param savePosition Writes one position to `session.json`. Runs on [ioDispatcher], or on the
 *   calling thread from [flush] and when [run] stops.
 */
internal class DeckSessionNavigationController(
    private val loadSession: () -> StudioSessionState,
    private val savePosition: (DeckSessionPosition) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val saveDebounceMs: Long = SESSION_POSITION_SAVE_DEBOUNCE_MS,
) {
    constructor(store: StudioSessionStore) : this(
        loadSession = store::load,
        savePosition = { position -> runCatching { store.update { it.withPosition(position) } } },
    )

    private val pending = AtomicReference<DeckSessionPosition?>(null)

    /** Lets one write at a time run, so [flush] waits for a write that is still running. */
    private val writeLock = Any()

    /**
     * Restores [deckId]'s saved position when [restoreOnEnter] is `true`, then saves every new
     * position until the caller cancels it. [slides] is read again on each change, so an edit that
     * renames or moves the current slide saves the new id.
     */
    suspend fun run(
        deckId: String,
        restoreOnEnter: Boolean,
        slides: () -> List<SlideSpec>,
        navigator: DeckSessionNavigator,
    ) {
        if (restoreOnEnter) restore(deckId, slides(), navigator)
        persist(snapshotFlow { sessionPositionAt(deckId, slides(), navigator.currentIndex) })
    }

    /** Moves [navigator] to [deckId]'s saved position, if there is one that still exists. */
    suspend fun restore(deckId: String, slides: List<SlideSpec>, navigator: DeckSessionNavigator) {
        if (slides.isEmpty()) return
        val session = withContext(ioDispatcher) { loadSession() }
        val target = sessionRestoreTarget(session, deckId, slides) ?: return
        if (navigator.canJumpTo(target) && target != navigator.currentIndex) navigator.jumpTo(target)
    }

    /** Saves each distinct position in [positions] once it has stayed still for [saveDebounceMs]. */
    suspend fun persist(positions: Flow<DeckSessionPosition?>) {
        try {
            positions.filterNotNull().distinctUntilChanged().collectLatest { position ->
                pending.set(position)
                delay(saveDebounceMs)
                // A due write finishes even when a deck switch or a closed window cancels this.
                withContext(NonCancellable + ioDispatcher) { saveIfPending(position) }
            }
        } finally {
            withContext(NonCancellable) { flush() }
        }
    }

    /**
     * Writes the position that is still waiting, if any, on the calling thread. When a write is
     * already running, it waits for it, so the latest position is on disk when this returns.
     */
    fun flush() {
        synchronized(writeLock) {
            val position = pending.get() ?: return
            savePosition(position)
            pending.compareAndSet(position, null)
        }
    }

    /**
     * Writes [position] if it is still the one waiting. It stays in [pending] until the write ends, so
     * [flush] can always find it; a newer position that arrives meanwhile stays waiting.
     */
    private fun saveIfPending(position: DeckSessionPosition) {
        synchronized(writeLock) {
            if (pending.get() !== position) return
            savePosition(position)
            pending.compareAndSet(position, null)
        }
    }
}

/** The saved position as a storyboard index, or `null` when the deck has none or the slide is gone. */
internal fun sessionRestoreTarget(
    session: StudioSessionState,
    deckId: String,
    slides: List<SlideSpec>,
): Storyboard.Index? {
    val savedSlideId = session.lastSlideIdByDeck[deckId] ?: return null
    val savedBeat = session.lastBeatByDeck[deckId] ?: 0
    val nonSkipped = slides.filterNot { it.skipped }
    val sceneIdx = nonSkipped.indexOfFirst { it.id == savedSlideId }
    if (sceneIdx < 0) return null
    val maxBeat = nonSkipped[sceneIdx].beats.lastIndex.coerceAtLeast(0)
    return Storyboard.Index(sceneIndex = sceneIdx, frameIndex = savedBeat.coerceIn(0, maxBeat))
}

/** The position to save for [index], or `null` when it is not on a shown slide. */
internal fun sessionPositionAt(deckId: String, slides: List<SlideSpec>, index: Storyboard.Index): DeckSessionPosition? {
    val slideId = slides.filterNot { it.skipped }.getOrNull(index.sceneIndex)?.id ?: return null
    return DeckSessionPosition(deckId = deckId, slideId = slideId, beatIndex = index.frameIndex.coerceAtLeast(0))
}

private fun StudioSessionState.withPosition(position: DeckSessionPosition): StudioSessionState = copy(
    lastSlideIdByDeck = lastSlideIdByDeck + (position.deckId to position.slideId),
    lastBeatByDeck = lastBeatByDeck + (position.deckId to position.beatIndex),
)

private class AnimaticSessionNavigator(private val animatic: Animatic) : DeckSessionNavigator {
    override val currentIndex: Storyboard.Index get() = animatic.currentIndex

    override fun canJumpTo(index: Storyboard.Index): Boolean = index in animatic.storyboard.indices

    override suspend fun jumpTo(index: Storyboard.Index) {
        animatic.jumpTo(index)
    }
}

/**
 * Runs [controller] for [animatic] while this composition shows [deckId]. Restores the saved slide
 * and build step once, and only when [restoreOnEnter] is `true` (the first deck of a launch); a deck
 * switch lands on the first slide. All the logic is in [DeckSessionNavigationController]. In Studio,
 * [deckId] is the deck's [sessionKeyFor], so two files with the same id keep their own position.
 */
@Composable
internal fun DeckSessionNavigationEffect(
    controller: DeckSessionNavigationController,
    animatic: Animatic,
    document: DeckDocument,
    deckId: String,
    restoreOnEnter: Boolean,
) {
    val hasSlides = document.slides.isNotEmpty()
    val latestDocument by rememberUpdatedState(document)
    // An edit to the slides makes a new animatic, which starts where the last one was. Restoring again
    // would pull it back to the last saved step, for example out of a transition that was playing.
    val restored = remember(controller, deckId) { booleanArrayOf(false) }
    LaunchedEffect(controller, animatic, deckId, restoreOnEnter, hasSlides) {
        if (!hasSlides) return@LaunchedEffect
        val navigator = AnimaticSessionNavigator(animatic)
        if (restoreOnEnter && !restored[0]) {
            controller.restore(deckId, latestDocument.slides, navigator)
            restored[0] = true
        }
        controller.run(
            deckId = deckId,
            restoreOnEnter = false,
            slides = { latestDocument.slides },
            navigator = navigator,
        )
    }
}
