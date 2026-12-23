package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.RefocusClearedSearch
import dev.sebastiano.ciacola.ui.StudioMotion
import dev.sebastiano.ciacola.ui.StudioMotionValues
import dev.sebastiano.ciacola.ui.studioScrollToItem
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.simpleListItemStyle

/**
 * One choice of a [PreviewBrowserPopup]: [value] with its name, caption and test [tag]. A choice
 * with a [disabledReason] is shown greyed out with the reason as its secondary line: it cannot be
 * picked, highlighted or previewed.
 */
@Immutable
internal data class PreviewBrowserItem<T>(
    val value: T,
    val key: String,
    val name: String,
    val caption: String,
    val tag: String,
    val isCurrent: Boolean,
    val disabledReason: String? = null,
) {
    val isEnabled: Boolean get() = disabledReason == null
}

/** A titled group of [PreviewBrowserItem]s. */
@Immutable
internal data class PreviewBrowserGroup<T>(val key: String, val label: String, val tag: String, val items: List<PreviewBrowserItem<T>>)

/** The row the pointer or the keys moved to, and the search it was moved in. */
@Immutable
private data class PinnedRow(val key: String, val query: String)

/**
 * A searchable list of choices, each with an animated preview tile, in a popup anchored to the
 * picker that opens it. One row is active: it is highlighted, its tile plays, and Enter applies it.
 * The list opens scrolled to the current choice, with that row active. The pointer and `↑`/`↓`
 * both move the active row. Typing filters ([groupsFor] gets the query) and makes the first match
 * active. Esc closes. Once the pointer or the keys moved the active row and it stays the same for
 * [STAGE_PREVIEW_SETTLE_MS], it also plays on stage through [stagePreview]
 * ([DocumentTimelineController.stagePreview]); a new row restarts it from the beginning. The stage
 * preview ends when the popup closes. Picking closes the popup, then calls [onPick] once.
 */
