package dev.bnorm.storyboard.easel.overview

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.easel.isEnterKey
import dev.bnorm.storyboard.easel.toMainKeyboardKey
import dev.bnorm.storyboard.text.Text
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Stable
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.ScenePreview
import kotlinx.coroutines.flow.collectLatest

/**
 * Overview chrome bar: slide/build status on the left; `Strip | Grid` segmented control and the
 * `⌘K` Quick Jump on the right, on every deck. Styled with the host's [OverviewChromeStyle].
 */
@Composable
internal fun OverviewChromeBar(
    slideBadgeText: String,
    isGridMode: Boolean,
    onSelectGridMode: (Boolean) -> Unit,
    onFocusSlides: () -> Unit,
    quickJumpOpen: Boolean,
    quickJumpQuery: String,
    onOpenQuickJump: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCloseQuickJump: () -> Unit,
    onSubmitQuickJump: () -> Unit,
    onMoveQuickJumpHighlight: (by: Int) -> Unit,
    matchCount: Int,
    totalSlides: Int,
    quickJumpFocusRequester: FocusRequester,
    stripMatches: List<OverviewState.SceneColumn<*>>,
    highlightedMatch: OverviewState.SceneColumn<*>?,
    slideTitle: ((Int) -> String?)?,
    matchSnippet: (OverviewState.SceneColumn<*>) -> OverviewMatchSnippet?,
    onPickMatch: (OverviewState.SceneColumn<*>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = currentOverviewChromeStyle()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(style.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = slideBadgeText,
                style = style.body(weight = FontWeight.Medium),
                maxLines = 1,
                modifier = Modifier.testTag("easel-overview-slide-badge"),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val customToggle = LocalOverviewLayoutToggle.current
                if (customToggle != null) {
                    customToggle(OverviewLayoutToggle(isGridMode, onSelectGridMode, onFocusSlides))
                } else {
                    Row(
                        modifier = Modifier
                            .height(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, style.border, RoundedCornerShape(6.dp))
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        OverviewModeSegment(
                            label = "Strip",
                            selected = !isGridMode,
                            onClick = {
                                onSelectGridMode(false)
                                onFocusSlides()
                            },
                            modifier = Modifier.testTag("easel-overview-strip-toggle"),
                        )
                        OverviewModeSegment(
                            label = "Grid",
                            selected = isGridMode,
                            onClick = {
                                onSelectGridMode(true)
                                onFocusSlides()
                            },
                            modifier = Modifier.testTag("easel-overview-grid-toggle"),
                        )
                    }
                }

                if (quickJumpOpen) {
                    QuickJumpField(
                        query = quickJumpQuery,
                        onQueryChange = onQueryChange,
                        onSubmit = onSubmitQuickJump,
                        onMoveHighlight = onMoveQuickJumpHighlight,
                        onClose = onCloseQuickJump,
                        matchCount = matchCount,
                        totalSlides = totalSlides,
                        focusRequester = quickJumpFocusRequester,
                        style = style,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .height(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, style.border, RoundedCornerShape(6.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(onClick = onOpenQuickJump)
                            .padding(horizontal = 10.dp)
                            .testTag("easel-overview-quick-jump-trigger"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "Jump to slide…  ${style.quickJumpShortcutLabel}", style = style.body(color = style.mutedOnSurface))
                    }
                }
            }
        }

        if (stripMatches.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (col in stripMatches) {
                    // Softer than the focus ring of the search field, like the highlighted card in the grid.
                    val borderColor = if (col == highlightedMatch) style.onSurface.copy(alpha = 0.55f) else style.border
                    Box(
                        modifier = Modifier
                            .widthIn(max = 220.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .border(1.dp, borderColor, RoundedCornerShape(4.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { onPickMatch(col) }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("easel-overview-quick-jump-result-${col.index}"),
                    ) {
                        Column {
                            Text(
                                text = overviewCardCaption(col.index, overviewSlideLabel(col, slideTitle)),
                                style = style.caption(color = style.onSurface),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            matchSnippet(col)?.let { snippet ->
                                Text(
                                    text = snippet.label(style.accent),
                                    style = style.caption(color = style.mutedOnSurface),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("easel-overview-quick-jump-snippet-${col.index}"),
                                )
                            }
                        }
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(style.border))
    }
}

@Composable
private fun QuickJumpField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onMoveHighlight: (by: Int) -> Unit,
    onClose: () -> Unit,
    matchCount: Int,
    totalSlides: Int,
    focusRequester: FocusRequester,
    style: OverviewChromeStyle,
) {
    val customField = LocalOverviewQuickJumpField.current
    Row(
        modifier = Modifier
            .height(if (customField == null) 26.dp else 30.dp)
            .widthIn(min = 240.dp, max = 340.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.isShiftPressed || ev.isAltPressed || ev.isCtrlPressed || ev.isMetaPressed) return@onPreviewKeyEvent false
                val by = when (ev.key.toMainKeyboardKey()) {
                    Key.DirectionDown -> 1
                    Key.DirectionUp -> -1
                    else -> return@onPreviewKeyEvent false
                }
                if (ev.type == KeyEventType.KeyDown) onMoveHighlight(by)
                true
            }
            .then(
                if (customField == null) {
                    Modifier
                        .border(1.dp, style.accent, RoundedCornerShape(6.dp))
                        .background(style.background, RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp)
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (customField != null) {
                customField(OverviewQuickJumpField(query, onQueryChange, onSubmit, focusRequester))
            } else {
                if (query.isEmpty()) {
                    Text(text = "Slide number, title or text…", style = style.body(color = style.mutedOnSurface), maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = style.body(),
                    cursorBrush = SolidColor(style.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key.isEnterKey()) {
                                onSubmit()
                                true
                            } else {
                                false
                            }
                        }
                        .testTag("easel-overview-quick-jump-input"),
                )
            }
        }
        Text(
            text = "$matchCount/$totalSlides",
            style = style.caption(),
            modifier = Modifier.testTag("easel-overview-quick-jump-count"),
        )
        Text(
            text = "✕",
            style = style.caption(),
            modifier = Modifier
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(onClick = onClose)
                .padding(horizontal = 2.dp)
                .testTag("easel-overview-quick-jump-close"),
        )
    }
}

@Composable
private fun OverviewModeSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = currentOverviewChromeStyle()
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = modifier
            .width(56.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(if (selected) style.selectedFill else Color.Transparent, shape)
            .border(1.dp, if (selected) style.accent else Color.Transparent, shape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = style.body(
                weight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) style.onSurface else style.mutedOnSurface,
            ),
        )
    }
}

@Composable
internal fun BoxScope.OverviewGridView(
    storyboard: Storyboard,
    overviewState: OverviewState,
    highlightedColumnIndex: Int?,
    quickJumpOpen: Boolean,
    quickJumpQuery: String,
    columns: List<OverviewState.SceneColumn<*>>,
    gridColumnCount: Int,
    slideTitle: ((Int) -> String?)?,
    matchSnippet: (OverviewState.SceneColumn<*>) -> OverviewMatchSnippet? = { null },
    thumbnailFrameIndex: ((sceneIndex: Int, currentFrameIndex: Int) -> Int)? = null,
    drag: OverviewCardDrag,
    selectedKeys: Set<Any>,
    onSelectionClick: (columnIndex: Int, toggles: Boolean) -> Unit,
    onSelectOrExit: (OverviewState.SceneColumn<*>) -> Unit,
) {
    val style = currentOverviewChromeStyle()
    val slideBadge = LocalOverviewSlideBadgeProvider.current
    val slideKey = LocalOverviewSlideKeyProvider.current
    val cardDecorator = LocalOverviewCardDecorator.current
    val reorder = LocalOverviewCardReorder.current.takeIf { quickJumpQuery.isBlank() }
    // The host can pass a new handler at any recomposition, which must not end a drag in progress.
    val currentReorder by rememberUpdatedState(reorder)
    val onMoveCard = remember<(Int, Int) -> Unit> { { from, to -> currentReorder?.invoke(from, to) } }
    val selectedPositionInGrid = columns.indexOfFirst {
        it.index == (highlightedColumnIndex ?: overviewState.currentColumnIndex)
    }
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = selectedPositionInGrid.coerceAtLeast(0),
    )
    val aspectRatio = (storyboard.format.size.width.toFloat() / storyboard.format.size.height.coerceAtLeast(1))
        .coerceIn(0.5f, 3f)

    // When slides change, the grid stays where it is instead of following the card it showed first.
    DisposableEffect(columns) {
        gridState.requestScrollToItem(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
        onDispose {}
    }

    // Instant scroll on query change / clear so filtering or clearing never lags across 80+ slides.
    // The slide count is not a key: adding or removing a slide must not scroll the grid.
    LaunchedEffect(quickJumpQuery) {
        if (columns.isEmpty()) return@LaunchedEffect
        val targetPos = if (quickJumpQuery.isNotBlank()) 0 else selectedPositionInGrid.coerceAtLeast(0)
        gridState.scrollToItem(targetPos)
    }

    // Keep the whole keyboard-selected slide in view instantaneously without slow long-distance crawl.
    LaunchedEffect(selectedPositionInGrid) {
        if (selectedPositionInGrid < 0) return@LaunchedEffect
        val overhang = gridState.overhangOf(selectedPositionInGrid)
        when (overhang) {
            null -> gridState.scrollToItem(selectedPositionInGrid)
            0 -> Unit
            else -> gridState.scrollBy(overhang.toFloat())
        }
    }

    // Scrolling during a drag moves other cards under the pointer.
    LaunchedEffect(gridState, drag) {
        snapshotFlow { gridState.layoutInfo }.collect { drag.retarget(gridState) }
    }

    // A card held near the top or bottom edge scrolls the grid, also under a pointer that stands still.
    val density = LocalDensity.current
    LaunchedEffect(gridState, drag, density) {
        snapshotFlow { drag.edgeScrollSpeed(gridState, density) != 0f }.collectLatest { scrolls ->
            if (!scrolls) return@collectLatest
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                gridState.dispatchRawDelta(drag.edgeScrollSpeed(gridState, density) * (now - last) / 1e9f)
                last = now
            }
        }
    }

    if (columns.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "No matching slides",
                style = style.body(color = style.mutedOnSurface),
                modifier = Modifier.testTag("easel-overview-grid-empty"),
            )
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(gridColumnCount),
        state = gridState,
        contentPadding = PaddingValues(start = GRID_START_PADDING, top = 16.dp, end = 28.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("easel-overview-grid"),
    ) {
        items(columns, key = { slideKey?.invoke(it.index) ?: it.index }) { column ->
            val isInSelection = (slideKey?.invoke(column.index) ?: column.index) in selectedKeys
            val isSelected = column.index == (highlightedColumnIndex ?: overviewState.currentColumnIndex)
            // When Quick Jump's input owns focus, soften the card selection border so there is only
            // one active focus ring on screen (the search field).
            val targetBorder = when {
                isSelected && quickJumpOpen -> style.onSurface.copy(alpha = 0.55f)
                isSelected || isInSelection -> style.accent
                else -> style.border
            }
            val borderColor by animateColorAsState(targetBorder)
            val borderWidth = if (isSelected && !quickJumpOpen) 2.dp else 1.dp
            val previewFrameIdx = if (column.items.isEmpty()) {
                0
            } else {
                (thumbnailFrameIndex?.invoke(column.index, column.currentItemIndex) ?: column.currentItemIndex)
                    .coerceIn(0, column.items.lastIndex)
            }
            val selectedItem = column.items[previewFrameIdx]
            val captionText = overviewCardCaption(column.index, overviewSlideLabel(column, slideTitle))
            val badgeText = slideBadge?.invoke(column.index)?.trim()?.takeIf { it.isNotEmpty() }
            // A drag of one selected card moves all of them.
            val dragsSelection = drag.from?.let { (slideKey?.invoke(it) ?: it) in selectedKeys } == true
            val isDragged = drag.from == column.index || (dragsSelection && isInSelection)
            val isDropTarget = drag.to == column.index && !isDragged

            OverviewCardFrame(column.index, cardDecorator) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isDragged) 0.5f else 1f)
                    .border(
                        if (isDropTarget) 3.dp else borderWidth,
                        if (isDropTarget) style.accent else borderColor,
                        RoundedCornerShape(6.dp),
                    )
                    .overviewSelectionClicks(enabled = quickJumpQuery.isBlank()) { toggles -> onSelectionClick(column.index, toggles) }
                    .then(if (reorder != null) Modifier.overviewCardDrag(column.index, gridState, drag, onMoveCard) else Modifier)
                    .background(style.surface, RoundedCornerShape(6.dp))
                    .background(if (isInSelection) style.selectedFill else Color.Transparent, RoundedCornerShape(6.dp))
                    .semantics { selected = isSelected || isInSelection }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = { onSelectOrExit(column) },
                    )
                    .padding(4.dp)
                    .testTag("easel-overview-grid-card-${column.index}"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatio)
                        .clip(RoundedCornerShape(3.dp)),
                ) {
                    ScenePreview(
                        storyboard = storyboard,
                        index = selectedItem.index,
                        sceneMode = SceneMode.Preview,
                    )
                    Box(modifier = Modifier.fillMaxSize())
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = captionText,
                        style = style.body(weight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("easel-overview-grid-caption-${column.index}"),
                    )
                    if (column.items.size > 1) {
                        Text(
                            text = formatOverviewBuildCount(column.items.size),
                            style = style.caption(),
                            maxLines = 1,
                            modifier = Modifier.testTag("easel-overview-grid-builds-${column.index}"),
                        )
                    }
                }
                matchSnippet(column)?.let { snippet ->
                    Text(
                        text = snippet.label(style.accent),
                        style = style.caption(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("easel-overview-grid-snippet-${column.index}"),
                    )
                }
                if (badgeText != null) {
                    Text(
                        text = badgeText,
                        style = style.caption(color = style.accent),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("easel-overview-grid-badge-${column.index}"),
                    )
                }
            }
            }
        }
    }

    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(gridState),
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .padding(top = 12.dp, bottom = 12.dp, end = 6.dp),
    )
}

