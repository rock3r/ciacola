package dev.bnorm.storyboard.easel

import androidx.compose.animation.*
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.createChildTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import dev.bnorm.storyboard.*
import dev.bnorm.storyboard.easel.internal.FixedSize
import kotlinx.collections.immutable.ImmutableList

@Composable
fun Easel(
    animatic: Animatic,
    mode: SceneMode = SceneMode.Story,
    modifier: Modifier = Modifier,
    sceneZIndex: ((Storyboard.Index) -> Float)? = animatic.storyboard.sceneZIndex,
) {
    // Only the presenting (Story) Easel owns the animatic's frame clock and freeze capture; preview
    // Easels on the same animatic (e.g. an assistant's "current frame") must not take them over or
    // clear them when they go away.
    val ownsHooks = mode == SceneMode.Story
    // Navigation must count frames on *this* window's clock (see Animatic.renderFrameClock).
    val renderScope = rememberCoroutineScope()
    if (ownsHooks) {
        DisposableEffect(animatic, renderScope) {
            val clock = renderScope.coroutineContext[MonotonicFrameClock]
            animatic.renderFrameClock = clock
            onDispose { if (animatic.renderFrameClock === clock) animatic.renderFrameClock = null }
        }
    }
    // While the animatic settles a segment (see Animatic.scrubSettling), keep presenting a snapshot
    // of the last frame so the play-time-0 settle frames never reach the screen. The recorded layer
    // itself cannot be kept: it still references its children's live layers, which the settle frames
    // re-record. The snapshot is a self-contained copy instead (see snapshotPresentedFrame).
    val presentedFrame = rememberGraphicsLayer()
    val recording = remember { PresentedFrameRecording() }
    var frozenFrame by remember { mutableStateOf<PresentedFrameSnapshot?>(null) }
    // Snapshots hold native memory: release each one on this thread as soon as it is replaced.
    fun replaceFrozenFrame(snapshot: PresentedFrameSnapshot?) {
        val previous = frozenFrame
        frozenFrame = snapshot
        if (previous != null && previous !== snapshot) previous.release()
    }
    DisposableEffect(Unit) { onDispose { replaceFrozenFrame(null) } }
    if (ownsHooks) {
        DisposableEffect(animatic, presentedFrame) {
            val capture: suspend () -> Boolean = capture@{
                // The presented-frame layer only references its children's render nodes, and those are
                // freed as soon as their composables leave (a scrub step, or a scene that finished
                // leaving). Rasterizing the layer later, from a coroutine, can therefore draw freed
                // native nodes (seen as SIGBUS/SIGSEGV in Skia, e.g. after the window stopped drawing
                // because macOS switched Spaces). So the snapshot is taken inside the next draw pass,
                // right after the layer is recorded, while every child is alive. If no live frame is
                // drawn soon (the window is hidden), no snapshot is taken. As before, a freeze that
                // starts before the last unfrozen frame reached the screen takes no snapshot either.
                if (!animatic.livePresentedSinceUnfreeze) {
                    replaceFrozenFrame(null)
                    return@capture false
                }
                // The draw pass that serves the request completes it, so the freeze resumes right
                // after that frame instead of waiting for the next frame callback. An extra frame
                // here keeps the last live frame on screen longer than live playback shows it.
                val request = CompletableDeferred<PresentedFrameSnapshot?>()
                recording.request = request
                recording.requestSignal++
                val snapshot = try {
                    coroutineScope {
                        val timeout = launch {
                            repeat(FREEZE_CAPTURE_MAX_FRAMES) { withFrameNanos { } }
                            request.complete(null)
                        }
                        request.await().also { timeout.cancel() }
                    }
                } finally {
                    if (recording.request === request) recording.request = null
                }
                replaceFrozenFrame(snapshot)
                snapshot != null
            }
            animatic.freezeCapture = capture
            onDispose { if (animatic.freezeCapture === capture) animatic.freezeCapture = null }
        }
    }
    val settling = animatic.scrubSettling
    LaunchedEffect(settling) {
        if (!settling) replaceFrozenFrame(null)
    }
    Box(
        modifier = modifier.drawWithContent {
            if (!ownsHooks) {
                drawContent()
                return@drawWithContent
            }
            val frozen = frozenFrame
            if (animatic.scrubSettling) {
                // Never draw presentedFrame here: it is not re-recorded while settling, so it may
                // reference a subtree that has been disposed since.
                if (frozen != null) {
                    with(frozen) { drawSnapshot() }
                } else {
                    drawContent()
                }
            } else {
                // Read so a pending capture request invalidates this draw.
                @Suppress("UNUSED_EXPRESSION") recording.requestSignal
                presentedFrame.record { this@drawWithContent.drawContent() }
                recording.request?.let { request ->
                    recording.request = null
                    request.complete(runCatching { snapshotPresentedFrame(presentedFrame) }.getOrNull())
                }
                animatic.onLiveFramePresented()
                drawLayer(presentedFrame)
            }
        },
        propagateMinConstraints = true,
    ) {
        // Keyed on the scrub epoch: every scrub step recomposes the scene subtree from scratch so
        // transition state can never leak along the scrub path (see Animatic.scrubEpoch).
        key(animatic.scrubEpoch) {
            Easel(
                storyboard = animatic.storyboard,
                transition = animatic.transition,
                mode = mode,
                sceneZIndex = sceneZIndex,
            )
        }
    }
}

