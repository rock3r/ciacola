package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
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

/**
 * A searchable list of choices, each with an animated preview tile, in a popup anchored to the
 * picker that opens it. Typing filters ([groupsFor] gets the query), `↑`/`↓` move the highlight,
 * Enter picks the highlighted choice (or the first match of a search), Esc closes. Enter with no
 * search and no highlight keeps the current choice and only closes. The hovered or highlighted
 * choice plays in its [tile] and, through [stagePreview], on stage
 * ([DocumentTimelineController.stagePreview]) once the pointer or the keys rest on it for
 * [STAGE_PREVIEW_SETTLE_MS]; a new choice restarts it from the beginning. The stage preview ends
 * when nothing is highlighted or the popup closes. Picking closes the popup, then calls [onPick]
 * once.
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
    val listState = rememberLazyListState()
    // The choice the keys moved to, and the one under the pointer: the pointer wins while it is there.
    var keyed by remember { mutableStateOf<String?>(null) }
    var hovered by remember { mutableStateOf<String?>(null) }
    val highlighted = choices.firstOrNull { it.key == keyed }
    val active = choices.firstOrNull { it.key == hovered } ?: highlighted

    // The stage preview this browser shows, and whether a choice was picked (its play-on-choose
    // preview then owns the stage).
    val shown = remember { arrayOfNulls<StagePreview>(1) }
    var picked by remember { mutableStateOf(false) }
    if (stagePreview != null) {
        val preview = active?.let { stagePreview(it.value) }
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

    fun move(step: Int) {
        // The arrow keys move between the choices that can be picked, past any disabled one.
        if (choices.isEmpty()) return
        val from = choices.indexOf(highlighted)
        val next = when {
            from >= 0 -> (from + step).coerceIn(0, choices.lastIndex)
            step > 0 -> choices.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
            else -> choices.lastIndex
        }
        keyed = choices[next].key
    }

    fun onKey(ev: KeyEvent): Boolean {
        if (ev.type != KeyEventType.KeyDown) return false
        return when {
            ev.key == Key.DirectionDown -> { move(1); true }
            ev.key == Key.DirectionUp -> { move(-1); true }
            ev.key == Key.Escape -> { onDismiss(); true }
            ev.key.isEnterKey() -> {
                val choice = previewBrowserEnterChoice(choices, highlighted, query)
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
                            // still filters; Enter takes the highlighted choice or the first match.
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
                        keyedKey = highlighted?.key,
                        tagPrefix = tagPrefix,
                        tile = tile,
                        onHover = { key, isHovered -> if (isHovered) hovered = key else if (hovered == key) hovered = null },
                        onFocus = { keyed = it },
                        onPick = ::pick,
                    )
                }
                footer?.invoke()
            }
        }
    }
}

/**
 * The choice Enter takes in a [PreviewBrowserPopup]: the [highlighted] one, else the first match
 * of a non-blank [query]. With no highlight and no search it is `null`, so the current choice stays.
 */
internal fun <T> previewBrowserEnterChoice(
    items: List<PreviewBrowserItem<T>>,
    highlighted: PreviewBrowserItem<T>?,
    query: String,
): PreviewBrowserItem<T>? = highlighted?.takeIf { it.isEnabled } ?: if (query.isNotBlank()) items.firstOrNull { it.isEnabled } else null

@Composable
private fun <T> PreviewList(
    groups: List<PreviewBrowserGroup<T>>,
    listState: LazyListState,
    activeKey: String?,
    keyedKey: String?,
    tagPrefix: String,
    tile: @Composable (PreviewBrowserItem<T>, Boolean) -> Unit,
    onHover: (String, Boolean) -> Unit,
    onFocus: (String) -> Unit,
    onPick: (PreviewBrowserItem<T>) -> Unit,
) {
    // Keep the choice the keys moved to in view (each group adds its header before its items).
    LaunchedEffect(keyedKey, groups) {
        val target = keyedKey ?: return@LaunchedEffect
        var index = 0
        for (group in groups) {
            index++
            val at = group.items.indexOfFirst { it.key == target }
            if (at >= 0) {
                index += at
                val info = listState.layoutInfo
                val fullyVisible = info.visibleItemsInfo.any {
                    it.index == index && it.offset >= 0 && it.offset + it.size <= info.viewportEndOffset
                }
                if (!fullyVisible) listState.animateScrollToItem((index - 1).coerceAtLeast(0))
                return@LaunchedEffect
            }
            index += group.items.size
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = LIST_MAX_HEIGHT).testTag("$tagPrefix-list"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (group in groups) {
            item(key = "header-${group.key}") {
                GroupHeader(text = group.label, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag(group.tag))
            }
            items(group.items, key = { it.key }) { item ->
                PreviewRow(
                    item = item,
                    isActive = item.key == activeKey,
                    tile = tile,
                    onHover = { onHover(item.key, it) },
                    onFocus = { onFocus(item.key) },
                    onClick = { onPick(item) },
                )
            }
        }
    }
}

/**
 * One choice: its preview, name and caption. The preview plays only while the choice is active
 * (hovered, focused, or highlighted with the arrow keys); otherwise it rests on one telling frame.
 */
@Composable
private fun <T> PreviewRow(
    item: PreviewBrowserItem<T>,
    isActive: Boolean,
    tile: @Composable (PreviewBrowserItem<T>, Boolean) -> Unit,
    onHover: (Boolean) -> Unit,
    onFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val latestOnHover by rememberUpdatedState(onHover)
    val latestOnFocus by rememberUpdatedState(onFocus)
    LaunchedEffect(hovered) { latestOnHover(hovered) }
    LaunchedEffect(focused) { if (focused) latestOnFocus() }
    DisposableEffect(Unit) { onDispose { latestOnHover(false) } }
    val enabled = item.isEnabled
    val listStyle = JewelTheme.simpleListItemStyle
    val state = ListItemState(isSelected = item.isCurrent, isActive = item.isCurrent || isActive)
    val background = when {
        item.isCurrent -> listStyle.colors.backgroundFor(state).value
        isActive || focused -> JewelTheme.globalColors.text.normal.copy(alpha = if (JewelTheme.isDark) 0.10f else 0.07f)
        else -> listStyle.colors.backgroundFor(state).value
    }
    val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background, shape)
            .hoverable(interaction, enabled = enabled)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .semantics {
                selected = item.isCurrent
                contentDescription = item.disabledReason?.let { "${item.name}, $it" } ?: item.name
                if (!enabled) disabled()
            }
            .padding(4.dp)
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
            tile(item, enabled && (isActive || hovered || focused))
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
    }
}

/** The tile's size: big enough to read a sample word and see the motion. */
internal val PREVIEW_WIDTH = 160.dp
internal val PREVIEW_HEIGHT = 90.dp
private val BROWSER_WIDTH = 400.dp

/** How faint a disabled choice's preview tile is. */
private const val DISABLED_TILE_ALPHA = 0.4f

/**
 * How long the hovered or highlighted choice must stay the same before the stage plays it: long
 * enough to pass over a row on the way to another, short enough to feel immediate.
 */
internal const val STAGE_PREVIEW_SETTLE_MS = 150L
private val LIST_MAX_HEIGHT = 500.dp
