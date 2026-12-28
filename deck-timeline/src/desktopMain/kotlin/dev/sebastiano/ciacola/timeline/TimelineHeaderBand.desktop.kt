package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.logging.StartupTrace
import dev.sebastiano.ciacola.core.logging.StartupTrace.markFirstDraw
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import dev.sebastiano.ciacola.document.DeckDisplayNames
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.review.LocalReviewAgentRequester
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalWindowInfo
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.MeasuredMaxWidth
import dev.sebastiano.ciacola.ui.StudioChangeCueDriver
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import dev.sebastiano.ciacola.ui.measureMaxWidth
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.studioChangeCueAccent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.painter.rememberResourcePainterProvider

internal val HEADER_BAND_HEIGHT = 22.dp
private val SCRUBBER_HEIGHT = 5.dp
private val BEAT_TICK_HIT_WIDTH = 10.dp
/** The Add Beat button: the same size as the Add Transition squircle beside it. */
internal val ADD_BEAT_SIZE = 18.dp
internal val TRANSITION_MIN_HIT_WIDTH = 12.dp
internal val TRANSITION_PILL_GAP = 2.dp
private val TRANSITION_ADD_SQUIRCLE_SIZE = 18.dp

/** The stock Add icon inside a popped add-transition squircle: 12 dp, so the cross keeps a margin inside the 18 dp squircle. */
private val TRANSITION_ADD_ICON_SIZE = 12.dp

/** Where the cross of Jewel's Add icon sits across its box: 7.5 of 16 units. */
private const val ADD_ICON_CROSS_FRACTION = 7.5f / 16f
private val TRANSITION_SEAM_HALF_SQUEEZE = 10.dp