/**
 * The snippet as shown under a Quick Jump result, marked when it comes from the speaker notes, with
 * the matched text in bold [accent].
 */
private fun OverviewMatchSnippet.label(accent: Color): AnnotatedString = buildAnnotatedString {
    if (fromNotes) append("Notes: ")
    val offset = length
    append(text)
    addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), offset + match.first, offset + match.last + 1)
}

/** Wraps a grid card in the host's [LocalOverviewCardDecorator], when there is one. */
@Composable
private fun OverviewCardFrame(
    sceneIndex: Int,
    decorator: (@Composable (sceneIndex: Int, content: @Composable () -> Unit) -> Unit)?,
    content: @Composable () -> Unit,
) {
    if (decorator != null) decorator(sceneIndex, content) else content()
}

/** The card being dragged in the grid ([from]) and the card under the pointer ([to]), as scene indices. */
@Stable
internal class OverviewCardDrag {
    var from: Int? by mutableStateOf(null)
    var to: Int? by mutableStateOf(null)

    /** The pointer in the coordinates of the grid's card offsets. */
    var pointer: Offset by mutableStateOf(Offset.Zero)

    fun reset() {
        from = null
        to = null
    }

    /** Points [to] at the card that is under the [pointer] now, or leaves it when there is none. */
    fun retarget(gridState: LazyGridState) {
        if (from != null) to = gridState.cardAt(pointer) ?: to
    }
}

