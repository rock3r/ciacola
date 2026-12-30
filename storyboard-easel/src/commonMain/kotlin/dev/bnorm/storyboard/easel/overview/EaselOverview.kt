package dev.bnorm.storyboard.easel.overview

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalStagePasteboardColor
import dev.bnorm.storyboard.easel.LocalStageViewportHairline
import dev.bnorm.storyboard.easel.LocalStageViewportHairlineColor
import dev.bnorm.storyboard.easel.clampStoryboardIndex
import dev.bnorm.storyboard.easel.onStoryNavigation
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Optional provider of human-readable slide titles for [EaselOverview] cards and `⌘K` Quick Jump. */
val LocalOverviewSlideTitleProvider = compositionLocalOf<((Int) -> String?)?> { null }

/** Searchable text of one slide for `⌘K` Quick Jump: the text shown on the slide and its speaker notes. */
@Immutable
data class OverviewSlideSearchText(val body: String, val notes: String = "")

/** Optional provider of [OverviewSlideSearchText] per slide, so Quick Jump also matches slide text and notes. */
val LocalOverviewSlideSearchTextProvider = compositionLocalOf<((Int) -> OverviewSlideSearchText?)?> { null }

/**
 * What a replacement Quick Jump field gets from the overview. The field shows [query], reports edits
 * through [onQueryChange], calls [onSubmit] on Enter, and applies [focusRequester] so the overview can
 * focus it when Quick Jump opens. Tag the editable node `easel-overview-quick-jump-input` for tests.
 */
@Stable
class OverviewQuickJumpField(
    val query: String,
    val onQueryChange: (String) -> Unit,
    val onSubmit: () -> Unit,
    val focusRequester: FocusRequester,
)

/**
 * Optional replacement for the Quick Jump text field, so an app can use its own design system's
 * search field. The overview keeps the match count and close button next to it.
 */
val LocalOverviewQuickJumpField = compositionLocalOf<(@Composable (OverviewQuickJumpField) -> Unit)?> { null }

/**
 * What a replacement `Strip | Grid` control gets from the overview. The control shows [isGridMode]
 * and calls [onSelectGridMode] when the user picks a layout. [onSelectGridMode] only changes the
 * layout: it never moves the focus, so a keyboard user keeps the control. After a pointer click, the
 * control calls [focusSlides] to give the keyboard to the slides, as the default control does. Tag the
 * two options `easel-overview-strip-toggle` and `easel-overview-grid-toggle` for tests.
 */
@Stable
class OverviewLayoutToggle(
    val isGridMode: Boolean,
    val onSelectGridMode: (Boolean) -> Unit,
    val focusSlides: () -> Unit,
)

/**
 * Optional replacement for the overview's `Strip | Grid` control, so an app can use its own design
 * system's segmented control.
 */
val LocalOverviewLayoutToggle = compositionLocalOf<(@Composable (OverviewLayoutToggle) -> Unit)?> { null }

/**
 * Optional wrapper around each Overview grid card, given the card's scene index: a host uses it to
 * give the card a right-click menu.
 */
val LocalOverviewCardDecorator = compositionLocalOf<(@Composable (sceneIndex: Int, content: @Composable () -> Unit) -> Unit)?> { null }

/**
 * Optional handler that lets the author drag a grid card onto another one to move that slide there,
 * called with the dragged and the target scene index. Dragging is off while Quick Jump filters the grid.
 */
val LocalOverviewCardReorder = compositionLocalOf<((fromSceneIndex: Int, toSceneIndex: Int) -> Unit)?> { null }

/**
 * Optional key bindings for the slide that the overview's keyboard selection is on. The function gets a
 * reader of that slide's scene index, which is `null` while the keyboard is in Quick Jump, and returns the modifier
 * that binds the keys. They work while the slides have the focus.
 */
val LocalOverviewKeyBindings = compositionLocalOf<((currentSceneIndex: () -> Int?) -> Modifier)?> { null }

/** Optional provider of a short per-slide badge (e.g. "Return to Agenda") shown on Overview cards. */
val LocalOverviewSlideBadgeProvider = compositionLocalOf<((Int) -> String?)?> { null }

/**
 * Optional provider of a key per scene index, unique in the deck and the same when the slide moves
 * (e.g. its id). The grid then moves a slide's card with it instead of drawing the slide again.
 */
val LocalOverviewSlideKeyProvider = compositionLocalOf<((Int) -> Any?)?> { null }

/**
 * Optional provider mapping `(sceneIndex, currentFrameIndex)` to the frame index rendered as a
 * slide's representative Grid Overview thumbnail (defaults to `currentFrameIndex`).
 */
val LocalOverviewThumbnailFrameProvider = compositionLocalOf<((sceneIndex: Int, currentFrameIndex: Int) -> Int)?> { null }

