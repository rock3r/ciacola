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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.ui.FocusPopupWindowOnOpen
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
import org.jetbrains.jewel.ui.theme.simpleListItemStyle

/**
 * The effect browser: every effect a build of the element can use, grouped by kind of effect,
 * filtered as you type, each with a small preview drawn by [DocumentTimelineController.effectPreviewRenderer].
 * Picking one calls [onPick] once and closes the browser.
 *
 * Tags start with [tagPrefix]: `<prefix>-group-<kind>` for the kind segments, `<prefix>-<kind>-<id>`
 * for the entries and `<prefix>-search` for the search field.
 */
@Composable
internal fun EffectBrowserPopup(
    controller: DocumentTimelineController,
    nodeKind: NodeKind?,
    nodeText: String?,
    initialKind: BuildEffectEdits.Kind,
    currentEffect: String?,
    tagPrefix: String,
    rootTag: String,
    horizontalAlignment: Alignment.Horizontal,
    onPick: (BuildEffectEdits.Kind, BuildEffectDeclaration) -> Unit,
    onDismiss: () -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    var kind by remember { mutableStateOf(initialKind) }
    val searchState = rememberSearchTextFieldState(rememberTextFieldState())
    val query = searchState.textFieldState.text.toString()
    val groups = remember(controller.effects, kind, nodeKind, query) {
        EffectCatalog.groups(controller.effects, kind, nodeKind, query)
    }
    val searchFocus = remember { FocusRequester() }

    fun pick(entry: EffectCatalogEntry) {
        onDismiss()
        onPick(entry.kind, entry.declaration)
    }

    PopupContainer(
        onDismissRequest = { onDismiss() },
        horizontalAlignment = horizontalAlignment,
        popupProperties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true),
        modifier = Modifier.width(BROWSER_WIDTH).testTag(rootTag),
    ) {
        FocusPopupWindowOnOpen(onFirstFocus = { runCatching { searchFocus.requestFocus() } }) {
            Column(
                modifier = Modifier.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SegmentedControl(
                    buttonStyle = rememberCompactSegmentedStyle(),
                    buttons = BuildEffectEdits.Kind.entries.map { option ->
                        SegmentedControlButtonData(
                            selected = option == kind,
                            content = { _ ->
                                Text(
                                    option.name,
                                    style = studioLabelStyle(),
                                    modifier = Modifier.testTag("$tagPrefix-group-${option.name.lowercase()}"),
                                )
                            },
                            onSelect = { kind = option },
                        )
                    },
                )
                // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
                NoTouchSelectionHandles {
                    SearchTextField(
                        state = searchState,
                        placeholder = { Text("Search effects", style = studioLabelStyle()) },
                        undecorated = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocus)
                            // Enter in the field takes the first match, as in Quick Jump.
                            .onPreviewKeyEvent { ev ->
                                val enter = ev.key.isEnterKey()
                                if (ev.type == KeyEventType.KeyDown && enter) {
                                    groups.firstOrNull()?.entries?.firstOrNull()?.let(::pick)
                                    true
                                } else {
                                    false
                                }
                            }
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
                        Text(
                            if (query.isBlank()) "No ${kind.name.lowercase()} effects for this element" else "No effects match “${query.trim()}”",
                            style = studioLabelStyle(),
                            color = JewelTheme.globalColors.text.info,
                        )
                        if (query.isNotBlank()) {
                            Link("Clear search", onClick = { searchState.textFieldState.clearText() })
                        }
                    }
                } else {
                    EffectList(controller, groups, nodeKind, nodeText, currentEffect, initialKind, tagPrefix, ::pick)
                }
                footer?.invoke()
            }
        }
    }
}

@Composable
private fun EffectList(
    controller: DocumentTimelineController,
    groups: List<EffectCatalogGroup>,
    nodeKind: NodeKind?,
    nodeText: String?,
    currentEffect: String?,
    currentKind: BuildEffectEdits.Kind,
    tagPrefix: String,
    onPick: (EffectCatalogEntry) -> Unit,
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = LIST_MAX_HEIGHT).testTag("$tagPrefix-list"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (group in groups) {
            item(key = "header-${group.category.key}") {
                GroupHeader(
                    text = group.category.label,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("$tagPrefix-category-${group.category.key}"),
                )
            }
            items(group.entries, key = { "${it.kind}-${it.declaration.id}" }) { entry ->
                EffectRow(
                    controller = controller,
                    entry = entry,
                    request = remember(entry, nodeKind, nodeText) { EffectCatalog.previewRequest(entry, nodeKind, nodeText) },
                    isCurrent = entry.kind == currentKind && entry.declaration.id == currentEffect,
                    tag = "$tagPrefix-${entry.kind.name.lowercase()}-${entry.declaration.id}",
                    onClick = { onPick(entry) },
                )
            }
        }
    }
}

/**
 * One entry: its preview, name and caption. The preview plays only while the row is hovered or
 * focused; otherwise it rests on one telling frame.
 */
@Composable
private fun EffectRow(
    controller: DocumentTimelineController,
    entry: EffectCatalogEntry,
    request: EffectPreviewRequest,
    isCurrent: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val listStyle = JewelTheme.simpleListItemStyle
    val state = ListItemState(isSelected = isCurrent, isActive = isCurrent || hovered || focused)
    val background = when {
        isCurrent -> listStyle.colors.backgroundFor(state).value
        hovered || focused -> JewelTheme.globalColors.text.normal.copy(alpha = if (JewelTheme.isDark) 0.08f else 0.06f)
        else -> listStyle.colors.backgroundFor(state).value
    }
    val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background, shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .semantics {
                selected = isCurrent
                contentDescription = "${entry.name}, ${entry.category.label}"
            }
            .padding(4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        EffectPreviewTile(controller.effectPreviewRenderer, request, playing = hovered || focused)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.name, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entry.caption,
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A 16:9 preview, or a plain placeholder when nothing can draw one. */
@Composable
private fun EffectPreviewTile(renderer: EffectPreviewRenderer?, request: EffectPreviewRequest, playing: Boolean) {
    val shape = RoundedCornerShape(3.dp)
    val outline = JewelTheme.globalColors.borders.normal
    Box(
        modifier = Modifier
            .size(PREVIEW_WIDTH, PREVIEW_HEIGHT)
            .clip(shape)
            .border(1.dp, outline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (renderer != null && request.subject != EffectPreviewSubject.None) {
            renderer.Preview(request, playing, Modifier.size(PREVIEW_WIDTH, PREVIEW_HEIGHT))
        } else {
            Text(
                if (request.subject == EffectPreviewSubject.None) "No preview" else "Aa",
                style = studioCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
            )
        }
    }
}

private val BROWSER_WIDTH = 340.dp
private val LIST_MAX_HEIGHT = 440.dp
private val PREVIEW_WIDTH = 96.dp
private val PREVIEW_HEIGHT = 54.dp