private val GRID_START_PADDING = 20.dp

/** How close to the top or bottom edge of the grid a dragged card scrolls it. */
private val EDGE_SCROLL_ZONE = 64.dp

/** The scroll speed of a card dragged to the very edge, per second. */
private val EDGE_SCROLL_MAX_SPEED = 1_200.dp

/**
 * How fast this drag scrolls the grid, in pixels per second: negative near the top edge, positive near the bottom
 * one, and faster the nearer the pointer is. 0 away from the edges, outside the grid, and where the grid ends.
 */
private fun OverviewCardDrag.edgeScrollSpeed(gridState: LazyGridState, density: Density): Float = with(density) {
    if (from == null) return 0f
    val info = gridState.layoutInfo
    // The card offsets, and so the pointer, count from inside the padding of the grid.
    val fromLeft = pointer.x + GRID_START_PADDING.toPx()
    val fromTop = pointer.y - info.viewportStartOffset
    val fromBottom = info.viewportEndOffset - pointer.y
    if (fromLeft < 0f || fromLeft > info.viewportSize.width || fromTop < 0f || fromBottom < 0f) return 0f
    val zone = minOf(EDGE_SCROLL_ZONE.toPx(), info.viewportSize.height / 4f)
    when {
        fromTop < zone && gridState.canScrollBackward -> -(1f - fromTop / zone)
        fromBottom < zone && gridState.canScrollForward -> 1f - fromBottom / zone
        else -> 0f
    } * EDGE_SCROLL_MAX_SPEED.toPx()
}