/** Whether [EaselOverview] shows the grid; hoist it to toggle the overview from outside (e.g. a menu). */
@Stable
class OverviewVisibility(initiallyVisible: Boolean = false) {
    private var isShown: Boolean by mutableStateOf(initiallyVisible)

    var isVisible: Boolean
        get() = isShown
        set(value) {
            isShown = value
            if (!value) selection.clear()
        }

    /** The slides selected together, when the host lets the user select several. It ends when the overview closes. */
    val selection: OverviewSelection = OverviewSelection()

    /**
     * Whether an Esc that reaches the story opens the overview (on key-down). A host that binds Esc
     * itself, for example through a keymap, sets this to `false` and calls [open] from its binding.
     */
    var opensOnEscape: Boolean = true

    /**
     * Whether the open overview opens its quick jump field on ⌘K / Ctrl+K. A host that binds that key
     * itself, for example through a keymap, sets this to `false` and calls [openQuickJump] from its binding.
     */
    var opensQuickJumpOnKey: Boolean = true

    /** Whether the overview's quick jump field is open (it keeps Esc for itself while it is). */
    var isQuickJumpOpen: Boolean by mutableStateOf(false)
        internal set

    /**
     * Set by an Esc key-down the overview handled itself (opening or closing it, or closing its quick
     * jump field) until that key's release: the press's auto-repeats must not act again. A host that
     * binds Esc leaves the press to the overview while this is set.
     */
    var escapePressHeld: Boolean by mutableStateOf(false)
        internal set

    /**
     * Whether the user picked the grid (`true`) or the strip in the deck with this title, or `null`
     * before a pick. It is kept here because the overview forgets its own state when it closes.
     */
    internal var pickedGridMode: Pair<String?, Boolean>? by mutableStateOf(null)

    /** The drag that moves a card of the grid to another place. */
    internal val cardDrag = OverviewCardDrag()

    /**
     * Cancels the drag of a grid card, whose release then moves nothing. Returns whether there was one.
     * A host that binds Esc calls this first, and closes the overview only when it returns `false`.
     */
    fun cancelCardDrag(): Boolean {
        if (cardDrag.from == null) return false
        cardDrag.reset()
        return true
    }

    /** Set by the overview while it is on screen. */
    internal var quickJumpOpener: (() -> Unit)? = null

    /** Opens the quick jump field of the open overview and moves the keyboard to it. */
    fun openQuickJump() {
        quickJumpOpener?.invoke()
    }

    /** Opens the overview on the current slide. */
    fun open() {
        isVisible = true
    }

    /** Closes the overview without moving. */
    fun close() {
        isVisible = false
    }

    fun toggle() {
        isVisible = !isVisible
    }
}

/**
 * The beat the overview opens on: the one a running advance is heading for, because opening the overview
 * ends that advance and the press must not be lost. A story that a scrub moved stays on its beat.
 */
private fun Animatic.overviewOpeningIndex(): Storyboard.Index = if (lastMoveWasAdvance) targetIndex else currentIndex

@Composable
fun rememberOverviewVisibility(initiallyVisible: Boolean = false): OverviewVisibility =
    remember { OverviewVisibility(initiallyVisible) }