@Composable
internal fun <T> PreviewBrowserPopup(
    controller: DocumentTimelineController,
    rootTag: String,
    tagPrefix: String,
    horizontalAlignment: Alignment.Horizontal,
    groupsFor: (query: String) -> List<PreviewBrowserGroup<T>>,
    emptyText: (query: String) -> String,
    tile: @Composable (item: PreviewBrowserItem<T>, playing: Boolean) -> Unit,
    stagePreview: ((T) -> StagePreview?)?,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    searchPlaceholder: String,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState())
    val query = searchState.textFieldState.text.toString()
    val groups = groupsFor(query)
    val items = remember(groups) { groups.flatMap { it.items } }
    val choices = remember(items) { items.filter { it.isEnabled } }
    val searchFocus = remember { FocusRequester() }
    // The list opens with the current choice in view, one row below its top.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = remember { previewListOpeningIndex(groups) })
    val scope = rememberCoroutineScope()
    // The list follows the keys and the search with StudioMotion.Layout; it jumps with Reduce motion on.
    val motion = LocalStudioMotion.current
    // The one active row. The pointer and the keys pin it; a new search drops the pin.
    var pinned by remember { mutableStateOf<PinnedRow?>(null) }
    val active = previewBrowserActiveChoice(choices, pinned?.takeIf { it.query == query }?.key, query)
    // The stage shows the deck until the pointer or the keys move the active row.
    var moved by remember { mutableStateOf(false) }
    // A new search can make a row active that is out of view (the first match): scroll to it, so
    // Enter never applies a row the list does not show.
    // The list already opens on the active row, so only later query changes need a reveal. The
    // flag is one-shot: clearing a search back to the opening query must still reveal the row.
    val opening = remember { booleanArrayOf(true) }
    LaunchedEffect(query) {
        // A pin belongs to the search it was made in. Drop it for good once the search changes, so
        // going back to that search makes its first match active, not the old pin. (Until this
        // runs, the query check above already ignores the old pin.)
        if (pinned?.query != query) pinned = null
        if (opening[0]) {
            opening[0] = false
            return@LaunchedEffect
        }
        val key = active?.key ?: return@LaunchedEffect
        val count = groups.size + items.size
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == count }
        listState.reveal(groups, key, motion)
    }

    RefocusClearedSearch(query, searchFocus)

    // The stage preview this browser shows, and whether a choice was picked (its play-on-choose
    // preview then owns the stage).
    val shown = remember { arrayOfNulls<StagePreview>(1) }
    var picked by remember { mutableStateOf(false) }
    if (stagePreview != null) {
        val preview = if (moved) active?.let { stagePreview(it.value) } else null
        LaunchedEffect(preview) {
            if (preview == shown[0]) return@LaunchedEffect
            // Wait for the pointer (or the arrow keys) to settle, so the rows it only crosses do
            // not start, and the gap between two rows does not end the preview.
            delay(STAGE_PREVIEW_SETTLE_MS)
            if (picked) return@LaunchedEffect
            if (controller.stagePreview == shown[0] || controller.stagePreview?.once == true) {
                controller.stagePreview = preview
                shown[0] = preview
            }
        }
        DisposableEffect(Unit) {
            // A preview chosen meanwhile (play-on-choose) is not this one: leave it playing.
            onDispose { if (shown[0] != null && controller.stagePreview == shown[0]) controller.stagePreview = null }
        }
    }

    fun pick(item: PreviewBrowserItem<T>) {
        if (!item.isEnabled) return
        picked = true
        onDismiss()
        onPick(item.value)
    }

    // The list's pointer handler keeps the first `activate` it was given, so read the search and
    // the choices as they are now, not as they were when that handler started.
    val currentQuery by rememberUpdatedState(query)
    val currentChoices by rememberUpdatedState(choices)
    val escapeLatch = remember { EscapeHoldLatch() }

    fun activate(key: String) {
        if (currentChoices.none { it.key == key }) return
        pinned = PinnedRow(key, currentQuery)
        moved = true
    }

    fun move(step: Int) {
        // The arrow keys move between the choices that can be picked, past any disabled one.
        if (choices.isEmpty()) return
        val from = choices.indexOf(active)
        val next = when {
            from >= 0 -> (from + step).coerceIn(0, choices.lastIndex)
            step > 0 -> 0
            else -> choices.lastIndex
        }
        val key = choices[next].key
        activate(key)
        scope.launch { listState.reveal(groups, key, motion) }
    }

    fun onKey(ev: KeyEvent): Boolean {
        // One physical Esc press runs one step, however long it is held (#513).
        if (escapeLatch.isHeldRepeat(ev)) return true
        if (ev.type != KeyEventType.KeyDown) return false
        return when {
            ev.key == Key.DirectionDown -> { move(1); true }
            ev.key == Key.DirectionUp -> { move(-1); true }
            // The first Esc clears the search, the next closes the browser on its key-up (#513).
            ev.key == Key.Escape -> {
                if (query.isNotEmpty()) {
                    searchState.textFieldState.clearText()
                    escapeLatch.latch()
                } else {
                    escapeLatch.latch(onRelease = { onDismiss() })
                }
                true
            }
            ev.key.isEnterKey() -> {
                val choice = previewBrowserEnterChoice(choices, active, query)
                if (choice != null) pick(choice) else onDismiss()
                true
            }
            else -> false
        }
    }

    PopupContainer(
        onDismissRequest = { onDismiss() },
        horizontalAlignment = horizontalAlignment,
        popupProperties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true),
        modifier = Modifier.width(BROWSER_WIDTH).testTag(rootTag),
    ) {
        FocusPopupWindowOnOpen(onFirstFocus = { runCatching { searchFocus.requestFocus() } }) {
            Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header?.invoke()
                // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
                NoTouchSelectionHandles {
                    SearchTextField(
                        state = searchState,
                        placeholder = { Text(searchPlaceholder, style = studioLabelStyle()) },
                        undecorated = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocus)
                            // The field keeps the focus while ↑/↓ move through the list, so typing
                            // still filters; Enter applies the active row.
                            .onPreviewKeyEvent(::onKey)
                            .studioTextInputFocus()
                            .testTag("$tagPrefix-search"),
                    )
                }
                if (groups.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("$tagPrefix-no-results"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(emptyText(query), style = studioLabelStyle(), color = JewelTheme.globalColors.text.info)
                        if (query.isNotBlank()) {
                            Link("Clear search", onClick = { searchState.textFieldState.clearText() })
                        }
                    }
                } else {
                    PreviewList(
                        groups = groups,
                        listState = listState,
                        activeKey = active?.key,
                        tagPrefix = tagPrefix,
                        tile = tile,
                        onPoint = ::activate,
                        onPick = ::pick,
                    )
                }
                footer?.invoke()
            }
        }
    }
}

/**
 * The active row of a [PreviewBrowserPopup]: the [pinnedKey] row (where the pointer or the keys
 * moved), else the first match of a non-blank [query], else the current choice. Only a choice that
 * can be picked is ever active.
 */