/** The position in the grid of the visible card at [point], in the grid's coordinates. */
private fun LazyGridState.cardAt(point: Offset): Int? = layoutInfo.visibleItemsInfo.firstOrNull { item ->
    point.x >= item.offset.x && point.x < item.offset.x + item.size.width &&
        point.y >= item.offset.y && point.y < item.offset.y + item.size.height
}?.index

/**
 * How far to scroll to show the whole card at [position]: negative when its top is cut off, positive
 * when its bottom is, 0 when it shows completely, and `null` when no part of it is on screen.
 */
private fun LazyGridState.overhangOf(position: Int): Int? {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == position } ?: return null
    val top = item.offset.y
    val bottom = top + item.size.height
    return when {
        top < info.viewportStartOffset -> top
        // A card taller than the grid shows its top.
        bottom > info.viewportEndOffset -> minOf(bottom - (info.viewportEndOffset - info.afterContentPadding), top)
        else -> 0
    }
}

/**
 * Lets the card for [sceneIndex] be dragged onto another visible card; dropping it there calls
 * [onMove] with both scene indices. A click without a drag still selects the card. The grid shows
 * every slide while cards can be dragged, so a card's position in it is its scene index. Once [drag]
 * is reset, by Esc for example, the rest of the gesture does nothing.
 */