@Composable
fun EaselOverview(
    animatic: Animatic,
    modifier: Modifier = Modifier,
    visibility: OverviewVisibility = rememberOverviewVisibility(),
    slideTitle: ((Int) -> String?)? = null,
    previewStoryboard: Storyboard? = null,
    thumbnailFrameIndex: ((sceneIndex: Int, currentFrameIndex: Int) -> Int)? = null,
    content: @Composable () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }

    val holder = rememberSaveableStateHolder()

    val effectiveSlideTitle = slideTitle ?: LocalOverviewSlideTitleProvider.current
    val effectiveThumbnailFrameIndex = thumbnailFrameIndex ?: LocalOverviewThumbnailFrameProvider.current
    val storyMountKey = animatic.storyboard
    val storyboard = previewStoryboard ?: storyMountKey
    DisposableEffect(holder, storyMountKey) {
        onDispose {
            holder.removeState(storyMountKey)
        }
    }
    val overviewState = remember(storyboard) {
        OverviewState.of(storyboard).apply {
            if (storyboard.indices.isNotEmpty()) {
                jumpToIndex(clampStoryboardIndex(storyboard.indices, animatic.currentIndex))
            }
        }
    }
    var overviewVisible by visibility::isVisible

    // Track the animatic in the overview's selection: a timeline scrub or step (overview open or
    // closed) and opening the overview from any entry point (Esc, menu) highlight the current beat,
    // so Enter never jumps back to a stale selection. The overview's own selection changes move the
    // animatic to the same index, so this converges instead of looping.
    LaunchedEffect(animatic, overviewState, visibility) {
        var wasVisible = false
        snapshotFlow { animatic.currentIndex to visibility.isVisible }.collect { (index, isVisible) ->
            val selected = if (isVisible && !wasVisible) animatic.overviewOpeningIndex() else index
            wasVisible = isVisible
            if (storyboard.indices.isNotEmpty()) {
                overviewState.jumpToIndex(clampStoryboardIndex(storyboard.indices, selected))
            }
        }
    }
    // The open overview moves the story to its selection at once, which can be before the effect above
    // runs, so the selection is set in the same composition that opens it.
    remember(overviewState, overviewVisible) {
        if (overviewVisible && storyboard.indices.isNotEmpty()) {
            Snapshot.withoutReadObservation {
                overviewState.jumpToIndex(clampStoryboardIndex(storyboard.indices, animatic.overviewOpeningIndex()))
            }
        }
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.key != Key.Escape) return false
        if (event.type == KeyEventType.KeyUp) {
            visibility.escapePressHeld = false
            return false
        }
        if (visibility.opensOnEscape && event.type == KeyEventType.KeyDown) {
            // A held Esc that just closed the overview must not reopen it.
            if (visibility.escapePressHeld) return true
            visibility.escapePressHeld = true
            overviewState.jumpToIndex(clampStoryboardIndex(storyboard.indices, animatic.overviewOpeningIndex()))
            visibility.open()
            return true
        }
        return false
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(LocalEaselColors.current.background)
    ) {
        SharedTransitionLayout {
            AnimatedContent(
                targetState = overviewVisible,
                transitionSpec = {
                    if (targetState) {
                        fadeIn(tween(durationMillis = 180, delayMillis = 90)) togetherWith
                            fadeOut(tween(durationMillis = 90))
                    } else {
                        // Exiting overview: fade the overview layer completely to alpha 0 before
                        // revealing the story layer so thumbnails never ghost behind the active slide.
                        fadeIn(tween(durationMillis = 150, delayMillis = 100)) togetherWith
                            fadeOut(tween(durationMillis = 90))
                    }
                },
            ) { isOverview ->
                if (isOverview) {
                    val isVisible = transition.currentState == EnterExitState.Visible &&
                            transition.currentState == transition.targetState
                    CompositionLocalProvider(LocalOverviewOpen provides true) {
                        EaselOverviewInternal(
                            animatic = animatic,
                            overviewState = overviewState,
                            isVisible = isVisible,
                            useSharedElement = overviewVisible,
                            slideTitle = effectiveSlideTitle,
                            thumbnailStoryboard = storyboard,
                            thumbnailFrameIndex = effectiveThumbnailFrameIndex,
                            onExitOverview = {
                                job?.cancel()
                                job = coroutineScope.launch {
                                    animatic.jumpTo(it)
                                    job = null
                                    overviewVisible = false
                                }
                            },
                            onDismiss = { overviewVisible = false },
                            visibility = visibility,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    holder.SaveableStateProvider(storyMountKey) {
                        var containerSize by remember { mutableStateOf(IntSize.Zero) }
                        var viewportSize by remember { mutableStateOf(IntSize.Zero) }
                        val isLetterboxedOrPillarboxed = containerSize.width > 0 &&
                            containerSize.height > 0 &&
                            viewportSize.width > 0 &&
                            viewportSize.height > 0 &&
                            (abs(containerSize.width - viewportSize.width) > 1 ||
                                abs(containerSize.height - viewportSize.height) > 1)
                        val showViewportHairline = LocalStageViewportHairline.current &&
                            (!LocalPresentingFullscreen.current || isLetterboxedOrPillarboxed)
                        val colors = LocalEaselColors.current
                        val pasteboard = LocalStagePasteboardColor.current
                        val hairlineColor = LocalStageViewportHairlineColor.current
                            ?: colors.onBackground.copy(alpha = if (colors.isLight) 0.16f else 0.18f)

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (pasteboard != null) Modifier.background(pasteboard) else Modifier)
                                .onSizeChanged { containerSize = it },
                        ) {
                            Box(
                                modifier = Modifier
                                    .sharedElement(
                                        rememberSharedContentState(OverviewCurrentItemKey),
                                        animatedVisibilityScope = this@AnimatedContent
                                    )
                                    .onSizeChanged { viewportSize = it }
                                    .drawWithContent {
                                        drawContent()
                                        if (showViewportHairline && size.width > 2f && size.height > 2f) {
                                            val strokePx = 1.dp.toPx()
                                            drawRect(
                                                color = hairlineColor,
                                                topLeft = Offset(strokePx / 2f, strokePx / 2f),
                                                size = Size(size.width - strokePx, size.height - strokePx),
                                                style = Stroke(width = strokePx),
                                            )
                                        }
                                    }
                                    .onStoryNavigation(animatic)
                                    .onKeyEvent { handleKeyEvent(it) }
                            ) {
                                content()
                            }
                        }
                    }
                }
            }
        }
    }
}
