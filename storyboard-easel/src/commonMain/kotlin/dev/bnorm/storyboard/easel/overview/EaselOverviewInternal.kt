package dev.bnorm.storyboard.easel.overview

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import dev.bnorm.storyboard.easel.toMainKeyboardKey
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.ScenePreview
import dev.bnorm.storyboard.easel.displaySlideTitle
import dev.bnorm.storyboard.easel.internal.requestFocus
import dev.bnorm.storyboard.easel.rememberSharedContentState
import dev.bnorm.storyboard.easel.sharedElement
import kotlin.math.abs

internal const val OVERVIEW_LARGE_DECK_THRESHOLD = 12

private val WORD_SPLIT_REGEX = Regex("[\\s\\-_:/·.]+")

internal fun formatOverviewBadgeNumber(slideIndex: Int): String =
    "#${(slideIndex + 1).toString().padStart(2, '0')}"

internal fun overviewSlideLabel(
    column: OverviewState.SceneColumn<*>,
    slideTitle: ((Int) -> String?)? = null,
): String {
    val explicit = displaySlideTitle(slideTitle?.invoke(column.index), column.index)
    if (!explicit.isNullOrEmpty()) return explicit
    val frameLabel = column.items.firstOrNull()?.state
        ?.takeIf { it is String || it is Enum<*> }
        ?.toString()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    return frameLabel ?: "Slide ${column.index + 1}"
}

/** A Quick Jump query split into the forms the number and title tiers compare against. */
private class QuickJumpQuery(query: String) {
    val normalized = query.trim().foldForSlideSearch()
    val isBlank get() = normalized.isEmpty()
    val strippedHash = normalized.removePrefix("#").trim()
    val numericToken = strippedHash.removePrefix("slide").removePrefix("s").trim()
    val canonicalNumeric: String? =
        numericToken.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()?.toString()
}

/** The number and title tier of [col] for [query] (0 best), or -1 when neither matches. */
private fun QuickJumpQuery.titleTier(col: OverviewState.SceneColumn<*>, slideTitle: ((Int) -> String?)?): Int {
    val numStr = (col.index + 1).toString()
    val padded = numStr.padStart(2, '0')
    val cleanTitle = displaySlideTitle(slideTitle?.invoke(col.index), col.index).orEmpty()
    val rawTitle = slideTitle?.invoke(col.index)?.trim().orEmpty()
    val label = overviewSlideLabel(col, slideTitle)
    val searchable = "$cleanTitle $rawTitle $label".foldForSlideSearch()
    val words = searchable.split(WORD_SPLIT_REGEX).filter { it.isNotEmpty() }
    return when {
        canonicalNumeric != null && numStr == canonicalNumeric -> 0
        canonicalNumeric != null && (numStr.startsWith(canonicalNumeric) || padded.startsWith(numericToken)) -> 1
        canonicalNumeric != null && numStr.contains(canonicalNumeric) -> 2
        words.any { it.startsWith(strippedHash) } || cleanTitle.foldForSlideSearch().startsWith(strippedHash) -> 3
        searchable.contains(normalized) ||
            searchable.contains(strippedHash) ||
            "#$numStr".contains(normalized) ||
            "#$padded".contains(normalized) -> 4
        else -> -1
    }
}

/** Collapses line breaks and runs of spaces so slide text reads and matches as one line. */
private fun oneLine(text: String): String = text.trim().replace(WHITESPACE_RUN_REGEX, " ")

private val WHITESPACE_RUN_REGEX = Regex("\\s+")

/** Tier 5 for a match in the slide's text, 6 for one only in its notes, -1 otherwise. */
private fun QuickJumpQuery.textTier(text: OverviewSlideSearchText?): Int = when {
    text == null -> -1
    oneLine(text.body).foldForSlideSearch().contains(normalized) -> 5
    oneLine(text.notes).foldForSlideSearch().contains(normalized) -> 6
    else -> -1
}

internal fun filterOverviewSlideColumns(
    columns: List<OverviewState.SceneColumn<*>>,
    query: String,
    slideTitle: ((Int) -> String?)? = null,
    searchText: ((Int) -> OverviewSlideSearchText?)? = null,
): List<OverviewState.SceneColumn<*>> {
    val parsed = QuickJumpQuery(query)
    if (parsed.isBlank) return columns

    data class RankedColumn(
        val column: OverviewState.SceneColumn<*>,
        val tier: Int,
        val digitLength: Int,
        val oneBased: Int,
    )

    val ranked = ArrayList<RankedColumn>()
    for (col in columns) {
        val titleTier = parsed.titleTier(col, slideTitle)
        val tier = if (titleTier >= 0) titleTier else parsed.textTier(searchText?.invoke(col.index))
        if (tier >= 0) {
            val oneBased = col.index + 1
            ranked += RankedColumn(
                column = col,
                tier = tier,
                digitLength = if (tier == 1) oneBased.toString().length else 0,
                oneBased = oneBased,
            )
        }
    }

    ranked.sortWith(compareBy<RankedColumn>({ it.tier }, { it.digitLength }, { it.oneBased }))
    return ranked.map { it.column }
}