internal fun <T> previewBrowserActiveChoice(
    choices: List<PreviewBrowserItem<T>>,
    pinnedKey: String?,
    query: String,
): PreviewBrowserItem<T>? {
    val enabled = choices.filter { it.isEnabled }
    return enabled.firstOrNull { it.key == pinnedKey }
        ?: if (query.isNotBlank()) enabled.firstOrNull() else enabled.firstOrNull { it.isCurrent }
}

/**
 * The choice Enter takes in a [PreviewBrowserPopup]: the [highlighted] one, else the first match
 * of a non-blank [query]. With no highlight and no search it is `null`, so the browser only closes.
 */
internal fun <T> previewBrowserEnterChoice(
    items: List<PreviewBrowserItem<T>>,
    highlighted: PreviewBrowserItem<T>?,
    query: String,
): PreviewBrowserItem<T>? = highlighted?.takeIf { it.isEnabled } ?: if (query.isNotBlank()) items.firstOrNull { it.isEnabled } else null

/**
 * The first list item a browser of [groups] shows when it opens: the row above the current choice
 * (or its group's header), so the current choice is in view with one row of context.
 */
internal fun <T> previewListOpeningIndex(groups: List<PreviewBrowserGroup<T>>): Int {
    val index = previewListIndexOf(groups) { it.isCurrent } ?: return 0
    return (index - 1).coerceAtLeast(0)
}

/** The index in the lazy list (each group adds its header before its items) of the first item that matches. */
private fun <T> previewListIndexOf(groups: List<PreviewBrowserGroup<T>>, matches: (PreviewBrowserItem<T>) -> Boolean): Int? {
    var index = 0
    for (group in groups) {
        index++
        val at = group.items.indexOfFirst(matches)
        if (at >= 0) return index + at
        index += group.items.size
    }
    return null
}

/** Scrolls the least distance that shows the whole row [key]. */
private suspend fun <T> LazyListState.reveal(groups: List<PreviewBrowserGroup<T>>, key: String, motion: StudioMotionValues) {
    val index = previewListIndexOf(groups) { it.key == key } ?: return
    val info = layoutInfo
    val shown = info.visibleItemsInfo.firstOrNull { it.index == index }
    when {
        shown == null -> studioScrollToItem((index - 1).coerceAtLeast(0), motion)
        shown.offset < info.viewportStartOffset -> animateScrollBy((shown.offset - info.viewportStartOffset).toFloat(), motion.layout)
        shown.offset + shown.size > info.viewportEndOffset ->
            animateScrollBy((shown.offset + shown.size - info.viewportEndOffset).toFloat(), motion.layout)
    }
}

/**
 * The list's height: as many whole items as fit in [LIST_MAX_HEIGHT] from [first] on (or, near
 * the end, before it), so the list never ends on a cut row when it opens.
 */
private fun <T> Density.previewListHeight(groups: List<PreviewBrowserGroup<T>>, first: Int): Dp {
    val heights = groups.flatMap { group -> listOf(HEADER_HEIGHT.roundToPx()) + group.items.map { ROW_HEIGHT.roundToPx() } }
    if (heights.isEmpty()) return 0.dp
    val gap = ROW_GAP.roundToPx()
    val max = LIST_MAX_HEIGHT.roundToPx()
    var total = 0
    fun fits(i: Int) = total + (if (total > 0) gap else 0) + heights[i] <= max
    fun add(i: Int) { total += (if (total > 0) gap else 0) + heights[i] }
    val start = first.coerceIn(0, heights.lastIndex)
    var i = start
    while (i <= heights.lastIndex && fits(i)) add(i++)
    if (i > heights.lastIndex) {
        var j = start - 1
        while (j >= 0 && fits(j)) add(j--)
    }
    // A single item taller than the list still shows (cut), rather than an empty list.
    return (if (total > 0) total else max).toDp()
}