private fun Modifier.overviewCardDrag(
    sceneIndex: Int,
    gridState: LazyGridState,
    drag: OverviewCardDrag,
    onMove: (fromSceneIndex: Int, toSceneIndex: Int) -> Unit,
): Modifier = pointerInput(sceneIndex, gridState, drag, onMove) {
    // The start position already includes the first drag amount.
    var countsAmount = false
    try {
        detectDragGestures(
            onDragStart = { start ->
                val origin = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == sceneIndex }?.offset ?: return@detectDragGestures
                countsAmount = false
                drag.from = sceneIndex
                drag.pointer = Offset(origin.x + start.x, origin.y + start.y)
                drag.to = sceneIndex
            },
            onDrag = { change, amount ->
                if (drag.from != sceneIndex) return@detectDragGestures
                change.consume()
                if (countsAmount) drag.pointer += amount
                countsAmount = true
                drag.retarget(gridState)
            },
            onDragEnd = {
                val to = drag.to
                if (drag.from != sceneIndex) return@detectDragGestures
                drag.reset()
                if (to != null && to != sceneIndex) onMove(sceneIndex, to)
            },
            onDragCancel = { if (drag.from == sceneIndex) drag.reset() },
        )
    } finally {
        // The card left the grid, or stands for another slide now: no release will end this drag.
        if (drag.from == sceneIndex) drag.reset()
    }
}