/**
 * One crisp 22dp time-aligned header band drawn in the same time coordinates as the tracks:
 * slides as labelled segments, beats as clickable ticks (right-click → `Add Beat After` / `Delete Beat`),
 * transitions as hatched joins, a `+` at the end of the active slide segment, and — when zoomed
 * in — a draggable viewport scrubber so the author always sees where they are in the deck.
 *
 * Replaces both the old scrolling beat pill strip and the unlabelled minimap stripe.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun TimelineHeaderBand(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    modifier: Modifier = Modifier,
    handleScrollEvents: Boolean = false,
    showPlayheadCap: Boolean = false,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineHeaderBand)
    // The current plan's entries. Composition never reads them: layout, draw and event handlers do,
    // through `live()`, so a re-plan that only moves steps (each move of a bar drag) does not
    // recompose the band.
    val bandTimes = remember(controller) {
        // The slides' names. Each move of a bar drag edits the document, but the names stay equal, so
        // the entries below are built once per re-plan, when the plan changes.
        val names = derivedStateOf(structuralEqualityPolicy()) {
            controller.store.document.slides.filter { !it.skipped }.map { it.id to DeckDisplayNames.slideName(it, controller.specimens) }
        }
        HeaderBandTimes {
            val activeNames = names.value
            HeaderBandEntries(
                buildHeaderBandEntries(controller.snapshot) { slideId, sceneIdx ->
                    val byId = activeNames.indexOfFirst { it.first == slideId }
                    activeNames.getOrNull(if (byId >= 0) byId else sceneIdx)?.second
                },
            )
        }
    }
    fun live(): HeaderBandEntries = bandTimes.live()
    // What composition reads: the same entries without their times. Every time comes from `live()`.
    val bandEntries by bandTimes.shape
    val entries = bandEntries.all
    val slides = bandEntries.slides
    val beats = bandEntries.beats
    val transitions = bandEntries.transitions

    val colors = JewelTheme.globalColors
    val accent = studioAccentColor()
    val isDark = JewelTheme.isDark
    val transitionAccent = timelineTransitionAccent(isDark)
    // The window's motion values: every one of them is snap() with Reduce motion on (#507).
    val motion = LocalStudioMotion.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val textCache = remember(textMeasurer) { TimelineTextLayoutCache(maxEntries = 512) }
    val scope = rememberCoroutineScope()
    val viewport = controller.viewport
    val latestOnActiveDragCursorChange by rememberUpdatedState(onActiveDragCursorChange)
    val scrubCursor = StudioPointerIcons.HorizontalResize
    val activeScene = controller.currentPresentedSceneIndex
    val selection = controller.selection
    // Derived, so a zoom recomposes the band only when the scrubber comes or goes (#226).
    val showScrubber by remember(viewport, surface, slides) {
        derivedStateOf {
            slides.size > 1 && viewport.contentWidthDp > viewport.viewportWidthDp(surface) * 1.05f && viewport.viewportWidthDp(surface) > 0f
        }
    }
    val segmentsHeight = if (showScrubber) HEADER_BAND_HEIGHT - SCRUBBER_HEIGHT else HEADER_BAND_HEIGHT

    val selectedBeat = selection as? DocumentTimelineSelection.BeatHeader
    val selectedTrans = selection as? DocumentTimelineSelection.TransitionHeader
    var hoveredTransitionKey by remember { mutableStateOf<String?>(null) }

    // One Tab stop for the whole band: Left and Right move through its build steps, transitions and
    // `+`, and Enter or Space does what a click does (see TimelineHeaderBandFocus).
    val addSlideScene = activeScene.takeIf {
        selectedTrans == null && !controller.store.isReadOnly && controller.activeSubCompLoopId == null
    }
    val focusItems = remember(entries, addSlideScene) { headerFocusItems(entries, addSlideScene) }
    val roving = rememberRovingFocusState()
    val focusRing = rememberAccessibleFocusRingColor()
    var addMenuOpen by remember { mutableStateOf(false) }
    // Whether the `+` fits this frame: it is skipped by the arrows while it is not drawn.
    val addButtonPlaced = remember { booleanArrayOf(false) }
    // Keep the highlight on the same item when items come and go under it: activating a transition
    // hides the `+`, and steps, transitions or whole slides can be added or deleted while it is focused.
    val focusKeys = remember(focusItems) { focusItems.map { it.key } }
    // Composition only reads where the highlight lands; the band's focus group moves it once the frame
    // is applied, so this scope never writes the state it reads (#228).
    val rovingIndex = roving.reconciled(focusKeys)
    RevealRovingHeaderItem(controller, roving, focusItems, surface, rovingIndex, bandTimes)
    val focusedItem = if (roving.hasFocus) focusItems.getOrNull(rovingIndex) else null
    fun focusIndexOf(key: String): Int = focusItems.indexOfFirst { it.key == key }

    // A keyboard-focused empty seam pops its `+` as hovering does.
    val hoverOrFocusKey = hoveredTransitionKey ?: (focusedItem as? HeaderFocusItem.Transition)?.key
    val hoveredEntry = hoverOrFocusKey?.let { key -> transitions.firstOrNull { it.key == key } }
    val hoveredEmptyKey = hoveredEntry?.takeIf { !it.hasActiveTransition() }?.key
    val hoveredExistingKey = hoveredEntry?.takeIf { it.hasActiveTransition() }?.key
    val selectedEmptyKey = selectedTrans?.let { sel ->
        transitions.firstOrNull {
            it.info.fromSlideId == sel.fromSlideId && it.info.toSlideId == sel.toSlideId && !it.hasActiveTransition()
        }?.key
    }

    // The seam that each spring animates back from keeps its key after the pointer or selection
    // leaves it. The keys are kept after each frame is applied, never written during composition (#228).
    val lastKeys = remember { LastSeamKeys() }
    val lastHoveredEmptyKey = hoveredEmptyKey ?: lastKeys.hoveredEmpty
    val lastSelectedEmptyKey = selectedEmptyKey ?: lastKeys.selectedEmpty
    val lastHoveredExistingKey = hoveredExistingKey ?: lastKeys.hoveredExisting
    SideEffect {
        lastKeys.hoveredEmpty = lastHoveredEmptyKey
        lastKeys.selectedEmpty = lastSelectedEmptyKey
        lastKeys.hoveredExisting = lastHoveredExistingKey
    }

    // The empty seam's `+` grows under the pointer (Affordance); a transition's hover only fades (Quick).
    val expressiveSpec = motion.affordance
    val subtleHoverSpec = motion.quick
    val hoveredEmptySpring by animateFloatAsState(
        targetValue = if (hoveredEmptyKey != null) 1f else 0f,
        animationSpec = expressiveSpec,
        label = "EmptyTransitionHoverSpring",
    )
    val selectedEmptySpring by animateFloatAsState(
        targetValue = if (selectedEmptyKey != null) 1f else 0f,
        animationSpec = expressiveSpec,
        label = "EmptyTransitionSelectSpring",
    )
    val hoveredExistingSpring by animateFloatAsState(
        targetValue = if (hoveredExistingKey != null) 1f else 0f,
        animationSpec = subtleHoverSpec,
        label = "ExistingTransitionHoverSpring",
    )

    fun emptyPopProgress(key: String?): Float {
        if (key == null) return 0f
        val hoverVal = if (key == lastHoveredEmptyKey) hoveredEmptySpring else 0f
        val selVal = if (key == lastSelectedEmptyKey) selectedEmptySpring else 0f
        return maxOf(hoverVal, selVal).coerceAtLeast(0f)
    }

    fun existingHoverProgress(key: String): Float =
        if (key == lastHoveredExistingKey) hoveredExistingSpring.coerceIn(0f, 1f) else 0f

    // Which ticks and seams are composed, and where the Add Beat button fits, depend on the band's
    // width. It comes from the layout pass (#236) instead of a BoxWithConstraints subcomposition.
    val bandWidth = remember { MeasuredMaxWidth() }
    // Add Build Step, Undo and Redo re-plan the steps; a soft fill shows which ones changed (#514).
    StudioChangeCueDriver(controller.replanCue)
    val cueAccent = studioChangeCueAccent()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(HEADER_BAND_HEIGHT)
            .markFirstDraw(StartupTrace.TIMELINE_FIRST_FRAME)
            .background(colors.panelBackground)
            .clipToBounds()
            .timelineReplanCue(controller.replanCue, cueAccent, BEAT_TICK_HIT_WIDTH) { viewport.xForTime(it, surface) }
            .let { base ->
                if (handleScrollEvents) {
                    base.timelineScrollAndZoom(
                        controller = controller,
                        surface = surface,
                        densityKey = density.density,
                        canvasOriginXPx = { 0f },
                        headerAndRulerBottomPx = { Float.MAX_VALUE },
                        alwaysOnHeaderOrRuler = true,
                    )
                } else {
                    base
                }
            }
            .rovingFocusGroup(
                state = roving,
                count = focusItems.size,
                name = "Deck header band: ${slides.size} slides",
                startIndex = { headerFocusStartIndex(focusItems, controller.selection, controller.currentPresentedSceneIndex) },
                isItemEnabled = { index -> focusItems.getOrNull(index) !is HeaderFocusItem.AddToSlide || addButtonPlaced[0] },
                itemKeys = focusKeys,
                itemLabel = { focusItems.getOrNull(it)?.label.orEmpty() },
            ) { index, _ ->
                when (val item = focusItems.getOrNull(index)) {
                    is HeaderFocusItem.Beat -> controller.activateHeaderBeat(bandTimes.current(item.entry).info, surface)
                    is HeaderFocusItem.Transition -> controller.activateHeaderTransition(bandTimes.current(item.entry).info, surface)
                    is HeaderFocusItem.AddToSlide -> addMenuOpen = true
                    null -> Unit
                }
            }
            .testTag("ciacola-timeline-header-band")
            .measureMaxWidth(bandWidth),
    ) {
        // Before the first measure nothing is culled at the right edge: the band clips what it
        // does not show, so the first frame draws the same pixels.
        val widthPx = if (bandWidth.isMeasured) with(density) { bandWidth.px.toDp().toPx() } else Float.POSITIVE_INFINITY
        val segPx = with(density) { segmentsHeight.toPx() }
        val halfSqueezePx = with(density) { TRANSITION_SEAM_HALF_SQUEEZE.toPx() }
        val minHitPx = with(density) { TRANSITION_MIN_HIT_WIDTH.toPx() }
        val pillGapPx = with(density) { TRANSITION_PILL_GAP.toPx() }
        val addSquirclePx = with(density) { TRANSITION_ADD_SQUIRCLE_SIZE.toPx() }
        val segmentInk = colors.text.normal
        val mutedFill = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)
        val altFill = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.09f)
        val hasSelectedTransition = selectedTrans != null

        // `transition` with its current times.
        fun activeTransitionPillSpan(transition: HeaderBandEntry.Transition?): Pair<Float, Float>? {
            if (transition == null || !transition.hasActiveTransition()) return null
            val tx0 = viewport.xForTime(transition.startMs.toFloat(), surface)
            val tx1 = viewport.xForTime(transition.endMs.toFloat(), surface)
            val midX = (tx0 + tx1) / 2f
            val pillW = (tx1 - tx0).coerceAtLeast(minHitPx)
            return (midX - pillW / 2f) to (midX + pillW / 2f)
        }

        fun activePillHalfReservePx(transition: HeaderBandEntry.Transition?): Float {
            val (pillLeft, pillRight) = activeTransitionPillSpan(transition) ?: return 0f
            return (pillRight - pillLeft) / 2f + pillGapPx
        }

        /**
         * [slide]'s clip as drawn now. [slide] comes from the current plan's entries (`live()`). With
         * [atRest] the empty seams count as closed, so a title laid out in that span keeps its text while
         * a neighbour's `+` pops open (#515).
         */
        fun slideVisualSpan(
            slide: HeaderBandEntry.Slide,
            settledRightSeam: Boolean = false,
            atRest: Boolean = false,
        ): SlideHeaderVisualSpan {
            val now = live()
            val inTr = now.transitionsByToScene[slide.sceneIndex]
            val outTr = now.transitionsByFromScene[slide.sceneIndex]
            // Neighboring slide clips meet cleanly at each transition midpoint (Premiere Pro style),
            // then step back around active transition pills and popping empty seams so borders,
            // titles, and `+` buttons never overlap a straddling transition pill.
            val baseLeftMs = inTr?.let { (it.startMs + it.endMs) / 2f } ?: slide.startMs.toFloat()
            val baseRightMs = outTr?.let { (it.startMs + it.endMs) / 2f } ?: slide.endMs.toFloat()
            val baseLeftX = viewport.xForTime(baseLeftMs, surface)
            val baseRightX = viewport.xForTime(baseRightMs, surface).coerceAtLeast(baseLeftX + 2f)
            val leftActive = inTr?.hasActiveTransition() == true
            val rightActive = outTr?.hasActiveTransition() == true
            return computeSlideHeaderVisualSpan(
                baseLeftX = baseLeftX,
                baseRightX = baseRightX,
                leftSeamPop = if (leftActive || atRest) 0f else emptyPopProgress(inTr?.key),
                rightSeamPop = when {
                    rightActive || atRest -> 0f
                    // As if the empty seam had popped: the Add Beat button sits there whether or not
                    // the pointer is over the seam, so moving between the two never moves it.
                    settledRightSeam && outTr != null -> 1f
                    else -> emptyPopProgress(outTr?.key)
                },
                halfGapPx = halfSqueezePx,
                leftNeighborTitleBumpPx = 0f,
                leftFixedReservePx = activePillHalfReservePx(inTr),
                rightFixedReservePx = activePillHalfReservePx(outTr),
            )
        }

        // 1..3. Segments area: slide clips + beat ticks + transition joins.
        // Horizontal drag >= 3dp scrubs the playhead (enabling scrubbing in the collapsed bar too)
        // while shorter presses pass straight through to click-to-jump / context menus.
        val activeSlide = slides.firstOrNull { it.sceneIndex == activeScene }
        val activeBtnPx = with(density) { ADD_BEAT_SIZE.toPx() }
        val addButtonAllowed = activeSlide != null && !hasSelectedTransition && !controller.store.isReadOnly &&
            controller.activeSubCompLoopId == null
        // The `+` moves with the seam spring beside it. Its place is read in the layout and draw phases,
        // and composition reads only whether it fits, so the spring does not recompose the band (#226).
        val activeAddButtonLeft by rememberUpdatedState {
            if (activeSlide != null && addButtonAllowed) {
                val activeSpan = slideVisualSpan(bandTimes.current(activeSlide), settledRightSeam = true)
                addBeatButtonLeft(activeSpan.leftX, activeSpan.rightX, widthPx, activeBtnPx, minSlackPx = 8f * density.density)
            } else {
                null
            }
        }
        val addButtonShown by remember { derivedStateOf { activeAddButtonLeft() != null } }
        addButtonPlaced[0] = addButtonShown
        // A menu opened from the keyboard closes when its `+` goes away (another slide or a transition is selected).
        LaunchedEffect(addButtonShown) { if (!addButtonShown) addMenuOpen = false }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(segmentsHeight)
                .pointerInput(surface, controller, viewport) {
                    val dragSlopPx = 3.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) {
                            return@awaitEachGesture
                        }
                        var scrubbing = false
                        var latestPointerX = down.position.x
                        val panGate = EdgeAutoPanGate(
                            downX = down.position.x,
                            dragSlopPx = dragSlopPx,
                            hotZonePx = EDGE_AUTO_PAN_HOT_ZONE_DP.toPx(),
                            widthPx = size.width.toFloat(),
                        )
                        var edgePanJob: Job? = null
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                if (!change.pressed) {
                                    if (scrubbing) change.consume()
                                    break
                                }
                                latestPointerX = change.position.x
                                panGate.update(latestPointerX, size.width.toFloat())
                                if (!scrubbing) {
                                    val dx = abs(latestPointerX - down.position.x)
                                    val dy = abs(change.position.y - down.position.y)
                                    if (dy >= dragSlopPx && dy > dx) {
                                        break
                                    }
                                    if (dx >= dragSlopPx && dx >= dy) {
                                        scrubbing = true
                                        viewport.markSurfaceActive(surface)
                                        controller.isScrubbingRuler = true
                                        latestOnActiveDragCursorChange(scrubCursor)
                                    }
                                }
                                if (scrubbing) {
                                    change.consume()
                                    seekAtClampedPointerX(controller, surface, latestPointerX, size.width.toFloat())
                                    edgePanJob = updateEdgeAutoPanJob(
                                        existingJob = edgePanJob,
                                        scope = scope,
                                        controller = controller,
                                        surface = surface,
                                        density = density,
                                        pointerX = { latestPointerX },
                                        canvasWidthPx = { size.width.toFloat() },
                                        gate = panGate,
                                    )
                                }
                            }
                        } finally {
                            edgePanJob?.cancel()
                            if (scrubbing) {
                                latestOnActiveDragCursorChange(null)
                                controller.isScrubbingRuler = false
                            }
                        }
                    }
                },
        ) {
        // 1. Slide clips (meeting at transition midpoints) + Premiere-style straddling transitions + playhead.
        // Right-clicking a slide clip opens the host's slide menu for that slide.
        var slideMenuPointerX by remember { mutableFloatStateOf(0f) }
        val slideMenu = remember { ContextMenuState() }
        val slideMenuSlideId = rememberOpenMenuSlide(controller, slideMenu) {
            val ms = viewport.timeForX(slideMenuPointerX, surface).roundToInt()
            val liveSlides = live().slides
            (liveSlides.lastOrNull { ms >= it.startMs } ?: liveSlides.firstOrNull())?.slideId
        }
        CiacolaContextMenuArea(
            state = slideMenu,
            entries = { slideMenuSlideId?.let { TimelineSlideMenus.entriesFor(controller, it) }.orEmpty() },
        ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onPointerEvent(PointerEventType.Press, pass = PointerEventPass.Initial) { event ->
                    event.changes.firstOrNull()?.let { slideMenuPointerX = it.position.x }
                }
                // Keyed on the controller/viewport so a deck switch (new controller) restarts the
                // gesture; the slide and beat lists are read through `rememberUpdatedState`.
                .pointerInput(surface, controller, viewport) {
                    detectTapGestures { offset ->
                        viewport.markSurfaceActive(surface)
                        val ms = viewport.timeForX(offset.x, surface).roundToInt()
                        val now = live()
                        val slide = now.slides.lastOrNull { ms >= it.startMs } ?: now.slides.firstOrNull()
                            ?: return@detectTapGestures
                        val base = now.beats.firstOrNull { it.info.sceneIndex == slide.sceneIndex && it.info.beatIndex == 0 }
                        controller.seekToMs(slide.startMs, allowCrossSlide = true)
                        if (base != null) {
                            controller.selectBeatHeader(base.info.slideId, 0)
                            controller.onPointerSelection?.invoke()
                        }
                        viewport.revealHeaderRange(slide.startMs, slide.endMs, surface)
                    }
                }
                .testTag("ciacola-timeline-header-segments"),
        ) {
            val labelStyle = TextStyle(fontSize = 11.sp, color = segmentInk, fontWeight = FontWeight.Medium)
            val activeLabelStyle = labelStyle.copy(fontWeight = FontWeight.SemiBold)
            // Read while drawing: a re-plan redraws the band.
            val now = live()
            for (slide in now.slides) {
                val span = slideVisualSpan(slide)
                val x0 = span.leftX
                val x1 = span.rightX
                if (x1 < -2f || x0 > size.width + 2f) continue
                val isActive = slide.sceneIndex == activeScene
                // When a transition seam is selected, demote the active slide so neither flanking
                // slide looks selected instead of the transition join.
                val isSlideSelected = isActive && !hasSelectedTransition
                val fill = when {
                    isSlideSelected -> accent.copy(alpha = 0.18f)
                    isActive -> accent.copy(alpha = 0.06f)
                    slide.sceneIndex % 2 == 0 -> mutedFill
                    else -> altFill
                }
                val clipLeft = x0 + 0.5f
                val clipW = (x1 - x0 - 1f).coerceAtLeast(1f)
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(clipLeft, 1f),
                    size = Size(clipW, segPx - 2f),
                    cornerRadius = CornerRadius(3f, 3f),
                )
                if (isSlideSelected) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(clipLeft, 1f),
                        size = Size(clipW, segPx - 2f),
                        cornerRadius = CornerRadius(3f, 3f),
                        style = Stroke(width = 1f * density.density),
                    )
                } else if (isActive) {
                    drawRoundRect(
                        color = colors.borders.normal,
                        topLeft = Offset(clipLeft, 1f),
                        size = Size(clipW, segPx - 2f),
                        cornerRadius = CornerRadius(3f, 3f),
                        style = Stroke(width = 1f * density.density),
                    )
                }
            }

            // Draw Premiere Pro-style straddling transition pills and expressive hover `+` squircles.
            for (t in now.transitions) {
                val hasTr = t.hasActiveTransition()
                val midMs = (t.startMs + t.endMs) / 2f
                val midX = viewport.xForTime(midMs, surface)
                val isSel = selectedTrans?.fromSlideId == t.info.fromSlideId && selectedTrans.toSlideId == t.info.toSlideId

                if (hasTr) {
                    val x0 = viewport.xForTime(t.startMs.toFloat(), surface)
                    val x1 = viewport.xForTime(t.endMs.toFloat(), surface)
                    val pillW = (x1 - x0).coerceAtLeast(minHitPx)
                    val pillLeft = midX - pillW / 2f
                    if (pillLeft + pillW < -2f || pillLeft > size.width + 2f) continue
                    val hoverBoost = existingHoverProgress(t.key)
                    val pillTop = 1.5f * density.density
                    val pillH = (segPx - 3f * density.density).coerceAtLeast(6f)
                    val pillFill = when {
                        isSel -> transitionAccent.copy(alpha = 0.88f)
                        else -> transitionAccent.copy(alpha = 0.30f + 0.22f * hoverBoost)
                    }
                    val radius = CornerRadius(4f * density.density, 4f * density.density)
                    // Opaque backing prevents compressed neighbor borders/fills from bleeding through at narrow zoom.
                    drawRoundRect(
                        color = colors.panelBackground,
                        topLeft = Offset(pillLeft, pillTop),
                        size = Size(pillW, pillH),
                        cornerRadius = radius,
                    )
                    drawRoundRect(
                        color = pillFill,
                        topLeft = Offset(pillLeft, pillTop),
                        size = Size(pillW, pillH),
                        cornerRadius = radius,
                    )
                    // Subtle Premiere-style diagonal hatch inside the straddling pill.
                    clipRect(left = pillLeft + 1f, top = pillTop + 1f, right = pillLeft + pillW - 1f, bottom = pillTop + pillH - 1f) {
                        val gap = 5f * density.density
                        val hatchAlpha = if (isSel) 0.22f else 0.20f + 0.10f * hoverBoost
                        var hx = pillLeft - pillH
                        while (hx < pillLeft + pillW) {
                            drawLine(
                                color = (if (isSel) Color.White else transitionAccent).copy(alpha = hatchAlpha),
                                start = Offset(hx, pillTop + pillH),
                                end = Offset(hx + pillH, pillTop),
                                strokeWidth = 1f * density.density,
                            )
                            hx += gap
                        }
                    }
                    val borderCol = when {
                        isSel -> timelineSelectedTransitionOutline(isDark)
                        else -> transitionAccent.copy(alpha = 0.72f + 0.28f * hoverBoost)
                    }
                    drawRoundRect(
                        color = borderCol,
                        topLeft = Offset(pillLeft, pillTop),
                        size = Size(pillW, pillH),
                        cornerRadius = radius,
                        style = Stroke(width = (if (isSel) 1.5f else 1f + 0.25f * hoverBoost) * density.density),
                    )

                    val inkColor = if (isSel) Color.White else segmentInk
                    val pillLabel = TimelineDisplayNames.transitionTypeName(t.info.transitionSpec.type)
                    val pillStyle = TextStyle(fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = inkColor)
                    val measuredFull = textCache.measure(
                        textMeasurer = textMeasurer,
                        text = pillLabel,
                        style = pillStyle,
                        density = density.density,
                    )
                    if (pillW >= measuredFull.size.width + 8f * density.density) {
                        drawText(
                            measuredFull,
                            topLeft = Offset(
                                midX - measuredFull.size.width / 2f,
                                (pillTop + (pillH - measuredFull.size.height) / 2f).coerceAtLeast(0f),
                            ),
                        )
                    } else {
                        // Compact Premiere-style bowtie glyph centered on the cut seam.
                        val cy = pillTop + pillH / 2f
                        val halfBowW = (3.5f * density.density).coerceAtMost(pillW * 0.34f)
                        val halfBowH = (3.2f * density.density).coerceAtMost(pillH * 0.32f)
                        val bowtie = Path().apply {
                            moveTo(midX - halfBowW, cy - halfBowH)
                            lineTo(midX - halfBowW, cy + halfBowH)
                            lineTo(midX + halfBowW, cy - halfBowH)
                            lineTo(midX + halfBowW, cy + halfBowH)
                            close()
                        }
                        drawPath(bowtie, color = inkColor.copy(alpha = if (isSel) 0.96f else 0.82f))
                    }
                } else {
                    if (midX < -addSquirclePx || midX > size.width + addSquirclePx) continue
                    val pop = emptyPopProgress(t.key)
                    if (pop <= 0.02f) {
                        // Clean subtle seam notch at rest; popped `+` squircles render in the overlay Canvas
                        // above the playhead line and beat ticks.
                        drawLine(
                            color = colors.borders.normal.copy(alpha = 0.85f),
                            start = Offset(midX, 3f * density.density),
                            end = Offset(midX, segPx - 3f * density.density),
                            strokeWidth = 1f * density.density,
                        )
                    }
                }
            }

            // Draw the playhead hairline AFTER transition pills so it stays visible across transitions,
            // then draw slide labels above the hairline and the collapsed-bar cap at the very top.
            val playX = viewport.xForTime(controller.playheadMs.toFloat(), surface)
            if (playX in -2f..(size.width + 2f)) {
                drawLine(TimelinePlayheadColor, Offset(playX, 0f), Offset(playX, segPx), strokeWidth = 1.5f * density.density)
            }

            for (slide in now.slides) {
                // Lay the title out in the clip at rest, then clip it to the clip as drawn now: a
                // popping `+` beside it moves or covers the title but never changes its text (#515).
                val span = slideVisualSpan(slide)
                val rest = slideVisualSpan(slide, atRest = true)
                if (span.rightX < -2f || span.leftX > size.width + 2f) continue
                val isActive = slide.sceneIndex == activeScene
                val isSlideSelected = isActive && !hasSelectedTransition
                val reservedRight = slideLabelReservedRightPx(
                    spanRightX = rest.rightX,
                    canvasWidthPx = size.width,
                    addBeatLeftPx = if (isSlideSelected) activeAddButtonLeft() else null,
                    addBeatPx = activeBtnPx,
                    density = density.density,
                )
                val labelBounds = slideLabelBoundsPx(
                    spanLeftX = rest.leftX,
                    spanRightX = rest.rightX,
                    inPillHalfPx = 0f,
                    outPillHalfPx = 0f,
                    canvasWidthPx = size.width,
                    leftTitleNudgePx = 0f,
                    reservedRightPx = reservedRight,
                    density = density.density,
                )
                if (labelBounds != null) {
                    val (restLabelLeft, labelMax) = labelBounds
                    val style = if (isSlideSelected) activeLabelStyle else labelStyle
                    val text = slideChipLabel(slide.label, slide.sceneIndex, labelMax) { candidate ->
                        textCache.measure(textMeasurer = textMeasurer, text = candidate, style = style, density = density.density).size.width
                    }
                    val measured = textCache.measure(
                        textMeasurer = textMeasurer,
                        text = text,
                        style = style,
                        density = density.density,
                        maxWidthPx = labelMax,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val baseLabelTop = ((segPx - measured.size.height) / 2f).coerceAtLeast(0f)
                    val labelTop = if (showPlayheadCap) {
                        (baseLabelTop + 1.2f * density.density).coerceAtMost((segPx - measured.size.height).coerceAtLeast(0f))
                    } else {
                        baseLabelTop
                    }
                    val labelLeft = restLabelLeft + (span.leftX - rest.leftX).coerceAtLeast(0f)
                    clipRect(left = span.leftX, top = 0f, right = span.rightX - 2f * density.density, bottom = segPx) {
                        drawText(measured, topLeft = Offset(labelLeft, labelTop))
                    }
                }
            }

            if (showPlayheadCap && playX in -6f..(size.width + 6f)) {
                val capHalfW = 4f * density.density
                val capShoulderY = 2.0f * density.density
                val capTipY = 4.0f * density.density
                val cap = Path().apply {
                    moveTo(playX - capHalfW, 0f)
                    lineTo(playX + capHalfW, 0f)
                    lineTo(playX + capHalfW, capShoulderY)
                    lineTo(playX, capTipY)
                    lineTo(playX - capHalfW, capShoulderY)
                    close()
                }
                drawPath(cap, color = TimelinePlayheadColor)
            }
        }
        }

        // 2. Beat ticks (only visible ones are composed) with select/seek + `Add Beat After` / `Delete Beat` menu.
        val askAgent = LocalReviewAgentRequester.current
        val windowToken = LocalWindowInfo.current
        val tickHalfPx = with(density) { (BEAT_TICK_HIT_WIDTH / 2).toPx() }
        // Only the ticks in view are composed. Which ticks are in view is a derived state, and each tick
        // reads its place in the layout and draw phases, so a scroll or zoom recomposes the band only
        // when a tick comes into view or leaves it (#226).
        val visibleBeats by remember(beats, viewport, surface, widthPx, tickHalfPx) {
            derivedStateOf(structuralEqualityPolicy()) {
                beats.filter { viewport.xForTime(bandTimes.current(it).startMs.toFloat(), surface) in -tickHalfPx..(widthPx + tickHalfPx) }
            }
        }
        for (beat in visibleBeats) {
            // Read in the layout and draw phases: a bar drag moves the later steps on every move.
            val x = { viewport.xForTime(bandTimes.current(beat).startMs.toFloat(), surface) }
            val info = beat.info
            val isSel = selectedBeat?.slideId == info.slideId && selectedBeat.beatIndex == info.beatIndex
            val slideTitle = slides.firstOrNull { it.sceneIndex == info.sceneIndex }?.title ?: "Slide ${info.sceneIndex + 1}"
            // When beat 0 shares a 0 ms seam with a popping `+` add-transition squircle, or when a
            // beat tick's visual bar overlaps an adjacent active transition pill (including beat 0 at
            // `inTr.endMs` and narrow-zoom `minHitWidth`-clamped pills), hide the bottom tick bar
            // while keeping the tick's hit target, tooltip, and context menu mounted.
            val seamInTr = if (info.beatIndex == 0) bandEntries.transitionsByToScene[info.sceneIndex] else null
            // Read when the tick draws, so the spring does not recompose the band (#226).
            val coveredByPoppedSquircle = {
                seamInTr != null &&
                    !seamInTr.hasActiveTransition() &&
                    bandTimes.current(seamInTr).startMs == bandTimes.current(beat).startMs &&
                    emptyPopProgress(seamInTr.key) > 0.02f
            }
            val tickVisualHalfPx = with(density) { (if (isSel) 1.5.dp else 1.dp).toPx() }
            fun overlapsActiveTransition(tr: HeaderBandEntry.Transition?): Boolean {
                val (pillLeft, pillRight) = activeTransitionPillSpan(tr) ?: return false
                return x() + tickVisualHalfPx >= pillLeft && x() - tickVisualHalfPx <= pillRight
            }
            val coveredByActiveTransition = {
                val now = live()
                overlapsActiveTransition(now.transitionsByToScene[info.sceneIndex]) ||
                    overlapsActiveTransition(now.transitionsByFromScene[info.sceneIndex])
            }
            // Offset lives on the outermost box so hover, tooltip and context-menu hit areas follow the tick.
            val tickCoords = remember(info.slideId, info.beatIndex) { arrayOfNulls<LayoutCoordinates>(1) }
            // Keyed: ticks are composed in a culled loop, so a positional state could move to another tick.
            val tickMenu = remember(info.slideId, info.beatIndex) { ContextMenuState() }
            val stepsUnchanged = rememberBuildStepsUnchanged(controller, tickMenu, info.slideId)
            Box(
                Modifier.offset { IntOffset((x() - tickHalfPx).roundToInt(), 0) }.width(BEAT_TICK_HIT_WIDTH).height(segmentsHeight)
                    .onPlaced { tickCoords[0] = it },
            ) {
            CiacolaContextMenuArea(
                state = tickMenu,
                entries = {
                    val anchor = tickCoords[0]?.timelineMenuAnchor(windowToken)
                    // An empty menu closes: with a step added or removed, it could act on another step.
                    if (!stepsUnchanged()) return@CiacolaContextMenuArea emptyList()
                    beatTickMenuEntries(controller, info.slideId, info.beatIndex, askAgent, info.sceneIndex, anchor)
                },
            ) {
                Tooltip(tooltip = { Text("${beat.label} · $slideTitle") }) {
                    // No Material ripple: the tick shows a hover tint and its selected marker instead.
                    val tickInteraction = remember(info.slideId, info.beatIndex) { MutableInteractionSource() }
                    val tickHovered by tickInteraction.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (tickHovered) timelineHoverTint() else Color.Transparent)
                            .rovingFocusItem(roving, focusIndexOf(beat.key), focusRing, cornerRadius = 2.dp)
                            .clickable(interactionSource = tickInteraction, indication = null) {
                                controller.activateHeaderBeat(bandTimes.current(beat).info, surface)
                            }
                            .semantics { contentDescription = "${beat.label} of $slideTitle" }
                            .testTag("ciacola-header-beat-${info.slideId}-${info.beatIndex}"),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        // Ruler-style tick in the lower part of the band so it never strikes through labels;
                        // the selected beat gets a taller accent marker.
                        Box(
                            Modifier
                                .drawWithContent { if (!coveredByActiveTransition() && !coveredByPoppedSquircle()) drawContent() }
                                .width(if (isSel) 3.dp else 2.dp)
                                .height(if (isSel) 10.dp else 6.dp)
                                .background(if (isSel) accent else colors.text.info.copy(alpha = 0.9f)),
                        )
                    }
                }
            }
            }
        }

        // 2b. Popped `+` add-transition squircles rendered above both the playhead line and beat ticks,
        // with an opaque backing fill so translucent purple never lets lines underneath bleed through.
        // The `+` is Jewel's stock Add icon, the same one as the Add Build Step button, drawn smaller (#201).
        val addIcon by rememberResourcePainterProvider(AllIconsKeys.General.Add).getPainter()
        val addIconPx = with(density) { TRANSITION_ADD_ICON_SIZE.toPx() }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(segmentsHeight),
        ) {
            for (t in live().transitions) {
                if (t.hasActiveTransition()) continue
                val midMs = (t.startMs + t.endMs) / 2f
                val midX = viewport.xForTime(midMs, surface)
                if (midX < -addSquirclePx || midX > size.width + addSquirclePx) continue
                val pop = emptyPopProgress(t.key)
                if (pop <= 0.02f) continue
                val isSel = selectedTrans?.fromSlideId == t.info.fromSlideId && selectedTrans.toSlideId == t.info.toSlideId
                val clampedPop = pop.coerceIn(0f, 1.15f)
                val sqW = (4f * density.density + (addSquirclePx - 4f * density.density) * clampedPop)
                    .coerceAtLeast(4f * density.density)
                val sqH = ((segPx - 2f * density.density) * (0.65f + 0.35f * clampedPop.coerceAtMost(1.06f)))
                    .coerceIn(4f, segPx)
                val sqLeft = midX - sqW / 2f
                val sqTop = (segPx - sqH) / 2f
                val sqRadius = CornerRadius(5f * density.density, 5f * density.density)
                val sqFill = if (isSel) {
                    transitionAccent.copy(alpha = 0.92f)
                } else {
                    transitionAccent.copy(alpha = (0.20f + 0.16f * pop.coerceIn(0f, 1f)))
                }
                drawRoundRect(
                    color = colors.panelBackground,
                    topLeft = Offset(sqLeft, sqTop),
                    size = Size(sqW, sqH),
                    cornerRadius = sqRadius,
                )
                drawRoundRect(
                    color = sqFill,
                    topLeft = Offset(sqLeft, sqTop),
                    size = Size(sqW, sqH),
                    cornerRadius = sqRadius,
                )
                drawRoundRect(
                    color = if (isSel && isDark) Color.White else transitionAccent,
                    topLeft = Offset(sqLeft, sqTop),
                    size = Size(sqW, sqH),
                    cornerRadius = sqRadius,
                    style = Stroke(width = (if (isSel) 1.5f else 1.25f) * density.density),
                )
                val plusAlpha = pop.coerceIn(0f, 1f)
                val iconPx = addIconPx * clampedPop.coerceAtMost(1f)
                val plusColor = if (isSel) Color.White else transitionAccent
                // The icon's cross sits at 7.5 of its 16 units: put that on the seam, on whole pixels so it stays crisp.
                val crossAt = iconPx * ADD_ICON_CROSS_FRACTION
                translate(left = (midX - crossAt).roundToInt().toFloat(), top = (segPx / 2f - crossAt).roundToInt().toFloat()) {
                    with(addIcon) { draw(Size(iconPx, iconPx), alpha = plusAlpha, colorFilter = ColorFilter.tint(plusColor)) }
                }
            }
        }

        // 3. Transition joins: centered >=12.dp hit areas with Hand cursor, hover spring, and contextual tooltips.
        // Only the seams in view are composed, as for the ticks above. The cull allows for the widest
        // hit area a seam can get, and each seam reads its place and width in the layout phase (#226).
        // At the seam's current times: read in the layout phase and in derived states only.
        fun seamSpanPx(shown: HeaderBandEntry.Transition): Float {
            val t = bandTimes.current(shown)
            return viewport.xForTime(t.endMs.toFloat(), surface) - viewport.xForTime(t.startMs.toFloat(), surface)
        }
        fun seamMidX(shown: HeaderBandEntry.Transition): Float {
            val t = bandTimes.current(shown)
            return viewport.xForTime((t.startMs + t.endMs) / 2f, surface)
        }
        val visibleTransitions by remember(transitions, viewport, surface, widthPx, minHitPx, addSquirclePx) {
            derivedStateOf(structuralEqualityPolicy()) {
                transitions.filter { t ->
                    val widestW = seamSpanPx(t).coerceAtLeast(maxOf(minHitPx, if (!t.hasActiveTransition()) addSquirclePx else minHitPx))
                    seamMidX(t) + widestW / 2f >= 0f && seamMidX(t) - widestW / 2f <= widthPx
                }
            }
        }
        for (t in visibleTransitions) {
            val hasTr = t.hasActiveTransition()
            // The popped `+` widens an empty seam's hit area. The spring is read in the layout phase only,
            // so it does not recompose the band (#226).
            fun hitWidthPx(): Float {
                val poppedW = if (!hasTr && emptyPopProgress(t.key) > 0.05f) addSquirclePx else minHitPx
                return seamSpanPx(t).coerceAtLeast(maxOf(minHitPx, poppedW))
            }
            val tooltipText = headerTransitionLabel(t)
            DisposableEffect(t.key) {
                onDispose {
                    if (hoveredTransitionKey == t.key) hoveredTransitionKey = null
                }
            }
            // Offset lives on the outermost box so the tooltip and context-menu hit areas follow the pill.
            val pillCoords = remember(t.key) { arrayOfNulls<LayoutCoordinates>(1) }
            val pillMenu = remember(t.key) { ContextMenuState() }
            Box(
                Modifier
                    .offset { IntOffset((seamMidX(t) - hitWidthPx() / 2f).roundToInt(), 0) }
                    .timelineWidthPx { hitWidthPx() }
                    .height(segmentsHeight)
                    .onPlaced { pillCoords[0] = it },
            ) {
            // Right-clicking a transition pill asks the agent about that whole slide transition.
            CiacolaContextMenuArea(
                state = pillMenu,
                entries = {
                    transitionPillMenuEntries(controller, bandTimes.current(t).info, askAgent, pillCoords[0]?.timelineMenuAnchor(windowToken))
                },
            ) {
            Tooltip(
                tooltip = { Text(tooltipText) },
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .onPointerEvent(PointerEventType.Enter) { hoveredTransitionKey = t.key }
                        .onPointerEvent(PointerEventType.Exit) {
                            if (hoveredTransitionKey == t.key) hoveredTransitionKey = null
                        }
                        .rovingFocusItem(roving, focusIndexOf(t.key), focusRing)
                        // No Material ripple: hovering pops the transition squircle instead.
                        .clickable(interactionSource = null, indication = null) {
                            controller.activateHeaderTransition(bandTimes.current(t).info, surface)
                        }
                        .semantics { contentDescription = tooltipText }
                        .testTag("ciacola-header-transition-${t.info.fromSlideId}-${t.info.toSlideId}"),
                )
            }
            }
            }
        }
        }

        // 4. `+` at the end of the active slide segment: a menu to add a Build Step or an animation for the
        // stage selection (hidden while a transition seam is selected).
        if (activeSlide != null && addButtonShown) {
            Box(
                modifier = Modifier
                    .offset {
                        val left = activeAddButtonLeft() ?: 0f
                        IntOffset(left.roundToInt(), ((segPx - activeBtnPx) / 2f).roundToInt().coerceAtLeast(0))
                    },
            ) {
                AddToSlideButton(
                    controller = controller,
                    slideId = activeSlide.slideId,
                    slideTitle = activeSlide.title,
                    beatCount = activeSlide.beatCount,
                    open = addMenuOpen,
                    onOpenChange = { addMenuOpen = it },
                    focusModifier = Modifier.rovingFocusItem(roving, focusIndexOf("add:${activeSlide.slideId}"), focusRing),
                )
            }
        }

        // 5. Viewport scrubber (zoomed in): whole deck mapped to the band width + draggable window.
        if (showScrubber) {
            ViewportScrubber(
                controller = controller,
                surface = surface,
                slides = { live().slides },
                totalMs = { controller.snapshot.snapshot.totalDurationMs.coerceAtLeast(1) },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(SCRUBBER_HEIGHT),
            )
        }
    }
}