/** How many frames a freeze waits for a live draw pass to snapshot the presented frame. */
private const val FREEZE_CAPTURE_MAX_FRAMES = 2

/**
 * A pending request to snapshot the presented frame during the next live draw pass. [requestSignal]
 * is state so that setting a request invalidates the draw.
 */
private class PresentedFrameRecording {
    /** Completed by the draw pass that serves it, with the snapshot (or `null` on failure). */
    var request: CompletableDeferred<PresentedFrameSnapshot?>? = null
    var requestSignal by mutableIntStateOf(0)
}

/**
 * A copy of the presented frame that stays valid after the render nodes it was taken from are
 * freed. Draw it only on the thread that renders the stage, and [release] it there once it is no
 * longer drawn.
 */
internal interface PresentedFrameSnapshot {
    fun DrawScope.drawSnapshot()

    fun release()
}

/**
 * Copies [layer], as drawn into this scope, into a [PresentedFrameSnapshot]. Call only right after
 * recording the layer, while its children are alive.
 */
internal expect fun DrawScope.snapshotPresentedFrame(layer: GraphicsLayer): PresentedFrameSnapshot?

/**
 * Deterministic, seek-safe replacement for `Transition.AnimatedContent`.
 *
 * Mounts only `setOf(currentState, targetState)` in deterministic order and wraps each state in
 * `Transition.AnimatedVisibility` so random-access scrubbing (`SeekableTransitionState.seekTo`)
 * never suffers from `AnimatedContent`'s internal `currentlyVisible` queue drift.
 *
 * When [zIndexOf] is `null` (default), active siblings stack in travel order (`[from, to]`),
 * preserving legacy incoming-over-outgoing behavior. When [zIndexOf] is supplied, each sibling
 * container receives `Modifier.zIndex(zIndexOf(state))` for deterministic canonical stacking
 * independent of travel direction.
 */