@Composable
private fun <T> PreviewList(
    groups: List<PreviewBrowserGroup<T>>,
    listState: LazyListState,
    activeKey: String?,
    tagPrefix: String,
    tile: @Composable (PreviewBrowserItem<T>, Boolean) -> Unit,
    onPoint: (String) -> Unit,
    onPick: (PreviewBrowserItem<T>) -> Unit,
) {
    val density = LocalDensity.current
    val height = remember(groups, density) {
        val first = Snapshot.withoutReadObservation { listState.firstVisibleItemIndex }
        density.previewListHeight(groups, first)
    }
    val latestOnPoint by rememberUpdatedState(onPoint)
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = height)
            // The row under the pointer becomes active only when the pointer itself moves: rows
            // that scroll under a pointer at rest (after an arrow key) do not take over.
            .pointerInput(listState) {
                var last: Offset? = null
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Exit) last = null
                        if (event.type != PointerEventType.Move && event.type != PointerEventType.Enter) continue
                        val position = event.changes.firstOrNull()?.position ?: continue
                        if (position == last) continue
                        last = position
                        val y = position.y.toInt()
                        val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
                        (row?.key as? String)?.let { latestOnPoint(it) }
                    }
                }
            }
            .testTag("$tagPrefix-list"),
        verticalArrangement = Arrangement.spacedBy(ROW_GAP),
    ) {
        for (group in groups) {
            // Content types keep header slots and row slots apart when the list scrolls (#235).
            item(key = "header-${group.key}", contentType = PreviewHeaderContentType) {
                Box(Modifier.fillMaxWidth().height(HEADER_HEIGHT), contentAlignment = Alignment.BottomStart) {
                    GroupHeader(text = group.label, modifier = Modifier.fillMaxWidth().semantics { heading() }.testTag(group.tag))
                }
            }
            items(group.items, key = { it.key }, contentType = { PreviewRowContentType }) { item ->
                PreviewRow(
                    item = item,
                    isActive = item.key == activeKey,
                    tile = tile,
                    onFocus = { onPoint(item.key) },
                    onClick = { onPick(item) },
                )
            }
        }
    }
}

private const val PreviewHeaderContentType = "preview-group-header"
private const val PreviewRowContentType = "preview-row"

/**
 * One choice: its preview, name and caption. Only the active row is highlighted, and only its
 * preview plays; every other preview rests on one readable frame. The current choice carries a
 * check mark.
 */
@Composable
private fun <T> PreviewRow(
    item: PreviewBrowserItem<T>,
    isActive: Boolean,
    tile: @Composable (PreviewBrowserItem<T>, Boolean) -> Unit,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val latestOnFocus by rememberUpdatedState(onFocus)
    LaunchedEffect(focused) { if (focused) latestOnFocus() }
    val enabled = item.isEnabled
    val listStyle = JewelTheme.simpleListItemStyle
    val state = ListItemState(isSelected = isActive, isActive = isActive)
    val background = listStyle.colors.backgroundFor(state).value
    val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .clip(shape)
            .background(background, shape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .semantics {
                // The active row is the selected option: the one Enter applies.
                selected = isActive
                val name = if (item.isCurrent) "${item.name}, current" else item.name
                contentDescription = item.disabledReason?.let { "$name, $it" } ?: name
                if (!enabled) disabled()
            }
            .padding(ROW_PADDING)
            .testTag(item.tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val tileShape = RoundedCornerShape(4.dp)
        Box(
            modifier = Modifier
                .size(PREVIEW_WIDTH, PREVIEW_HEIGHT)
                .clip(tileShape)
                .border(1.dp, JewelTheme.globalColors.borders.normal, tileShape)
                .alpha(if (enabled) 1f else DISABLED_TILE_ALPHA),
            contentAlignment = Alignment.Center,
        ) {
            // A disabled choice rests on its still frame: it never plays.
            tile(item, enabled && isActive)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                item.name,
                style = studioLabelStyle(),
                color = if (enabled) Color.Unspecified else JewelTheme.globalColors.text.disabled,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val secondary = item.disabledReason ?: item.caption
            if (secondary.isNotEmpty()) {
                Text(
                    secondary,
                    style = studioCaptionStyle(),
                    color = JewelTheme.globalColors.text.info,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (item.isCurrent) {
            Icon(AllIconsKeys.Actions.Checked, contentDescription = null, modifier = Modifier.testTag("${item.tag}-current"))
        }
    }
}

/** The tile's size: small enough for about six rows, big enough to read the sample word. */
internal val PREVIEW_WIDTH = 112.dp
internal val PREVIEW_HEIGHT = 63.dp
private val ROW_PADDING = 4.dp
private val ROW_HEIGHT = PREVIEW_HEIGHT + ROW_PADDING * 2
private val ROW_GAP = 2.dp
private val HEADER_HEIGHT = 28.dp
private val BROWSER_WIDTH = 400.dp

/** How faint a disabled choice's preview tile is. */
private const val DISABLED_TILE_ALPHA = 0.4f

/**
 * How long the active choice must stay the same before the stage plays it: long enough to pass
 * over a row on the way to another, short enough to feel immediate.
 */
internal const val STAGE_PREVIEW_SETTLE_MS = StudioMotion.HoverIntentMs
private val LIST_MAX_HEIGHT = 500.dp