@Composable
private fun ViewportScrubber(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    /** Read while drawing and in event handlers, so a re-plan does not recompose the scrubber. */
    slides: () -> List<HeaderBandEntry.Slide>,
    totalMs: () -> Int,
    modifier: Modifier,
) {
    val viewport = controller.viewport
    val accent = studioAccentColor()
    val isDark = JewelTheme.isDark
    val track = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.07f)
    val stripe = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.14f)
    val latestTotal by rememberUpdatedState(totalMs)
    Canvas(
        modifier = modifier
            .pointerInput(surface, controller, viewport) {
                fun centerOn(xPx: Float) {
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val ms = (xPx / w).coerceIn(0f, 1f) * latestTotal()
                    val visibleMs = viewport.timeForX(viewport.viewportWidthPx(surface), surface) - viewport.timeForX(0f, surface)
                    val startMs = (ms - visibleMs / 2f).coerceAtLeast(0f)
                    viewport.scrollHorizontallyTo(startMs * viewport.pxPerMs(surface), surface)
                }
                detectHorizontalDragGestures(
                    onDragStart = {
                        viewport.markSurfaceActive(surface)
                        centerOn(it.x)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        centerOn(change.position.x)
                    },
                )
            }
            .pointerInput(surface, controller, viewport) {
                detectTapGestures { offset ->
                    viewport.markSurfaceActive(surface)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val ms = (offset.x / w).coerceIn(0f, 1f) * latestTotal()
                    val visibleMs = viewport.timeForX(viewport.viewportWidthPx(surface), surface) - viewport.timeForX(0f, surface)
                    viewport.scrollHorizontallyTo((ms - visibleMs / 2f).coerceAtLeast(0f) * viewport.pxPerMs(surface), surface)
                }
            }
            .testTag("ciacola-header-viewport-scrubber"),
    ) {
        drawRect(track, Offset.Zero, size)
        val total = totalMs().toFloat().coerceAtLeast(1f)
        for (s in slides()) {
            if (s.sceneIndex % 2 == 1) {
                val x0 = s.startMs / total * size.width
                val x1 = s.endMs / total * size.width
                drawRect(stripe, Offset(x0, 0f), Size((x1 - x0).coerceAtLeast(1f), size.height))
            }
        }
        val visStart = viewport.timeForX(0f, surface).coerceAtLeast(0f)
        val visEnd = viewport.timeForX(viewport.viewportWidthPx(surface), surface).coerceAtMost(total)
        val wx0 = visStart / total * size.width
        val wx1 = (visEnd / total * size.width).coerceAtLeast(wx0 + 3f)
        drawRect(accent.copy(alpha = 0.35f), Offset(wx0, 0f), Size(wx1 - wx0, size.height))
        drawRect(accent, Offset(wx0, 0f), Size(wx1 - wx0, size.height), style = Stroke(1f))
    }
}

/**
 * Shows the clicked header block (a slide clip, a beat tick or a transition) and keeps the zoom. A
 * short block must not zoom the Timeline in. The viewport scrolls only when part of the block is off
 * screen, and only as far as needed. When the block is wider than the viewport, its start stays in view.
 */
internal fun TimelineViewportState.revealHeaderRange(startMs: Int, endMs: Int, surface: TimelineSurface) {
    animated(surface) { revealRangeKeepingZoom(startMs.toFloat(), endMs.toFloat(), focusMs = startMs.toFloat(), surface = surface) }
}

/** The last seam keys a header band composed with, kept so a spring can animate back from them. */
private class LastSeamKeys(var hoveredEmpty: String? = null, var selectedEmpty: String? = null, var hoveredExisting: String? = null)
