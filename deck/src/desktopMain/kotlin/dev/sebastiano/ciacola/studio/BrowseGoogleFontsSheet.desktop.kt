package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFonts
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFontsCategory
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFontsFilter
import dev.sebastiano.ciacola.core.fonts.sheets.BrowseFontsRow
import dev.sebastiano.ciacola.ui.GoogleFontPreviewRow
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.LocalGoogleFontPreviews
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.RefocusClearedSearch
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.onPointerMoved
import dev.sebastiano.ciacola.ui.rememberGoogleFontsOffline
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.ListItemState
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState
import org.jetbrains.jewel.ui.theme.simpleListItemStyle

/** Size of the Browse Google Fonts sheet's window, title bar included. */
internal val BrowseGoogleFontsSheetSize = DpSize(560.dp, 640.dp)

/**
 * The Browse Google Fonts sheet (#39): a search field, a category strip, a `Filter ▾` popover and a
 * flat list of families drawn in their own font. A row shows `In deck` when the deck already has
 * the family. The row under the pointer, or the one the arrow keys reach, shows `Pair…` (which opens
 * Pair Fonts with that family locked) and `Add` (which embeds it and, from a font picker, sets the
 * picker to it, in one undo step). `Add` reads `Add files` for a family that the deck declares without files
 * that load, and `Use` for one that only sets the picker. `Enter` adds the active row, once the list shows the matches of
 * the typed text. The first `Esc` clears the search; the next closes the sheet.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BrowseGoogleFontsSheet(sheets: StudioFontSheets, request: FontSheetRequest.Browse) {
    val target = request.target
    val searchState = rememberSearchTextFieldState(rememberTextFieldState())
    val query = searchState.textFieldState.text.toString()
    var category by remember { mutableStateOf(BrowseFontsCategory.All) }
    var variableOnly by remember { mutableStateOf(false) }
    var multiAxis by remember { mutableStateOf(false) }
    val filter = BrowseFontsFilter(query, category, variableOnly, multiAxis)
    val declared = DeckFontFamilyChoices.declaredFamilies(sheets.store.document.fonts)
    val files = rememberDeckFontFiles(sheets)
    var rows by remember { mutableStateOf<List<BrowseFontsRow>?>(null) }
    // The search that [rows] answers: until a new one is done, the list still shows the rows of the one before.
    var rowsFilter by remember { mutableStateOf<BrowseFontsFilter?>(null) }
    var downloaded by remember { mutableStateOf(emptySet<String>()) }
    var work by remember { mutableStateOf<FontSheetWork>(FontSheetWork.Idle) }
    // The row that Try again adds: the active row can change while the message shows.
    var lastAdded by remember { mutableStateOf<BrowseFontsRow?>(null) }
    var active by remember { mutableIntStateOf(0) }
    var hovered by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    val escapeLatch = remember { EscapeHoldLatch() }
    val source = sheets.source

    val failure = work as? FontSheetWork.Failed
    val offline = rememberGoogleFontsOffline(source, failure, failedOffline = failure?.offline == true)
    // The first preview should not wait for the HTTP client, so it is built now, off the UI thread.
    LaunchedEffect(source) { withContext(Dispatchers.IO) { source?.previews?.warmUp() } }
    LaunchedEffect(filter, declared) {
        // The first search loads the catalog, so it runs off the UI thread.
        val found = withContext(Dispatchers.Default) { BrowseFonts.search(sheets.pairing.catalog, filter, declared) }
        rows = found
        rowsFilter = filter
        active = 0
        listState.scrollToItem(0)
        downloaded = withContext(Dispatchers.IO) {
            found.filter { source?.isDownloaded(it.family) == true }.map { it.family.slug }.toSet()
        }
    }
    LaunchedEffect(Unit) { runCatching { searchFocus.requestFocus() } }
    RefocusClearedSearch(query, searchFocus)

    val list = rows.orEmpty()
    val busy = work is FontSheetWork.Working
    // The deck names the family, but a file of it is missing, or it is a font of this computer only.
    fun needsFiles(row: BrowseFontsRow) = row.inDeck && files.needsFiles(row.family.family)
    fun addLabel(row: BrowseFontsRow): String? = when {
        !row.inDeck -> "Add"
        needsFiles(row) -> "Add files"
        target.apply != null -> "Use"
        else -> null
    }
    // Already downloaded, or one of the families that come with Ciacola.
    fun isOnThisComputer(row: BrowseFontsRow) = row.family.slug in downloaded || bundledFaces(row.family.family).isNotEmpty()
    fun canAdd(row: BrowseFontsRow): Boolean = !busy && addLabel(row) != null &&
        ((row.inDeck && !needsFiles(row)) || !offline || isOnThisComputer(row))

    fun add(row: BrowseFontsRow) {
        if (!canAdd(row)) return
        lastAdded = row
        scope.launch {
            val added = sheets.runSheetWork(row.family.family, "Could not add ${row.family.family}", { work = it }) { progress ->
                sheets.addFamily(row.family, target, progress, files)
            }
            if (added) sheets.close()
        }
    }

    fun pair(row: BrowseFontsRow) =
        sheets.pairFrom(target, BrowseFonts.pairRoleFor(row.family, target.pairRole), row.family.family)

    fun onKey(event: KeyEvent): Boolean {
        if (escapeLatch.isHeldRepeat(event)) return true
        if (event.type != KeyEventType.KeyDown) return false
        return when {
            event.key == Key.DirectionDown -> { active = (active + 1).coerceAtMost(list.lastIndex.coerceAtLeast(0)); scope.launch { listState.animateScrollToItem((active - 2).coerceAtLeast(0)) }; true }
            event.key == Key.DirectionUp -> { active = (active - 1).coerceAtLeast(0); scope.launch { listState.animateScrollToItem((active - 2).coerceAtLeast(0)) }; true }
            event.key == Key.Escape && query.isNotEmpty() -> { searchState.textFieldState.clearText(); escapeLatch.latch(); true }
            event.key.isEnterKey() -> {
                // The typed text can be newer than this composition, so it is read from the field.
                val typed = filter.copy(text = searchState.textFieldState.text.toString())
                if (rowsFilter == typed) rows?.getOrNull(active)?.let(::add)
                true
            }
            else -> false
        }
    }

    StudioSettingsDialog(
        title = FontSheetTags.BROWSE_TITLE,
        subtitle = null,
        size = BrowseGoogleFontsSheetSize,
        testTag = FontSheetTags.BROWSE,
        closeTestTag = FontSheetTags.BROWSE_CLOSE,
        onClose = sheets::close,
        onEscape = { if (query.isNotEmpty()) searchState.textFieldState.clearText() else sheets.close() },
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NoTouchSelectionHandles {
                SearchTextField(
                    state = searchState,
                    placeholder = { Text("Search Google Fonts", style = inspectorBodyStyle()) },
                    undecorated = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocus)
                        .onPreviewKeyEvent(::onKey)
                        .trackAuthoringTextInputFocus()
                        .testTag(FontSheetTags.BROWSE_SEARCH),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InspectorChoiceControl(
                    options = BrowseFontsCategory.entries,
                    selected = category,
                    label = { it.label },
                    onSelect = { category = it },
                    enabled = true,
                    controlTag = FontSheetTags.BROWSE_CATEGORY,
                    tag = { "${FontSheetTags.BROWSE_CATEGORY}-${it.name.lowercase()}" },
                    tagSegmentsForWindowTests = true,
                    textStyle = inspectorBodyStyle(),
                    modifier = Modifier.weight(1f),
                )
                val count = filter.activeFilterCount
                SheetPopoverButton(label = if (count == 0) "Filter" else "Filter ($count)", tag = FontSheetTags.BROWSE_FILTER) {
                    CheckboxRow(
                        text = "Variable fonts only",
                        checked = variableOnly,
                        onCheckedChange = { variableOnly = it },
                        modifier = Modifier.testTag(FontSheetTags.BROWSE_VARIABLE_ONLY),
                    )
                    CheckboxRow(
                        text = "Multi-axis",
                        checked = multiAxis,
                        onCheckedChange = { multiAxis = it },
                        modifier = Modifier.testTag(FontSheetTags.BROWSE_MULTI_AXIS),
                    )
                }
            }
            // The row under the pointer becomes active only when the pointer itself moves. New results, or
            // rows that scroll past a pointer at rest, leave the active row to the search and the arrow keys.
            val pointerActivates = Modifier.onPointerMoved(listState) { position ->
                val y = position.y.toInt()
                listState.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.let { active = it.index }
            }
            Box(Modifier.weight(1f).fillMaxWidth().then(pointerActivates)) {
                when {
                    rows == null -> InfoLine("Loading the Google Fonts catalog…", FontSheetTags.BROWSE_EMPTY)
                    list.isEmpty() -> InfoLine(emptyText(filter), FontSheetTags.BROWSE_EMPTY)
                    else -> CompositionLocalProvider(LocalGoogleFontPreviews provides source?.previews) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().testTag(FontSheetTags.BROWSE_LIST),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(list, key = { _, row -> row.family.slug }) { index, row ->
                                val showActions = index == active || hovered == row.family.slug
                                BrowseRow(
                                    row = row,
                                    isActive = index == active,
                                    showActions = showActions,
                                    addLabel = addLabel(row),
                                    canAdd = canAdd(row),
                                    canPair = !busy,
                                    needsFiles = needsFiles(row),
                                    needsDownload = offline && (!row.inDeck || needsFiles(row)) && !isOnThisComputer(row),
                                    onHover = { hovered = it },
                                    onClick = { active = index },
                                    onAdd = { add(row) },
                                    onPair = { pair(row) },
                                )
                            }
                        }
                    }
                }
            }
            FontSheetStatusStrip(
                work = work,
                offline = offline,
                offlineText = "This computer is offline. You can add only the families that come with Ciacola or that Studio already downloaded.",
                tag = FontSheetTags.BROWSE_STATUS,
                onRetry = { lastAdded?.let(::add) },
            )
            Text(
                if (list.size >= BrowseFonts.RESULT_LIMIT) {
                    "Showing the ${BrowseFonts.RESULT_LIMIT} most popular matches. A family you add is copied into the deck with its license."
                } else {
                    "A family you add is copied into the deck with its license."
                },
                style = inspectorCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
            )
        }
    }
}

private fun emptyText(filter: BrowseFontsFilter): String = when {
    filter.text.isNotBlank() -> "No Google Fonts family matches “${filter.text.trim()}”."
    else -> "No Google Fonts family matches these filters."
}

/** One family: its name in its own font, its caption, `In deck`, and `Pair…` and `Add` while it is hot. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BrowseRow(
    row: BrowseFontsRow,
    isActive: Boolean,
    showActions: Boolean,
    addLabel: String?,
    canAdd: Boolean,
    canPair: Boolean,
    needsFiles: Boolean,
    needsDownload: Boolean,
    onHover: (String?) -> Unit,
    onClick: () -> Unit,
    onAdd: () -> Unit,
    onPair: () -> Unit,
) {
    val family = row.family
    val listStyle = JewelTheme.simpleListItemStyle
    val state = ListItemState(isSelected = isActive, isActive = isActive)
    val shape = RoundedCornerShape(listStyle.metrics.selectionBackgroundCornerSize)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(listStyle.colors.backgroundFor(state).value, shape)
            // The search field keeps the keyboard, so Esc, the arrows and Enter still work after a click.
            .focusProperties { canFocus = false }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .onPointerEvent(PointerEventType.Enter) { onHover(family.slug) }
            .onPointerEvent(PointerEventType.Exit) { onHover(null) }
            .semantics {
                selected = isActive
                contentDescription = when {
                    needsFiles -> "${family.family}, in deck, needs font files"
                    row.inDeck -> "${family.family}, in deck"
                    else -> family.family
                }
            }
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag(FontSheetTags.BROWSE_ROW + family.slug),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            GoogleFontPreviewRow(family, textStyle = inspectorBodyStyle())
            val caption = if (needsDownload) "Needs a download" else BrowseFonts.caption(family)
            if (caption.isNotEmpty()) {
                Text(caption, style = inspectorCaptionStyle(), color = JewelTheme.globalColors.text.info, maxLines = 1)
            }
        }
        if (row.inDeck) {
            Text(
                "In deck",
                style = inspectorCaptionStyle(),
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.testTag("${FontSheetTags.BROWSE_ROW}${family.slug}-in-deck"),
            )
        }
        if (showActions) {
            OutlinedButton(
                onClick = onPair,
                enabled = canPair,
                // Only the active row's actions take Tab, so a keyboard user reaches Pair… and Add
                // without stepping through every row.
                modifier = Modifier.focusProperties { canFocus = isActive }.testTag("${FontSheetTags.BROWSE_ROW}${family.slug}-pair"),
            ) { Text("Pair…", style = inspectorBodyStyle()) }
            if (addLabel != null) {
                OutlinedButton(
                    onClick = onAdd,
                    enabled = canAdd,
                    modifier = Modifier.focusProperties { canFocus = isActive }.testTag("${FontSheetTags.BROWSE_ROW}${family.slug}-add"),
                ) { Text(addLabel, style = inspectorBodyStyle()) }
            }
        }
    }
}

@Composable
internal fun InfoLine(text: String, tag: String) {
    Text(
        text,
        style = inspectorBodyStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag(tag),
    )
}