/** Where Quick Jump matched a slide outside its number and title: one line of [text], the match at [match]. */
@Immutable
data class OverviewMatchSnippet(val text: String, val fromNotes: Boolean, val match: IntRange)

/**
 * The line Quick Jump shows under a result that matched only by its text or notes: the match near
 * the start, with about [SNIPPET_LEAD] characters before it and [SNIPPET_TRAIL] after, cut at word
 * boundaries, so a narrow card still shows the matched text. Null for a blank query, a
 * number or title match (the caption already shows why), or no match.
 */
internal fun overviewMatchSnippet(
    column: OverviewState.SceneColumn<*>,
    query: String,
    slideTitle: ((Int) -> String?)?,
    searchText: ((Int) -> OverviewSlideSearchText?)?,
): OverviewMatchSnippet? {
    val parsed = QuickJumpQuery(query)
    if (parsed.isBlank || parsed.titleTier(column, slideTitle) >= 0) return null
    val text = searchText?.invoke(column.index) ?: return null
    return when (parsed.textTier(text)) {
        5 -> snippetAround(oneLine(text.body), parsed.normalized, fromNotes = false)
        6 -> snippetAround(oneLine(text.notes), parsed.normalized, fromNotes = true)
        else -> null
    }
}

private fun snippetAround(line: String, needle: String, fromNotes: Boolean): OverviewMatchSnippet? {
    // Folding can change the length of the line, so each folded char keeps the place it came from.
    val folded = StringBuilder()
    val origins = mutableListOf<Int>()
    line.forEachIndexed { index, char ->
        for (foldedChar in char.toString().foldForSlideSearch()) {
            folded.append(foldedChar)
            origins += index
        }
    }
    val foldedAt = folded.indexOf(needle)
    // Some rare symbols fold only as a pair of chars, so the match can be missing here.
    if (foldedAt < 0) return null
    val at = origins[foldedAt]
    var matchEnd = origins[foldedAt + needle.length - 1] + 1
    while (matchEnd < line.length && line[matchEnd].isAccentMark()) matchEnd++
    var start = (at - SNIPPET_LEAD).coerceAtLeast(0)
    var end = (matchEnd + SNIPPET_TRAIL).coerceAtMost(line.length)
    if (start > 0) start = line.indexOf(' ', start).takeIf { it in 0 until at }?.plus(1) ?: start
    if (end < line.length) end = line.lastIndexOf(' ', end).takeIf { it >= matchEnd } ?: end
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < line.length) "…" else ""
    val body = line.substring(start, end).trimEnd()
    val matchStart = prefix.length + at - start
    return OverviewMatchSnippet(prefix + body + suffix, fromNotes, matchStart until matchStart + matchEnd - at)
}

/** How many Quick Jump results the strip shows, in one row. */
private const val MAX_STRIP_RESULTS = 8

private const val SNIPPET_LEAD = 12
private const val SNIPPET_TRAIL = 40

