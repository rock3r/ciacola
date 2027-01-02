@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.shortcut.resizePanelKeys
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import dev.sebastiano.ciacola.ui.studioInsetFill
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.studioFocusRegion
import dev.sebastiano.ciacola.ui.InspectorHeaderHost
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.State
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.focus.onFocusChanged
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusItem
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import dev.sebastiano.ciacola.document.SlideSpec
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Text

internal val DOC_TRACK_ROW_HEIGHT_DP = 30.dp
internal val DOC_SUB_ROW_HEIGHT_DP = 24.dp
internal val DOC_INSPECTOR_WIDTH_DP = 320.dp
internal val RULER_HEIGHT = 22.dp

/**
 * Full analytical document-backed Timeline Studio panel bound to [DocumentTimelineController]
 * and [dev.sebastiano.ciacola.document.DeckDocumentStore].
 *
 * Layout: responsive transport bar, one time-aligned header band (slides, beats, transitions),
 * the time ruler, then virtualized track rows sharing the same time coordinates.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentTimelineStudioPanel(
    controller: DocumentTimelineController,
    modifier: Modifier = Modifier,
    surface: TimelineSurface = TimelineSurface.Docked,
    showInlineInspector: Boolean = true,
    leadingToolbarContent: (@Composable () -> Unit)? = null,
    headerLeadingContent: (@Composable () -> Unit)? = null,
    onToggleExpanded: (() -> Unit)? = null,
    /** Opens Go to Slide when the playhead readout is clicked; `null` leaves the readout inert. */
    onGoToSlide: (() -> Unit)? = null,
    /** Controls at the end of the toolbar (the detached window's Dock button). */
    trailingToolbarContent: (@Composable () -> Unit)? = null,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelinePanelRoot)
    // Re-plan after every document change (an edit, undo, or a reload from disk) off the UI thread.
    LaunchedEffect(controller) { controller.keepSnapshotInSync() }

    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    // The root reads the model's structure, never the store or the plan, so an edit that changes no
    // row or label does not recompose it (#229). Nor does a re-plan that only moves bars (each move of
    // a bar drag): times are read in effects, event handlers, layout and draw.
    val modelState = rememberTimelinePanelModel(controller)
    val structure by rememberTimelinePanelStructure(modelState)
    // The rows with their times, for the track rows to read when they lay out and draw their bars.
    val liveRows = remember(modelState) { TimelineLiveRows(modelState) }
    val fallbackFocusState = remember { StudioA11yFocusState() }
    val focusState = LocalStudioA11yFocusState.current ?: fallbackFocusState
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var canvasWidthPx by remember { mutableIntStateOf(800) }
    val textMeasurer = rememberTextMeasurer()
    val textCache = remember(textMeasurer) { TimelineTextLayoutCache() }

    val density = LocalDensity.current
    TimelineViewportMotionEffect(controller.viewport, surface)
    LaunchedEffect(
        modelState,
        canvasWidthPx,
        density.density,
        surface,
        controller.hasActiveGesture,
        controller.isScrubbingRuler,
    ) {
        // The deck's length changes on each move of a bar drag, so it is collected here, not read in
        // composition.
        snapshotFlow { modelState.value.totalDurationMs }.collect { totalDurationMs ->
            controller.updateViewportLength(totalDurationMs)
            controller.viewport.updateSurfaceMetrics(
                surface = surface,
                widthPx = canvasWidthPx.toFloat().coerceAtLeast(1f),
                surfaceDensity = density.density,
            )
            if (!controller.hasActiveGesture && !controller.isScrubbingRuler) {
                controller.viewport.applyStickyFitIfNeeded(surface)
            }
        }
    }

    val activeSceneIndex = controller.currentPresentedSceneIndex
    val activeSlideId = controller.currentPresentedSlideId
    // One row per element and slide: its builds and its Magic Move moves share the row.
    val rowCount = structure.rowKeys.size
    // Up/Down step from the selected bar's row, whichever bar of a merged row is selected.
    fun navigationRowIds(): List<String> {
        val selected = (controller.selection as? DocumentTimelineSelection.Track)?.trackId
        return liveRows.rows.map { row -> selected?.takeIf { it in row.memberTrackIds() } ?: row.trackId }
    }
    // The slide each row is listed under in the `All` scope (shared loops under their first slide).
    val groupScenes = structure.groupScenes
    // In the `All` scope, the active slide's first row, or (when it lists none) the row the
    // "No tracks on this slide" note sits above: the first of a later slide, else the end.
    val activeGroupRow = groupScenes.indexOfFirst { it == activeSceneIndex }
    // Slide, beat and transition guides behind the track rows, at the header band's positions.
    val guideColors = timelineGuideColors(isDark, globalColors.text.info)
    val noTracksBeforeRow = if (activeGroupRow >= 0 || rowCount == 0) -1 else
        groupScenes.indexOfFirst { it != null && it > activeSceneIndex }.let { if (it < 0) rowCount else it }

    // Stage <-> Timeline viewport <-> track list sync when the slide or scope changes.
    var lastAutoSyncedKey by remember(surface, controller) { mutableStateOf<Pair<Int, TimelineTrackFilterMode>?>(null) }
    LaunchedEffect(controller, activeSceneIndex, activeSlideId, controller.trackFilterMode, canvasWidthPx) {
        if (controller.hasActiveGesture || canvasWidthPx <= 0) return@LaunchedEffect
        val syncKey = activeSceneIndex to controller.trackFilterMode
        val previous = lastAutoSyncedKey
        if (previous == syncKey) return@LaunchedEffect
        lastAutoSyncedKey = syncKey
        // A scope toggle that restored a remembered zoom must not be overridden by auto-framing.
        val onlyScopeChanged = previous != null && previous.first == syncKey.first && previous.second != syncKey.second
        val restored = controller.consumeScopeZoomRestored()
        if (onlyScopeChanged && restored) return@LaunchedEffect
        val slideChanged = previous != null && previous.first != syncKey.first && previous.second == syncKey.second

        val skipAutoFrameFromScrub = controller.isScrubbingRuler || controller.suppressAutoFrameFromScrub ||
            controller.isPlaybackFollowOptedOut
        when (controller.trackFilterMode) {
            TimelineTrackFilterMode.CurrentSlide -> {
                if (rowCount > 0) listState.scrollToItem(0)
                if (!skipAutoFrameFromScrub) frameActiveSlide(controller, surface, keepZoom = slideChanged, animate = previous != null)
            }
            TimelineTrackFilterMode.AllSlides -> {
                if (!skipAutoFrameFromScrub) {
                    val firstRowIdx = if (activeGroupRow >= 0) activeGroupRow else noTracksBeforeRow
                    if (firstRowIdx >= 0) listState.scrollToItem(firstRowIdx)
                    controller.viewport.syncMove(surface, animate = previous != null) { ensureTimeVisible(controller.playheadMs.toFloat(), surface = surface) }
                }
            }
        }
    }

    // Selection reveal: bring the selected row into view vertically AND its time bar horizontally.
    // It runs again when the rows or their times change (a keyboard nudge keeps the bar in view). The
    // rows are collected here, not read in composition, so a re-plan does not recompose the root.
    LaunchedEffect(modelState, controller, listState, surface) {
        snapshotFlow { Triple(controller.selection, controller.revealRequestNonce, modelState.value.rows) }
            .collectLatest { (_, _, rows) -> revealSelection(controller, controller.snapshot, rows, listState, surface) }
    }

    val openLoopRef = controller.activeSubCompLoopRef()
    val filterFocusRequest = remember { TrackFilterFocusRequest() }
    // The panel holds the keyboard for its keys after a press in it. It is not a Tab stop: it
    // covers the whole timeline and draws no focus ring, so Tab goes to the controls inside it.
    val panelFocus = remember { FallbackFocusTarget() }
    var childHoldsFocus by remember { mutableStateOf(false) }
    var panelFocused by remember { mutableStateOf(false) }
    // Only while the panel itself has focus: a focused row binds its own, curve handles claim the
    // arrows, and a focused combo box or menu keeps them.
    // A focused text field keeps its keys: the timeline's own fields register with focusState, and
    // shared controls (such as an effect's text parameters) with the app's text-input tracker.
    val textInputHasFocus = focusState.textInputHasFocus ||
        LocalAuthoringTextInputTracker.current?.hasFocusedTextInput == true
    val traversalEnabled = openLoopRef == null && !textInputHasFocus && panelFocused
    val previewPlaysOnce by rememberPlayOncePreviewPlaying(controller)
    var activeDragCursor by remember { mutableStateOf<PointerIcon?>(null) }
    val onActiveDragCursorChange: (PointerIcon?) -> Unit = remember { { activeDragCursor = it } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            .pointerHoverIcon(
                icon = activeDragCursor ?: PointerIcon.Default,
                overrideDescendants = activeDragCursor != null,
            )
            .timelineCancelBinding(controller, keysEnabled = !textInputHasFocus, previewPlaysOnce = previewPlaysOnce)
            // Left / Right move the layer column splitter (#200); the dock outside takes Up, Down, Home and End.
            .resizePanelKeys(
                onLeft = { controller.viewport.keyResizeLayerColumnTo(controller.viewport.layerColumnWidthDp - STUDIO_SPLITTER_KEY_STEP_DP) },
                onRight = { controller.viewport.keyResizeLayerColumnTo(controller.viewport.layerColumnWidthDp + STUDIO_SPLITTER_KEY_STEP_DP) },
            )
            .timelinePanelCommandBindings(controller, textInputHasFocus, onFindTrack = filterFocusRequest::request)
            // Up/Down walk the master rows, never in a loop sub-composition, which shows a single row.
            .shortcut(StudioActions.TimelineNextTrack, enabled = traversalEnabled) {
                controller.selectAdjacentTrack(navigationRowIds(), +1)
            }
            .shortcut(StudioActions.TimelinePreviousTrack, enabled = traversalEnabled) {
                controller.selectAdjacentTrack(navigationRowIds(), -1)
            }
            // ⌘A / Ctrl+A anywhere in the panel selects the presented slide's rows (a focused text
            // field keeps it to select its text).
            .shortcut(StudioActions.TimelineSelectAll, enabled = openLoopRef == null && !textInputHasFocus) {
                val current = modelState.value
                controller.selectAllTracks(
                    current.rows.filterIndexed { index, _ ->
                        controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide || current.groupScenes[index] == activeSceneIndex
                    }.flatMap { it.memberTrackIds() },
                )
            }
            .timelineTransportBindings(
                controller = controller,
                keysEnabled = !textInputHasFocus,
                spaceEnabled = panelFocused,
                zoomIn = {
                    controller.viewport.markSurfaceActive(surface)
                    controller.viewport.animated(surface) { zoomBy(factor = 1.4f, anchorX = canvasWidthPx / 2f, surface = surface) }
                },
                zoomOut = {
                    controller.viewport.markSurfaceActive(surface)
                    controller.viewport.animated(surface) { zoomBy(factor = 0.7f, anchorX = canvasWidthPx / 2f, surface = surface) }
                },
                fit = {
                    controller.viewport.markSurfaceActive(surface)
                    controller.fitCurrentScope(surface)
                },
            )
            // A press anywhere in the timeline moves keyboard focus here (off the stage), so keys
            // typed after clicking a bar act on the timeline instead of nudging the stage element.
            // Initial pass and no consumption: rows, bars and fields still get the press. While a
            // timeline text field holds focus the press is left alone, so clicking to move its caret
            // never blurs it (blur commits or reverts the edit).
            .pointerInput(panelFocus) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!(childHoldsFocus && focusState.textInputHasFocus)) {
                        panelFocus.requestFocus()
                    }
                }
            }
            .onFocusChanged {
                childHoldsFocus = it.hasFocus && !it.isFocused
                panelFocused = it.isFocused
            }
            .fallbackFocusTarget(panelFocus)
            .testTag("ciacola-doc-timeline-panel"),
    ) {
        PlanReadingTransportBar(
            controller = controller,
            canvasWidthPx = canvasWidthPx,
            surface = surface,
            leadingToolbarContent = leadingToolbarContent,
            headerLeadingContent = headerLeadingContent,
            isExpanded = true,
            onToggleExpanded = onToggleExpanded,
            onGoToSlide = onGoToSlide,
            trailingToolbarContent = trailingToolbarContent,
            filterFocusRequest = filterFocusRequest,
        )

        if (openLoopRef != null) {
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                DocumentLoopSubCompTimelineView(
                    controller = controller,
                    ref = openLoopRef,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                if (showInlineInspector) {
                    Divider(Orientation.Vertical, Modifier.fillMaxHeight())
                    DocumentTimelineMotionInspector(
                        controller = controller,
                        modifier = Modifier.width(DOC_INSPECTOR_WIDTH_DP).fillMaxHeight(),
                    )
                }
            }
            return
        }

        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .timelineScrollAndZoom(
                        controller = controller,
                        surface = surface,
                        densityKey = density.density,
                        canvasOriginXPx = { (controller.viewport.layerColumnWidthDp.dp + 5.dp).toPx() },
                        headerAndRulerBottomPx = { (HEADER_BAND_HEIGHT + RULER_HEIGHT).toPx() },
                    ),
            ) {
                // Header band row: left caption cell + band aligned to the track canvas.
                Row(modifier = Modifier.fillMaxWidth().height(HEADER_BAND_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .width(controller.viewport.layerColumnWidthDp.dp + 5.dp)
                            .fillMaxHeight()
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val slideCount = structure.slideCount
                        Text(
                            text = "Slide ${(activeSceneIndex + 1).coerceAtMost(slideCount.coerceAtLeast(1))} of $slideCount",
                            style = studioCaptionStyle(),
                            color = globalColors.text.normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TimelineHeaderBand(
                        controller = controller,
                        surface = surface,
                        // The band is as wide as the track lanes, also after the layer column splitter moved.
                        modifier = Modifier.weight(1f).onSizeChanged { canvasWidthPx = it.width.coerceAtLeast(200) },
                        onActiveDragCursorChange = { activeDragCursor = it },
                    )
                }

                // Master time ruler.
                TimelineMasterRulerRow(
                    controller = controller,
                    surface = surface,
                    rowCount = rowCount,
                    trackCount = structure.trackCount,
                    totalDurationMs = { modelState.value.totalDurationMs },
                    scope = scope,
                    textMeasurer = textMeasurer,
                    textCache = textCache,
                    onActiveDragCursorChange = onActiveDragCursorChange,
                )
                Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

                if (rowCount == 0) {
                    TimelineEmptyState(controller, structure.trackCount, Modifier.weight(1f).fillMaxWidth())
                } else {
                    TimelineTrackList(
                        controller = controller,
                        surface = surface,
                        structure = structure,
                        modelState = modelState,
                        liveRows = liveRows,
                        listState = listState,
                        scope = scope,
                        textInputHasFocus = textInputHasFocus,
                        guideColors = guideColors,
                        onActiveDragCursorChange = onActiveDragCursorChange,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }

            if (showInlineInspector) {
                Divider(Orientation.Vertical, Modifier.fillMaxHeight())
                DocumentTimelineMotionInspector(
                    controller = controller,
                    modifier = Modifier.width(DOC_INSPECTOR_WIDTH_DP).fillMaxHeight(),
                )
            }
        }
    }
}

/**
 * The master time ruler under the header band: the scope caption, the layer column splitter, and the
 * scrubbable tick canvas with the playhead.
 *
 * Not restartable, so it reads state in the panel's recomposition scope, as it did when it was inline.
 */
@NonRestartableComposable
@Composable
private fun TimelineMasterRulerRow(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    rowCount: Int,
    trackCount: Int,
    /** Read while drawing: a bar drag changes it on every move. */
    totalDurationMs: () -> Int,
    scope: CoroutineScope,
    textMeasurer: TextMeasurer,
    textCache: TimelineTextLayoutCache,
    onActiveDragCursorChange: (PointerIcon?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    val density = LocalDensity.current
    val scrubCursor = StudioPointerIcons.HorizontalResize
    Row(
        modifier = modifier.fillMaxWidth().height(RULER_HEIGHT).background(globalColors.panelBackground),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(controller.viewport.layerColumnWidthDp.dp)
                .fillMaxHeight()
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val scopeLabel = if (controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide) {
                "Slide tracks · $rowCount of $trackCount"
            } else {
                "All tracks · $rowCount"
            }
            Text(
                text = scopeLabel,
                style = studioCaptionStyle(),
                color = globalColors.text.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DocumentLayerColumnSplitter(controller.viewport)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .pointerInput(surface, controller, controller.viewport) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) {
                            return@awaitEachGesture
                        }
                        down.consume()
                        controller.viewport.markSurfaceActive(surface)
                        controller.isScrubbingRuler = true
                        onActiveDragCursorChange(scrubCursor)
                        var latestPointerX = down.position.x
                        val panGate = EdgeAutoPanGate(
                            downX = down.position.x,
                            dragSlopPx = 3.dp.toPx(),
                            hotZonePx = EDGE_AUTO_PAN_HOT_ZONE_DP.toPx(),
                            widthPx = size.width.toFloat(),
                        )
                        var edgePanJob: Job? = null
                        fun refreshEdgePan() {
                            panGate.update(latestPointerX, size.width.toFloat())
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
                        try {
                            seekAtClampedPointerX(controller, surface, latestPointerX, size.width.toFloat())
                            refreshEdgePan()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                if (!change.pressed) break
                                change.consume()
                                latestPointerX = change.position.x
                                seekAtClampedPointerX(controller, surface, latestPointerX, size.width.toFloat())
                                refreshEdgePan()
                            }
                        } finally {
                            edgePanJob?.cancel()
                            onActiveDragCursorChange(null)
                            controller.isScrubbingRuler = false
                        }
                    }
                }
                .testTag("ciacola-doc-timeline-ruler"),
        ) {
            val borderCol = globalColors.borders.normal
            val tickTextColor = studioSecondaryTextColor(isDark)
            val lockAccent = studioAccentColor()
            Canvas(Modifier.fillMaxSize()) {
                // Read while drawing too: the range comes from the plan, which every edit replaces.
                val lockedRange = if (controller.playCurrentSlideOnly) controller.activeSlideOwnTimeRange() else null
                if (lockedRange != null) {
                    val lx0 = controller.viewport.xForTime(lockedRange.first.toFloat(), surface).coerceIn(0f, size.width)
                    val lx1 = controller.viewport.xForTime((lockedRange.second + 1).toFloat(), surface).coerceIn(lx0, size.width)
                    if (lx1 > lx0) {
                        drawRect(
                            color = lockAccent.copy(alpha = 0.12f),
                            topLeft = Offset(lx0, 0f),
                            size = androidx.compose.ui.geometry.Size(lx1 - lx0, size.height),
                        )
                        val topLineStroke = 2.dp.toPx()
                        drawLine(
                            color = lockAccent.copy(alpha = 0.75f),
                            start = Offset(lx0, topLineStroke / 2f),
                            end = Offset(lx1, topLineStroke / 2f),
                            strokeWidth = topLineStroke,
                        )
                    }
                }
                val stepMs = chooseMasterRulerTickStepMs(controller.viewport.dpPerMs)
                val maxMs = totalDurationMs().coerceAtLeast(stepMs)
                val visStartMs = (floor(controller.viewport.timeForX(0f, surface) / stepMs).toInt() * stepMs)
                    .coerceAtLeast(0)
                val visEndMs = (controller.viewport.timeForX(size.width, surface).roundToInt() + stepMs)
                    .coerceAtMost(maxMs)
                val tickStyle = TextStyle(fontSize = 10.sp, color = tickTextColor, fontFeatureSettings = "tnum")
                var lastLabelRight = Float.NEGATIVE_INFINITY
                var t = visStartMs
                while (t <= visEndMs) {
                    val tx = controller.viewport.xForTime(t.toFloat(), surface)
                    if (tx in -2f..(size.width + 2f)) {
                        drawLine(borderCol, Offset(tx, size.height * 0.58f), Offset(tx, size.height), strokeWidth = 1f)
                        val measured = textCache.measure(textMeasurer, formatTimelineRulerLabel(t, stepMs, maxVisibleMs = maxMs), tickStyle, this.density)
                        val labelX = tx + 3f
                        if (labelX >= lastLabelRight + 6f && labelX + measured.size.width <= size.width) {
                            drawText(measured, topLeft = Offset(labelX, 2f))
                            lastLabelRight = labelX + measured.size.width
                        }
                    }
                    t += stepMs
                }
                // Read while drawing: a scrub or playback redraws the ruler, never recomposes the panel (#229).
                val playheadX = controller.viewport.xForTime(controller.playheadMs.toFloat(), surface)
                if (playheadX in -6f..(size.width + 6f)) {
                    drawPlayheadWithPentagonCap(playheadX, size.height, TimelinePlayheadColor)
                }
            }
        }
    }
}