@Composable
fun <S> Transition<S>.DeterministicStateHost(
    modifier: Modifier = Modifier,
    enter: (S, S) -> EnterTransition = { _, _ -> fadeIn() },
    exit: (S, S) -> ExitTransition = { _, _ -> fadeOut() },
    contentKey: (S) -> Any? = { it },
    zIndexOf: ((S) -> Float)? = null,
    content: @Composable AnimatedVisibilityScope.(S) -> Unit,
) {
    val (from, to) = stableSegment()
    val activeStates = remember(from, to) {
        if (contentKey(from) == contentKey(to)) {
            listOf(to)
        } else {
            listOf(from, to)
        }
    }
    Box(modifier = modifier) {
        for (state in activeStates) {
            key(contentKey(state)) {
                val siblingModifier = if (zIndexOf != null) {
                    Modifier.zIndex(zIndexOf(state))
                } else {
                    Modifier
                }
                AnimatedVisibility(
                    visible = { contentKey(it) == contentKey(state) },
                    modifier = siblingModifier,
                    enter = enter(from, to),
                    exit = exit(from, to),
                ) {
                    content(state)
                }
            }
        }
    }
}

@Composable
fun Easel(
    storyboard: Storyboard,
    transition: Transition<out Animatic.State<*>>,
    mode: SceneMode = SceneMode.Story,
    modifier: Modifier = Modifier,
    sceneZIndex: ((Storyboard.Index) -> Float)? = storyboard.sceneZIndex,
) {
    val holder = rememberSaveableStateHolder()
    val zIndexOf: ((Animatic.State<*>) -> Float)? = remember(sceneZIndex) {
        sceneZIndex?.let { zIndexFor -> { state: Animatic.State<*> -> zIndexFor(state.index) } }
    }
    CompositionLocalProvider(LocalStoryboardTransition provides transition) {
        SceneWrapper(storyboard, mode, modifier) {
            SharedTransitionLayout {
                transition.DeterministicStateHost(
                    modifier = Modifier.fillMaxSize(),
                    contentKey = { it.scene },
                    zIndexOf = zIndexOf,
                    enter = { fromState, toState ->
                        val direction = if (toState.scene >= fromState.scene) {
                            AdvanceDirection.Forward
                        } else {
                            AdvanceDirection.Backward
                        }
                        toState.scene.enterTransition(direction)
                    },
                    exit = { fromState, toState ->
                        val direction = if (toState.scene >= fromState.scene) {
                            AdvanceDirection.Forward
                        } else {
                            AdvanceDirection.Backward
                        }
                        fromState.scene.exitTransition(direction)
                    },
                ) { state ->
                    val scene = state.scene
                    holder.SaveableStateProvider(scene) {
                        SceneContent(scene, transition)
                    }
                }
            }
        }
    }
}

private class StorySceneScope<T>(
    override val frames: ImmutableList<T>,
    override val transition: Transition<out Frame<T>>,
) : SceneScope<T>

@Composable
context(_: AnimatedVisibilityScope, _: SharedTransitionScope)
fun <T> SceneContent(
    scene: Scene<T>,
    sceneFrame: Transition<out Animatic.State<*>>,
) {
    val frame = sceneFrame.createChildTransition(label = "Frame") {
        @Suppress("UNCHECKED_CAST")
        when {
            scene > it.scene -> Frame.Start
            scene < it.scene -> Frame.End
            else -> it.frame as Frame<T>
        }
    }

    val scope = remember(scene, frame) {
        StorySceneScope(
            frames = scene.frames,
            transition = frame,
        )
    }

    scope.Render(scene.content)
}

@Composable
internal fun SceneWrapper(
    format: SceneFormat,
    decorator: ContentDecorator,
    sceneMode: SceneMode,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalSceneMode provides sceneMode,
        LocalDensity provides format.density,
    ) {
        FixedSize(size = format.size, modifier = modifier) {
            decorator.decorate {
                content()
            }
        }
    }
}

@Composable
internal fun SceneWrapper(
    storyboard: Storyboard,
    sceneMode: SceneMode,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalStoryboard provides storyboard,
        LocalSceneMode provides sceneMode,
        LocalDensity provides storyboard.format.density
    ) {
        FixedSize(size = storyboard.format.size, modifier = modifier) {
            storyboard.decorator.decorate {
                content()
            }
        }
    }
}