// TODO keep assistant up-to-date?
// TODO disable assistant navigation while in overview?
@Composable
context(_: AnimatedVisibilityScope, _: SharedTransitionScope)
internal fun EaselOverviewInternal(
    animatic: Animatic,
    overviewState: OverviewState,
    isVisible: Boolean,
    onExitOverview: (Storyboard.Index) -> Unit,
    modifier: Modifier = Modifier,
    useSharedElement: Boolean = true,
    slideTitle: ((Int) -> String?)? = null,
    thumbnailStoryboard: Storyboard = animatic.storyboard,
    thumbnailFrameIndex: ((sceneIndex: Int, currentFrameIndex: Int) -> Int)? = null,
    onDismiss: () -> Unit = {},
    visibility: OverviewVisibility? = null,
) {
    val slideCount = overviewState.columns.size
    // An edit builds the storyboard again, so what the user chose here is kept by the deck's title.
    val deckTitle = animatic.storyboard.title
    // Every deck gets the same toolbar; only the starting mode depends on its size.
    val startsInGridMode = remember(deckTitle) { slideCount > OVERVIEW_LARGE_DECK_THRESHOLD }
    val modeOwner = visibility ?: remember { OverviewVisibility() }
    val isGridMode = modeOwner.pickedGridMode?.takeIf { (title) -> title == deckTitle }?.second ?: startsInGridMode
    var quickJumpOpen by remember(deckTitle) { mutableStateOf(false) }
    var quickJumpQuery by remember(deckTitle) { mutableStateOf("") }
    // The slide chosen with the arrow keys; null until one is, and again after each edit of the query.
    // It is the slide's key, because an edit can move the slide to another column.
    var quickJumpPickedSlide by remember(deckTitle) { mutableStateOf<Any?>(null) }
    val overviewFocusRequester = remember { FocusRequester() }
    val quickJumpFocusRequester = remember { FocusRequester() }
    val cardDrag = remember(visibility) { visibility?.cardDrag ?: OverviewCardDrag() }

    fun openQuickJump() {
        quickJumpOpen = true
        runCatching { quickJumpFocusRequester.requestFocus() }
    }

    if (visibility != null) {
        SideEffect {
            visibility.isQuickJumpOpen = quickJumpOpen
            visibility.quickJumpOpener = ::openQuickJump
        }
        DisposableEffect(visibility) {
            onDispose {
                visibility.isQuickJumpOpen = false
                visibility.quickJumpOpener = null
            }
        }
    }

    val searchText = LocalOverviewSlideSearchTextProvider.current
    val filteredColumns = remember(overviewState.columns, quickJumpQuery, slideTitle, searchText) {
        if (quickJumpQuery.isBlank()) {
            overviewState.columns
        } else {
            filterOverviewSlideColumns(overviewState.columns, quickJumpQuery, slideTitle, searchText)
        }
    }
    val matchSnippet: (OverviewState.SceneColumn<*>) -> OverviewMatchSnippet? =
        remember(quickJumpQuery, slideTitle, searchText) {
            { column -> overviewMatchSnippet(column, quickJumpQuery, slideTitle, searchText) }
        }

    LaunchedEffect(quickJumpOpen) {
        if (quickJumpOpen) {
            runCatching { quickJumpFocusRequester.requestFocus() }
        }
    }

    val slideKeyProvider = LocalOverviewSlideKeyProvider.current

    fun slideKey(column: OverviewState.SceneColumn<*>): Any = slideKeyProvider?.invoke(column.index) ?: column.index

    /** The part of [matches] that is on screen. The strip has room for a few, and the picked slide is always one of them. */
    fun shownOf(matches: List<OverviewState.SceneColumn<*>>): List<OverviewState.SceneColumn<*>> {
        if (isGridMode) return matches
        val picked = matches.indexOfFirst { slideKey(it) == quickJumpPickedSlide }
        return matches.take(maxOf(picked + 1, MAX_STRIP_RESULTS)).takeLast(MAX_STRIP_RESULTS)
    }

    // The results on screen, and the one Enter jumps to. The highlight is only a preview: overviewState
    // and animatic.currentIndex stay as they are until the user confirms (Enter / click).
    val quickJumpResults = if (!quickJumpOpen || quickJumpQuery.isBlank()) emptyList() else shownOf(filteredColumns)

    fun highlightedIn(results: List<OverviewState.SceneColumn<*>>): OverviewState.SceneColumn<*>? =
        results.firstOrNull { slideKey(it) == quickJumpPickedSlide } ?: results.firstOrNull()

    val quickJumpHighlight = highlightedIn(quickJumpResults)

    fun moveQuickJumpHighlight(by: Int) {
        if (quickJumpResults.isEmpty()) return
        val position = (quickJumpResults.indexOf(quickJumpHighlight) + by).coerceIn(quickJumpResults.indices)
        quickJumpPickedSlide = slideKey(quickJumpResults[position])
    }

    fun closeQuickJump() {
        quickJumpOpen = false
        quickJumpQuery = ""
        quickJumpPickedSlide = null
        runCatching { overviewFocusRequester.requestFocus() }
    }

    fun confirmColumnJump(column: OverviewState.SceneColumn<*>) {
        quickJumpOpen = false
        quickJumpQuery = ""
        quickJumpPickedSlide = null
        overviewState.jumpTo(column.index)
        onExitOverview(column.items[column.currentItemIndex].index)
    }

    val selection = modeOwner.selection
    val selectsSeveral = LocalOverviewSelectionToggle.current != null
    LaunchedEffect(selection, selectsSeveral) {
        if (!selectsSeveral) selection.clear()
    }
    val currentSlideKey = slideKey(overviewState.columns[overviewState.currentColumnIndex])
    val selectedKeys = remember(selection.keys, overviewState, slideKeyProvider, currentSlideKey) {
        selection.among(overviewState.columns.map(::slideKey), currentSlideKey)
    }

    /** Moves to the slide at [columnIndex], which joins the selected range when [extends] and is selected alone otherwise. */
    fun moveToSlide(columnIndex: Int, extends: Boolean) {
        val columns = overviewState.columns
        val target = columnIndex.coerceIn(columns.indices)
        if (extends && selectsSeveral) {
            selection.extend(columns.map(::slideKey), slideKey(columns[overviewState.currentColumnIndex]), slideKey(columns[target]))
        } else {
            selection.clear()
        }
        overviewState.jumpTo(target)
    }

    fun onSelectionClick(columnIndex: Int, toggles: Boolean) {
        if (toggles) {
            val keys = overviewState.columns.map(::slideKey)
            overviewState.jumpTo(keys.indexOf(selection.toggle(keys, keys[overviewState.currentColumnIndex], keys[columnIndex])))
        } else {
            moveToSlide(columnIndex, extends = true)
        }
        // This click does not reach the slides, which take the keyboard on a plain one.
        if (!quickJumpOpen) runCatching { overviewFocusRequester.requestFocus() }
    }

    fun onClick(columnIndex: Int, itemIndex: Int, item: OverviewState.StateItem<*>) {
        selection.clear()
        if (item == overviewState.currentItem) {
            onExitOverview(item.index)
        }
        overviewState.jumpTo(columnIndex, itemIndex)
    }

    val currentIndex = overviewState.currentItem.index
    val beatCount = overviewState.columns[overviewState.currentColumnIndex].items.size
    LaunchedEffect(currentIndex) {
        animatic.jumpTo(currentIndex)
    }

    val chromeStyle = currentOverviewChromeStyle()
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(chromeStyle.background)
            .onPreviewKeyEvent { event ->
                if (visibility?.opensQuickJumpOnKey != false &&
                    event.type == KeyEventType.KeyDown &&
                    event.key == Key.K &&
                    (event.isMetaPressed || event.isCtrlPressed)
                ) {
                    openQuickJump()
                    return@onPreviewKeyEvent true
                }
                if (event.key == Key.Escape && event.type == KeyEventType.KeyDown && cardDrag.from != null) {
                    // Esc cancels the drag of a card first. Its repeats must not go on to close the overview.
                    visibility?.escapePressHeld = true
                    cardDrag.reset()
                    return@onPreviewKeyEvent true
                }
                if (quickJumpOpen && event.key == Key.Escape) {
                    if (event.type == KeyEventType.KeyDown) {
                        // Its repeats must not go on to close the overview.
                        visibility?.escapePressHeld = true
                        closeQuickJump()
                    }
                    return@onPreviewKeyEvent true
                }
                false
            },
    ) {
        // Dedicated non-overlapping top chrome bar: slide/beat status on the left,
        // [ ▤ Strip | ⊞ Grid ] segmented control and ⌘K Quick Jump on the right, on every deck.
        OverviewChromeBar(
            slideBadgeText = formatOverviewStatus(currentIndex.sceneIndex, slideCount, currentIndex.frameIndex, beatCount),
            isGridMode = isGridMode,
            onSelectGridMode = { grid -> modeOwner.pickedGridMode = deckTitle to grid },
            onFocusSlides = {
                if (!quickJumpOpen) {
                    runCatching { overviewFocusRequester.requestFocus() }
                }
            },
            quickJumpOpen = quickJumpOpen,
            quickJumpQuery = quickJumpQuery,
            onOpenQuickJump = { quickJumpOpen = true },
            onQueryChange = {
                quickJumpQuery = it
                quickJumpPickedSlide = null
            },
            onCloseQuickJump = ::closeQuickJump,
            onSubmitQuickJump = {
                // With nothing to search for, the current slide is the highlighted one.
                val target = if (quickJumpQuery.isBlank()) {
                    overviewState.columns[overviewState.currentColumnIndex]
                } else {
                    // Enter can come before the results of the last typed letter are on screen.
                    highlightedIn(shownOf(filterOverviewSlideColumns(overviewState.columns, quickJumpQuery, slideTitle, searchText)))
                }
                if (target != null) {
                    confirmColumnJump(target)
                }
            },
            onMoveQuickJumpHighlight = ::moveQuickJumpHighlight,
            matchCount = filteredColumns.size,
            totalSlides = slideCount,
            quickJumpFocusRequester = quickJumpFocusRequester,
            stripMatches = if (isGridMode) emptyList() else quickJumpResults,
            highlightedMatch = quickJumpHighlight,
            slideTitle = slideTitle,
            matchSnippet = matchSnippet,
            onPickMatch = ::confirmColumnJump,
        )

        // The strip and grid layouts depend on this area's size. It comes from the layout pass
        // instead of a BoxWithConstraints subcomposition, and the area stays empty until the first
        // measure, so no frame shows a layout for the wrong size.
        var measuredConstraints by remember { mutableStateOf<Constraints?>(null) }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    if (Snapshot.withoutReadObservation { measuredConstraints } != constraints) {
                        measuredConstraints = constraints
                    }
                    val placeable = measurable.measure(constraints)
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                },
        ) {
            val constraints = measuredConstraints ?: return@Box
            val density = LocalDensity.current
            val maxWidth = with(density) { constraints.maxWidth.toDp() }
            val maxHeight = with(density) { constraints.maxHeight.toDp() }
            val viewSize = DpSize(maxWidth, maxHeight)
            val gridColumnCount = ((maxWidth - 64.dp) / 220.dp).toInt().coerceIn(3, 6)
            val maxItemsInColumn = remember(overviewState.columns) {
                overviewState.columns.maxOfOrNull { stripColumnItemCount(it) } ?: 1
            }
            val stripLayout = calculateOverviewStripLayout(
                viewSize = viewSize,
                contentSize = animatic.storyboard.format.size,
                maxItemsInColumn = maxItemsInColumn,
            )
            val itemSize = stripLayout.itemSize
            val isQuickJumpOpen by rememberUpdatedState(quickJumpOpen)
            val currentSceneIndex = remember(overviewState) {
                { if (isQuickJumpOpen) null else overviewState.currentItem.index.sceneIndex }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(LocalOverviewKeyBindings.current?.invoke(currentSceneIndex) ?: Modifier)
                    .focusRequester(overviewFocusRequester)
                    .onOverviewNavigation(
                        overview = overviewState,
                        isGridMode = isGridMode,
                        gridColumnCount = gridColumnCount,
                        navigableColumns = if (isGridMode) filteredColumns else overviewState.columns,
                        quickJumpOpen = quickJumpOpen,
                        onMoveToSlide = ::moveToSlide,
                        onExitOverview = onExitOverview,
                        onDismiss = onDismiss,
                        visibility = visibility,
                        hasSelection = selectedKeys.isNotEmpty(),
                    ),
            ) {
                if (isGridMode) {
                    val highlightedColumnIndex = if (quickJumpOpen && quickJumpQuery.isNotBlank()) {
                        quickJumpHighlight?.index
                    } else {
                        overviewState.currentColumnIndex
                    }
                    OverviewGridView(
                        storyboard = thumbnailStoryboard,
                        overviewState = overviewState,
                        highlightedColumnIndex = highlightedColumnIndex,
                        quickJumpOpen = quickJumpOpen,
                        quickJumpQuery = quickJumpQuery,
                        columns = filteredColumns,
                        gridColumnCount = gridColumnCount,
                        slideTitle = slideTitle,
                        matchSnippet = matchSnippet,
                        thumbnailFrameIndex = thumbnailFrameIndex,
                        drag = cardDrag,
                        selectedKeys = selectedKeys,
                        // Not `::onSelectionClick`: two references to it are equal even when they hold
                        // different slides, so after an edit the cards would keep the old one.
                        onSelectionClick = { columnIndex, toggles -> onSelectionClick(columnIndex, toggles) },
                        onSelectOrExit = { column ->
                            if (quickJumpOpen && quickJumpQuery.isNotBlank()) {
                                confirmColumnJump(column)
                            } else {
                                val item = column.items[column.currentItemIndex]
                                if (column.index == overviewState.currentColumnIndex) {
                                    onExitOverview(item.index)
                                } else {
                                    moveToSlide(column.index, extends = false)
                                }
                            }
                        },
                    )
                } else {
                    val hState = rememberOverviewSceneScroll(viewSize, itemSize, overviewState)

                    LazyRow(
                        state = hState,
                        modifier = Modifier.fillMaxSize().testTag("easel-overview-strip"),
                    ) {
                        // Keyed by slide index, like the grid view. Explicit keys and content types let
                        // the strip reuse column slots and keep each column when the deck is rebuilt.
                        itemsIndexed(
                            items = overviewState.columns,
                            key = { _, column -> column.index },
                            contentType = { _, _ -> OverviewStripColumnContentType },
                        ) { columnIndex, column ->
                            val isCurrentColumn = columnIndex == overviewState.currentColumnIndex
                            val vState = rememberOverviewStateScroll(stripLayout.rowsVisible, column)

                            // TODO how to keep the user from scrolling to a start or end frame?
                            //  - invisible padding item with different content padding?
                            OverviewLazyColumn(
                                state = vState,
                                storyboard = thumbnailStoryboard,
                                column = column,
                                isVisible = isVisible,
                                useSharedElement = useSharedElement,
                                // Every column starts at the same top, whatever its build count.
                                verticalPaddingDp = stripLayout.verticalPadding,
                                itemSize = itemSize,
                                isCurrentColumn = isCurrentColumn,
                                isInSelection = slideKey(column) in selectedKeys,
                                onSelectionClick = { toggles -> onSelectionClick(columnIndex, toggles) },
                                onClick = { itemIndex, item ->
                                    onClick(
                                        columnIndex = columnIndex,
                                        itemIndex = itemIndex,
                                        item = item
                                    )
                                },
                            )
                        }
                    }

                    HorizontalScrollbar(
                        adapter = rememberScrollbarAdapter(hState),
                        modifier = Modifier.fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberOverviewSceneScroll(
    viewSize: DpSize,
    itemSize: DpSize,
    overview: OverviewState,
): LazyListState {
    val horizontalPaddingDp = (viewSize.width - itemSize.width).coerceAtLeast(0.dp) / 2
    val horizontalScrollOffset = with(LocalDensity.current) { horizontalPaddingDp.toPx() }

    val hIndex = overview.currentColumnIndex
    val hState = rememberLazyListState(hIndex, -horizontalScrollOffset.toInt())
    LaunchedEffect(hIndex, horizontalScrollOffset) {
        if (abs(hState.firstVisibleItemIndex - hIndex) > 6) {
            hState.scrollToItem(hIndex, -horizontalScrollOffset.toInt())
        } else {
            hState.animateScrollToItem(hIndex, -horizontalScrollOffset.toInt())
        }
    }

    return hState
}

// Lazy content types of the Overview strip: columns, faded start and end frames, and build frames.
private const val OverviewStripColumnContentType = "overview-strip-column"
private const val OverviewStartFrameContentType = "overview-start-frame"
private const val OverviewEndFrameContentType = "overview-end-frame"
private const val OverviewBuildFrameContentType = "overview-build-frame"

/** `#03 · Build Step 1 of 2 · Reprise`: the badge of one build frame in the Overview strip. */
internal fun stripBadgeText(sceneIndex: Int, itemIndex: Int, itemCount: Int, slideBadge: String?): String {
    val number = formatOverviewBadgeNumber(sceneIndex)
    val base = if (itemCount > 1) "$number · Build Step ${itemIndex + 1} of $itemCount" else number
    return if (slideBadge != null) "$base · $slideBadge" else base
}

/** Items a strip column renders, including the faded start/end placeholder frames. */
internal fun stripColumnItemCount(column: OverviewState.SceneColumn<*>): Int =
    column.items.size + (if (column.start) 1 else 0) + (if (column.end) 1 else 0)

/** `Slide 3 of 136 · Build Step 1 of 2` status text for the Overview chrome bar. */
internal fun formatOverviewStatus(sceneIndex: Int, slideCount: Int, frameIndex: Int, buildCount: Int): String {
    val slides = "Slide ${sceneIndex + 1} of ${slideCount.coerceAtLeast(1)}"
    return if (buildCount > 1) "$slides · Build Step ${frameIndex + 1} of $buildCount" else slides
}

@Composable
private fun rememberOverviewStateScroll(
    rowsVisible: Int,
    column: OverviewState.SceneColumn<*>,
): LazyListState {
    val vIndex = column.currentItemIndex + if (column.start) 1 else 0
    val vState = rememberLazyListState(stripFirstVisibleIndex(vIndex, rowsVisible))
    LaunchedEffect(vIndex, rowsVisible) {
        val first = vState.firstVisibleItemIndex
        // Scroll only as far as needed to keep the current build fully visible (never clip it).
        if (vIndex < first) {
            vState.animateScrollToItem(vIndex)
        } else if (vIndex > first + rowsVisible - 1) {
            vState.animateScrollToItem(stripFirstVisibleIndex(vIndex, rowsVisible))
        }
    }
    return vState
}

@Composable
context(_: AnimatedVisibilityScope, _: SharedTransitionScope)
private fun OverviewLazyColumn(
    state: LazyListState,
    storyboard: Storyboard,
    column: OverviewState.SceneColumn<*>,
    isVisible: Boolean,
    useSharedElement: Boolean,
    verticalPaddingDp: Dp,
    itemSize: DpSize,
    isCurrentColumn: Boolean,
    isInSelection: Boolean,
    onSelectionClick: (toggles: Boolean) -> Unit,
    onClick: (Int, OverviewState.StateItem<*>) -> Unit,
) {
    // Every build frame of a slide shows the same badge: ask the host once per column and build the
    // badge texts here, not in each item, which recomposes on every frame of its border animation (#235).
    val slideBadge = LocalOverviewSlideBadgeProvider.current?.invoke(column.index)?.trim()?.takeIf { it.isNotEmpty() }
    val stripBadges = remember(column.index, column.items.size, slideBadge) {
        List(column.items.size) { itemIndex -> stripBadgeText(column.index, itemIndex, column.items.size, slideBadge) }
    }
    LazyColumn(
        state = state,
        userScrollEnabled = column.items.size > 1,
        contentPadding = PaddingValues(vertical = verticalPaddingDp),
        modifier = Modifier.fillMaxHeight()
    ) {
        if (column.start) {
            item(key = "start", contentType = OverviewStartFrameContentType) {
                Item(itemSize) {
                    ScenePreview(
                        storyboard = storyboard,
                        scene = column.scene,
                        frame = Frame.Start,
                        modifier = Modifier.alpha(0.5f),
                    )
                }
            }
        }

        itemsIndexed(
            items = column.items,
            key = { _, item -> item.index.frameIndex },
            contentType = { _, _ -> OverviewBuildFrameContentType },
        ) { itemIndex, item ->
            val isCurrentIndex = isCurrentColumn && column.currentItemIndex == itemIndex
            val chrome = currentOverviewChromeStyle()
            val currentColor by animateColorAsState(
                when {
                    isCurrentIndex -> chrome.accent
                    isInSelection -> chrome.accent.copy(alpha = 0.55f)
                    else -> chrome.border
                }
            )

            Item(
                size = itemSize,
                borderColor = currentColor,
                fillColor = if (isInSelection) chrome.selectedFill else Color.Transparent,
                badgeText = stripBadges[itemIndex],
                cardModifier = Modifier
                    .overviewSelectionClicks(enabled = true, onSelect = onSelectionClick)
                    .semantics { selected = isCurrentColumn || isInSelection }
                    .testTag("easel-overview-strip-card-${column.index}-$itemIndex"),
                onClick = { onClick(itemIndex, item) }
            ) {
                ScenePreview(
                    storyboard = storyboard,
                    index = item.index,
                    modifier = when {
                        isCurrentIndex && useSharedElement -> Modifier.sharedElement(rememberSharedContentState(OverviewCurrentItemKey))
                        else -> Modifier
                    }.testTag("easel-overview-strip-item-${column.index}-$itemIndex"),
                    sceneMode = if (isVisible && isCurrentIndex) SceneMode.Story else SceneMode.Preview,
                )
            }
        }

        if (column.end) {
            item(key = "end", contentType = OverviewEndFrameContentType) {
                Item(itemSize) {
                    ScenePreview(
                        storyboard = storyboard,
                        scene = column.scene,
                        frame = Frame.End,
                        modifier = Modifier.alpha(0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun Item(
    size: DpSize,
    borderColor: Color = Color.Transparent,
    fillColor: Color = Color.Transparent,
    badgeText: String? = null,
    cardModifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            // !!! Make sure this padding is set in the default parameter of `toItemSize` !!!
            .padding(4.dp)
            .background(fillColor, RoundedCornerShape(6.dp))
            .border(2.dp, borderColor, RoundedCornerShape(6.dp))
            .padding(4.dp)
    ) {
        content()

        // Cover the scene content with a clickable modifier
        // to disable interaction while in overview.
        Box(
            modifier = Modifier.fillMaxSize()
                .then(cardModifier)
                .pointerHoverIcon(if (onClick != null) PointerIcon.Hand else PointerIcon.Default)
                .clickable(
                    interactionSource = null, indication = null, // disable ripple effect
                    onClick = { onClick?.invoke() }
                )
        )

        if (!badgeText.isNullOrEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badgeText,
                    style = currentOverviewChromeStyle().caption(weight = FontWeight.Medium, color = Color.White),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
context(animatedVisibilityScope: AnimatedVisibilityScope)
private fun Modifier.onOverviewNavigation(
    overview: OverviewState,
    isGridMode: Boolean,
    gridColumnCount: Int,
    navigableColumns: List<OverviewState.SceneColumn<*>>,
    quickJumpOpen: Boolean,
    onMoveToSlide: (columnIndex: Int, extends: Boolean) -> Unit,
    onExitOverview: (Storyboard.Index) -> Unit,
    onDismiss: () -> Unit,
    visibility: OverviewVisibility?,
    hasSelection: Boolean,
): Modifier {
    fun handle(event: KeyEvent): Boolean {
        // The auto-repeats of the Esc press that opened the overview must not close it again.
        if (event.key == Key.Escape && visibility != null) {
            if (event.type == KeyEventType.KeyUp) visibility.escapePressHeld = false
            if (event.type == KeyEventType.KeyDown && visibility.escapePressHeld) return true
        }

        // Disable navigation until enter/exit animation is complete.
        if (animatedVisibilityScope.transition.isRunning) return false

        // Esc toggles: it opens the overview on key-down, so a second Esc closes it (without jumping).
        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
            if (quickJumpOpen) return false
            visibility?.escapePressHeld = true
            // With several slides selected, the first Esc goes back to the current one.
            if (hasSelection && visibility != null) visibility.selection.clear() else onDismiss()
            return true
        }

        if (event.type == KeyEventType.KeyDown) {
            if (quickJumpOpen) return false
            val currentColumnIndex = overview.currentColumnIndex
            if (isGridMode) {
                val pos = navigableColumns.indexOfFirst { it.index == currentColumnIndex }
                when (event.key.toMainKeyboardKey()) {
                    Key.Enter -> {
                        onExitOverview(overview.currentItem.index)
                        return true
                    }

                    Key.DirectionRight -> {
                        if (navigableColumns.isNotEmpty()) {
                            val nextPos = (if (pos < 0) 0 else pos + 1).coerceIn(navigableColumns.indices)
                            onMoveToSlide(navigableColumns[nextPos].index, event.isShiftPressed)
                        }
                        return true
                    }

                    Key.DirectionLeft -> {
                        if (navigableColumns.isNotEmpty()) {
                            val nextPos = (if (pos < 0) 0 else pos - 1).coerceIn(navigableColumns.indices)
                            onMoveToSlide(navigableColumns[nextPos].index, event.isShiftPressed)
                        }
                        return true
                    }

                    Key.DirectionDown -> {
                        if (navigableColumns.isNotEmpty()) {
                            val nextPos = (if (pos < 0) 0 else pos + gridColumnCount).coerceIn(navigableColumns.indices)
                            onMoveToSlide(navigableColumns[nextPos].index, event.isShiftPressed)
                        }
                        return true
                    }

                    Key.DirectionUp -> {
                        if (navigableColumns.isNotEmpty()) {
                            val nextPos = (if (pos < 0) 0 else pos - gridColumnCount).coerceIn(navigableColumns.indices)
                            onMoveToSlide(navigableColumns[nextPos].index, event.isShiftPressed)
                        }
                        return true
                    }

                    else -> return false
                }
            }

            when (event.key.toMainKeyboardKey()) {
                Key.Enter -> {
                    onExitOverview(overview.currentItem.index)
                    return true
                }

                Key.DirectionRight -> {
                    var index = currentColumnIndex + 1
                    while (index < overview.columns.size && overview.columns[index].items.isEmpty()) index += 1
                    onMoveToSlide(index, event.isShiftPressed)
                    return true
                }

                Key.DirectionLeft -> {
                    var index = currentColumnIndex - 1
                    while (index >= 0 && overview.columns[index].items.isEmpty()) index -= 1
                    onMoveToSlide(index, event.isShiftPressed)
                    return true
                }

                Key.DirectionDown -> {
                    val column = overview.columns[currentColumnIndex]
                    if (!event.isShiftPressed) visibility?.selection?.clear()
                    overview.jumpTo(currentColumnIndex, column.currentItemIndex + 1)
                    return true
                }

                Key.DirectionUp -> {
                    val column = overview.columns[currentColumnIndex]
                    if (!event.isShiftPressed) visibility?.selection?.clear()
                    overview.jumpTo(currentColumnIndex, column.currentItemIndex - 1)
                    return true
                }

                else -> return false
            }
        }

        return false
    }

    return requestFocus().onKeyEvent { handle(it) }
}