/**
 * The virtualized track rows of the panel. The list is one Tab stop; Up and Down from a focused row
 * step through the rows.
 *
 * Not restartable, so it reads state in the panel's recomposition scope, as it did when it was inline.
 */
@NonRestartableComposable
@Composable
private fun TimelineTrackList(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    structure: TimelinePanelStructure,
    modelState: State<TimelinePanelModel>,
    liveRows: TimelineLiveRows,
    listState: LazyListState,
    scope: CoroutineScope,
    textInputHasFocus: Boolean,
    guideColors: TimelineGuideColors,
    onActiveDragCursorChange: (PointerIcon?) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The track list is one Tab stop; its highlighted row follows the selection (#510).
    val trackRoving = rememberRovingFocusState()
    val trackRing = rememberAccessibleFocusRingColor()
    RevealRovingTrackRow(trackRoving, listState)
    fun selectTrackRowFromKeyboard(delta: Int) {
        val filteredTracks = liveRows.rows
        if (filteredTracks.isEmpty()) return
        val curIdx = filteredTracks.indexOfSelectedRow(controller.selection, controller.snapshot.trackRefsByTrackId)
        val nextIdx = when {
            curIdx < 0 -> 0
            else -> (curIdx + delta).coerceIn(0, filteredTracks.lastIndex)
        }
        val targetRow = filteredTracks[nextIdx]
        val targetRef = controller.snapshot.trackRefsByTrackId[targetRow.trackId]
        if (targetRef is DocumentTimelineTrackRef.LoopTrackBar) {
            controller.selectLoop(targetRef.loopId)
        } else {
            controller.selectTrack(targetRow.trackId, targetRow.blocks.firstOrNull()?.id)
        }
        trackRoving.current = nextIdx
        scope.launch { listState.revealItemInstantly(nextIdx) }
    }
    // The same list instance while the items stay equal. The list's content lambda then stays the
    // same too, so a re-plan that only moves bars (each move of a bar drag) recomposes no item.
    val listItems = remember(structure.listItems) { structure.listItems }
    val noTracksNote = structure.noTracksNote
    LazyColumn(
        state = listState,
        modifier = modifier
            .timelineBoundaryGuides(
                guides = { modelState.value.boundaryGuides },
                viewport = controller.viewport,
                surface = surface,
                laneStartDp = { controller.viewport.layerColumnWidthDp.dp + 5.dp },
                colors = guideColors,
            )
            // Up/Down on the focused list step through the rows and scroll it; Space plays and pauses.
            .trackListFocusGroup(
                controller = controller,
                roving = trackRoving,
                items = listItems,
                rowKeys = structure.rowKeys,
                rows = { liveRows.rows },
                refs = { modelState.value.trackRefsByTrackId },
                textInputHasFocus = textInputHasFocus,
                onStepRow = ::selectTrackRowFromKeyboard,
            )
            .testTag("ciacola-doc-timeline-track-list"),
    ) {
        // Each item only reads its precomputed model: nothing is filtered or looked up per row (#235).
        itemsIndexed(
            items = listItems,
            key = { _, item -> item.key },
            contentType = { _, item -> item.contentType },
        ) { idx, item ->
            StudioCompositionProbe.composed(StudioCompositionProbe.TimelineTrackListItem)
            Column(modifier = Modifier.fillMaxWidth()) {
                // `All` scope: a labelled slide group header opens each slide's tracks
                // (inside the row's item so list indices still match `filteredTracks`).
                if (item.noTracksNoteBefore && noTracksNote != null) {
                    TimelineNoTracksGroup(noTracksNote, controller)
                }
                if (item.groupHeaderScene != null && item.groupHeaderLabel != null) {
                    TimelineSlideGroupHeader(label = item.groupHeaderLabel, sceneIndex = item.groupHeaderScene)
                }
                DocumentTrackRowItem(
                    controller = controller,
                    view = item.view,
                    liveRows = liveRows,
                    surface = surface,
                    onActiveDragCursorChange = onActiveDragCursorChange,
                    focusItem = Modifier.rovingFocusItem(trackRoving, idx, trackRing, cornerRadius = 0.dp, strokeWidth = 1.dp),
                )
                // Per-word rows: the words placed by hand, or every word while the
                // Animate pane shows the fragment bars.
                for (expandable in item.expandableBlocks) {
                    TextFragmentSubRows(
                        controller = controller,
                        rowId = item.key,
                        block = expandable,
                        liveRows = liveRows,
                        showAll = controller.expandedTextTrackId == expandable.trackId,
                        surface = surface,
                        onActiveDragCursorChange = onActiveDragCursorChange,
                    )
                }
            }
        }
        // The active slide lists no rows and no later slide does either: say so at the end.
        if (noTracksNote != null && noTracksNote.atEnd) {
            item(key = "no-tracks", contentType = "no-tracks") {
                TimelineNoTracksGroup(noTracksNote, controller)
            }
        }
    }
}

/**
 * Compact collapsed timeline (default in Edit mode): one responsive transport bar plus the 22dp
 * time-aligned header band, ~60dp in total, so the stage keeps maximum room.
 */
@Composable
fun DocumentTimelineCollapsedBar(
    controller: DocumentTimelineController,
    modifier: Modifier = Modifier,
    surface: TimelineSurface = TimelineSurface.Docked,
    leadingToolbarContent: (@Composable () -> Unit)? = null,
    headerLeadingContent: (@Composable () -> Unit)? = null,
    onToggleExpanded: (() -> Unit)? = null,
    onGoToSlide: (() -> Unit)? = null,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineCollapsedBarRoot)
    LaunchedEffect(controller) { controller.keepSnapshotInSync() }
    val density = LocalDensity.current
    TimelineViewportMotionEffect(controller.viewport, surface)
    var bandWidthPx by remember { mutableIntStateOf(0) }
    // Only the length: a re-plan that keeps it does not recompose the bar (#229).
    val totalMs by remember(controller) { derivedStateOf { controller.snapshot.snapshot.totalDurationMs } }
    // A new deck brings a new controller, whose viewport has no size yet, also when the decks are equally long.
    LaunchedEffect(controller, totalMs, bandWidthPx, density.density, surface, controller.hasActiveGesture) {
        if (bandWidthPx <= 0) return@LaunchedEffect
        controller.updateViewportLength(totalMs)
        controller.viewport.updateSurfaceMetrics(surface, bandWidthPx.toFloat(), density.density)
        // The detached Timeline has the same zoom, and a bar drag in it needs the zoom to stay.
        if (!controller.hasActiveGesture) controller.viewport.applyStickyFitIfNeeded(surface)
    }
    val activeScene = controller.currentPresentedSceneIndex
    var lastAutoSyncedKey by remember(surface, controller) { mutableStateOf<Pair<Int, TimelineTrackFilterMode>?>(null) }
    LaunchedEffect(controller, activeScene, controller.trackFilterMode, bandWidthPx) {
        if (bandWidthPx <= 0 || controller.hasActiveGesture) return@LaunchedEffect
        val syncKey = activeScene to controller.trackFilterMode
        val previous = lastAutoSyncedKey
        if (previous == syncKey) return@LaunchedEffect
        lastAutoSyncedKey = syncKey
        val onlyScopeChanged = previous != null && previous.first == syncKey.first && previous.second != syncKey.second
        val restored = controller.consumeScopeZoomRestored()
        if (onlyScopeChanged && restored) return@LaunchedEffect
        if (controller.isScrubbingRuler || controller.suppressAutoFrameFromScrub ||
            controller.isPlaybackFollowOptedOut
        ) {
            return@LaunchedEffect
        }

        if (controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide) {
            val slideChanged = previous != null && previous.first != syncKey.first && previous.second == syncKey.second
            frameActiveSlide(controller, surface, keepZoom = slideChanged, animate = previous != null)
        } else {
            controller.viewport.syncMove(surface, animate = previous != null) { ensureTimeVisible(controller.playheadMs.toFloat(), surface = surface) }
        }
    }
    var activeDragCursor by remember { mutableStateOf<PointerIcon?>(null) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(JewelTheme.globalColors.panelBackground)
            .pointerHoverIcon(
                icon = activeDragCursor ?: PointerIcon.Default,
                overrideDescendants = activeDragCursor != null,
            )
            .testTag("ciacola-timeline-collapsed-bar"),
    ) {
        PlanReadingTransportBar(
            controller = controller,
            canvasWidthPx = bandWidthPx,
            surface = surface,
            leadingToolbarContent = leadingToolbarContent,
            headerLeadingContent = headerLeadingContent,
            isExpanded = false,
            onToggleExpanded = onToggleExpanded,
            onGoToSlide = onGoToSlide,
        )
        TimelineHeaderBand(
            controller = controller,
            surface = surface,
            modifier = Modifier
                // Clear of the window's bottom edge (and its rounded corners) so the ruler ticks show.
                .padding(start = 6.dp, end = 6.dp, bottom = 8.dp)
                .onSizeChanged { bandWidthPx = it.width },
            handleScrollEvents = true,
            showPlayheadCap = true,
            onActiveDragCursorChange = { activeDragCursor = it },
        )
    }
}

/**
 * Frames the active slide in the `Slide` scope. When the active slide changes ([keepZoom]), only the
 * horizontal scroll moves, so the ruler scale stays the same while stepping across slides. The first
 * sync and a scope switch fit the slide, and so does the Fit command. The move animates when
 * [animate] is set; the first sync is part of opening the panel, so it snaps.
 */
internal fun frameActiveSlide(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    keepZoom: Boolean,
    animate: Boolean = true,
) {
    val (startMs, endMs) = controller.activeSlideTimeRange() ?: return
    controller.viewport.syncMove(surface, animate) {
        if (keepZoom) {
            revealRangeKeepingZoom(startMs.toFloat(), endMs.toFloat(), controller.playheadMs.toFloat(), surface)
        } else {
            zoomToRange(startMs, endMs, paddingFraction = 0.08f, surface = surface)
        }
    }
}

/** A move after the first sync animates ([TimelineViewportState.animated]); the first sync snaps. */
private fun TimelineViewportState.syncMove(surface: TimelineSurface, animate: Boolean, block: TimelineViewportState.() -> Unit) {
    if (animate) animated(surface, block) else block()
}

@Composable
private fun TimelineEmptyState(
    controller: DocumentTimelineController,
    trackCount: Int,
    modifier: Modifier,
) {
    Box(modifier = modifier.padding(16.dp).testTag("ciacola-timeline-empty-state"), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val slideLabel = "${controller.currentPresentedSceneIndex + 1}"
            val isStaticSlideInScope = controller.trackFilterMode == TimelineTrackFilterMode.CurrentSlide &&
                trackCount > 0 && controller.trackSearchQuery.isBlank()
            val emptyMessage = when {
                controller.trackSearchQuery.isNotBlank() -> "No tracks matching \"${controller.trackSearchQuery.trim()}\"."
                isStaticSlideInScope -> "No motion tracks on slide $slideLabel."
                else -> "No motion tracks in this deck."
            }
            Text(text = emptyMessage, style = studioLabelStyle(), color = JewelTheme.globalColors.text.normal)
            if (isStaticSlideInScope) {
                CompactTextButton(
                    label = "Show All $trackCount Tracks",
                    onClick = { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) },
                    tag = "ciacola-timeline-empty-show-all",
                )
            } else if (controller.trackSearchQuery.isNotBlank()) {
                CompactTextButton("Clear Search", { controller.trackSearchQuery = "" }, "ciacola-timeline-empty-clear-search")
            }
        }
    }
}

/** `Slide 3 · Title` (or `Slide 3`) for the `All`-scope track group header. */
internal fun timelineSlideGroupLabel(
    slide: SlideSpec?,
    sceneIndex: Int,
    specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
): String {
    val title = slide?.let { DeckDisplayNames.slideName(it, specimens) }
    return if (title == null) "Slide ${sceneIndex + 1}" else "Slide ${sceneIndex + 1} · $title"
}

@Composable
private fun TimelineSlideGroupHeader(label: String, sceneIndex: Int) {
    val colors = JewelTheme.globalColors
    Column(Modifier.fillMaxWidth().testTag("ciacola-doc-timeline-slide-group-$sceneIndex")) {
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        Text(
            text = label,
            style = studioCaptionStyle().copy(fontWeight = FontWeight.SemiBold),
            color = colors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .background(studioInsetFill())
                .padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * The active slide's group in the `All` scope when it lists no rows: its header and message, and a
 * way to clear the search when the search is what hides its rows.
 */
@Composable
private fun TimelineNoTracksGroup(note: TimelineNoTracksNote, controller: DocumentTimelineController) {
    TimelineSlideGroupHeader(label = note.label, sceneIndex = note.sceneIndex)
    Text(
        text = note.message,
        style = studioCaptionStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).testTag("ciacola-doc-timeline-no-tracks-${note.sceneIndex}"),
    )
    if (note.offersClearSearch) {
        Box(Modifier.padding(start = 8.dp, bottom = 6.dp)) {
            CompactTextButton("Clear Search", { controller.trackSearchQuery = "" }, "ciacola-doc-timeline-no-tracks-clear-search")
        }
    }
}

private suspend fun revealSelection(
    controller: DocumentTimelineController,
    docSnapshot: DocumentTimelineSnapshot,
    rows: List<TimelineTrackRow>,
    listState: LazyListState,
    surface: TimelineSurface,
) {
    if (controller.hasActiveGesture || controller.isScrubbingRuler) return
    val rowIdx = when (val sel = controller.selection) {
        is DocumentTimelineSelection.Track -> rows.indexOfRowShowing(sel.trackId)
        is DocumentTimelineSelection.Loop -> rows.indexOfFirst { it.trackId == "doc:loop:${sel.loopId}" }
        is DocumentTimelineSelection.BeatHeader -> rows.indexOfFirst { row ->
            when (val ref = docSnapshot.trackRefsByTrackId[row.trackId]) {
                is DocumentTimelineTrackRef.SlideBuildTrack -> ref.slideId == sel.slideId && ref.beatIndex == sel.beatIndex
                is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.slideId == sel.slideId && ref.beatIndex == sel.beatIndex
                else -> false
            }
        }
        is DocumentTimelineSelection.TransitionHeader -> rows.indexOfFirst { row ->
            val ref = docSnapshot.trackRefsByTrackId[row.trackId] as? DocumentTimelineTrackRef.TransitionTrackBar
            ref != null && ref.fromSlideId == sel.fromSlideId && ref.toSlideId == sel.toSlideId
        }
        DocumentTimelineSelection.None -> -1
    }
    if (rowIdx < 0) return
    val info = listState.layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == rowIdx }
    val fullyVisible = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
    // A selection move reveals its row at once (#214); the time bar below still eases into view.
    if (!controller.suppressAutoFrameFromScrub && !fullyVisible) listState.revealItemInstantly(rowIdx)
    if (!controller.suppressAutoFrameFromScrub &&
        (controller.selection is DocumentTimelineSelection.Track || controller.selection is DocumentTimelineSelection.Loop)
    ) {
        // In a merged row, the selected bar's own span.
        val selectedBar = (controller.selection as? DocumentTimelineSelection.Track)
            ?.let { sel -> rows[rowIdx].blocks.firstOrNull { it.trackId == sel.trackId } }
        (selectedBar?.let { it.startMs to it.startMs + it.durationMs } ?: rows[rowIdx].timeRange())?.let { (start, end) ->
            controller.viewport.animated(surface) { ensureRangeVisible(start.toFloat(), end.toFloat(), surface = surface) }
        }
    }
}

/**
 * Scrollable `Animate` pane for a [DocumentTimelineController], usable both inline inside
 * [DocumentTimelineStudioPanel] and inside Studio's unified right-hand inspector.
 */
@Composable
fun DocumentTimelineMotionInspector(
    controller: DocumentTimelineController,
    modifier: Modifier = Modifier,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.MotionInspectorRoot)
    // No store reads here: the sections read what they show, so an edit recomposes only them (#229).
    val scroll = rememberScrollState()
    val showTopFade by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val showBottomFade by remember(scroll) { derivedStateOf { scroll.canScrollForward } }
    val panelBg = JewelTheme.globalColors.panelBackground
    // Esc stops the play-once preview a pick here started (a focused text field keeps its own Esc).
    val previewPlaysOnce by rememberPlayOncePreviewPlaying(controller)
    val stopsPreview = previewPlaysOnce && LocalAuthoringTextInputTracker.current?.hasFocusedTextInput != true
    // The selection header stays put above the scrolling sections, as in the Design tab (#149).
    InspectorHeaderHost(
        tag = "ciacola-doc-animate-sticky-header",
        // An inspector, wherever it sits: the playhead keys stay off while it has focus.
        modifier = modifier
            .studioFocusRegion(StudioFocusRegion.Inspector)
            .playOncePreviewCancelBinding(controller, enabled = stopsPreview)
            .background(panelBg)
            .testTag("ciacola-doc-animate-panel-root"),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(end = StudioScrollGutter.ContentEnd, bottom = 32.dp)
                    .testTag("ciacola-doc-timeline-inspector"),
            ) {
                DocumentTimelineRightInspector(controller = controller)
            }
            if (showTopFade) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(16.dp)
                        .background(Brush.verticalGradient(listOf(panelBg, panelBg.copy(alpha = 0f))))
                        .testTag("ciacola-doc-animate-scroll-fade"),
                )
            }
            if (showBottomFade) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(20.dp)
                        .background(Brush.verticalGradient(listOf(panelBg.copy(alpha = 0f), panelBg)))
                        .testTag("ciacola-doc-animate-bottom-fade"),
                )
            }
            StudioVerticalScrollbar(scroll)
        }
    }
}

/**
 * The transport bar. It reads the plan only in derived states and in its readout's layout and
 * draw, so a re-plan (each move of a bar drag) recomposes neither the bar nor the panel root.
 */
@Composable
private fun PlanReadingTransportBar(
    controller: DocumentTimelineController,
    canvasWidthPx: Int,
    surface: TimelineSurface,
    leadingToolbarContent: (@Composable () -> Unit)?,
    headerLeadingContent: (@Composable () -> Unit)?,
    isExpanded: Boolean,
    onToggleExpanded: (() -> Unit)?,
    onGoToSlide: (() -> Unit)?,
    trailingToolbarContent: (@Composable () -> Unit)? = null,
    filterFocusRequest: TrackFilterFocusRequest? = null,
) {
    DocumentTimelineTransportBar(
        controller = controller,
        canvasWidthPx = canvasWidthPx,
        surface = surface,
        leadingToolbarContent = leadingToolbarContent,
        headerLeadingContent = headerLeadingContent,
        isExpanded = isExpanded,
        onToggleExpanded = onToggleExpanded,
        onGoToSlide = onGoToSlide,
        trailingToolbarContent = trailingToolbarContent,
        filterFocusRequest = filterFocusRequest,
    )
}
