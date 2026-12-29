@file:OptIn(ExperimentalJewelApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.studioTrackFill
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.HorizontalScrollbar
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.separator

private val NumbersWidth: Dp = 44.dp
private val ColumnWidth: Dp = 140.dp
private val RowHeight: Dp = 30.dp

/** The space around the text field of a cell. */
private val CellGap: Dp = 2.dp

/** The space at the end and the bottom of the grid for its scrollbars. */
private val ScrollbarSpace: Dp = 12.dp

/**
 * A grid of text fields, one for each cell of [content], with row numbers and column letters. It knows
 * nothing about the document: [actions] saves what the person types, pastes and undoes.
 *
 * A cell is saved when it loses the focus. `Tab` and `Shift+Tab` go through the cells, and leave the
 * grid after the last one and before the first one. `Enter` goes to the cell below. `Esc` puts the text
 * of the cell back; with nothing to put back, the key goes on to the dialog around the grid.
 *
 * Only the rows and columns in view are composed, and the cell that is being edited, so a big grid stays
 * fast and scrolling never ends an edit. Each cell has the test tag `[tag]-cell-<row>-<column>`.
 *
 * Text that [actions] has a problem with shows as an error. `Enter` then stays in the cell, and the old text
 * comes back when the focus leaves it.
 */
@Composable
internal fun DataGrid(
    content: DataGridContent,
    state: DataGridState,
    actions: DataGridActions,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val metrics = remember(density) {
        with(density) { DataGridMetrics(NumbersWidth.roundToPx(), ColumnWidth.roundToPx(), RowHeight.roundToPx()) }
    }
    val latestContent = rememberUpdatedState(content)
    val columnCount = content.columnCount
    val columns = remember(state, metrics, columnCount) {
        derivedStateOf(structuralEqualityPolicy()) { state.drawnColumns(columnCount, metrics) }
    }
    LaunchedEffect(state, state.requested) { state.showRequested(latestContent.value, metrics) }
    // The cell with the focus went away (an undo, a reload): the nearest one takes the focus.
    LaunchedEffect(state, content.rows.size, columnCount) {
        state.active?.let { if (it !in content) state.focusAfterChange(content.nearest(it)) }
    }
    val width = with(density) { (metrics.numbersWidth + columnCount * metrics.columnWidth).toDp() }
    Box(modifier.testTag(tag)) {
        Box(Modifier.fillMaxSize().padding(end = ScrollbarSpace, bottom = ScrollbarSpace).horizontalScroll(state.columnsScroll)) {
            Column(Modifier.width(width).fillMaxHeight()) {
                ColumnLetters(state, columns, metrics)
                LazyColumn(state = state.rowsScroll, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(count = content.rows.size, key = { it }) { row ->
                        DataGridRow(row, content, latestContent, columns, state, metrics, actions, tag, enabled)
                    }
                }
            }
        }
        StudioVerticalScrollbar(state.rowsScroll)
        HorizontalScrollbar(
            scrollState = state.columnsScroll,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(end = ScrollbarSpace),
        )
    }
}

@Composable
private fun ColumnLetters(state: DataGridState, columns: State<List<Int>>, metrics: DataGridMetrics) {
    Box(Modifier.fillMaxWidth().height(RowHeight)) {
        for (column in columns.value) {
            key(column) {
                Box(
                    Modifier.offset { IntOffset(metrics.numbersWidth + column * metrics.columnWidth, 0) }.size(ColumnWidth, RowHeight),
                    contentAlignment = Alignment.Center,
                ) { GridLabel(columnLetters(column), isActive = state.active?.column == column) }
            }
        }
        // Over the letters, so they go behind the corner when the grid scrolls.
        PinnedNumber(state) {}
    }
}

@Composable
private fun DataGridRow(
    row: Int,
    content: DataGridContent,
    latestContent: State<DataGridContent>,
    columns: State<List<Int>>,
    state: DataGridState,
    metrics: DataGridMetrics,
    actions: DataGridActions,
    tag: String,
    enabled: Boolean,
) {
    Box(Modifier.fillMaxWidth().height(RowHeight)) {
        for (column in columns.value) {
            key(column) {
                val cell = remember(row, column) { GridCell(row, column) }
                val place = Modifier.offset { IntOffset(metrics.numbersWidth + column * metrics.columnWidth, 0) }
                if (content.isCorner(cell)) {
                    Box(place.size(ColumnWidth, RowHeight).background(studioTrackFill()).testTag("$tag-cell-$row-$column"))
                } else {
                    DataGridCell(
                        cell = cell,
                        text = content.text(cell),
                        isHeader = content.isHeader(cell),
                        isFirst = cell == content.firstCell,
                        isLast = row == content.rows.lastIndex && column == content.columnCount - 1,
                        latestContent = latestContent,
                        state = state,
                        metrics = metrics,
                        actions = actions,
                        enabled = enabled,
                        tag = "$tag-cell-$row-$column",
                        modifier = place,
                    )
                }
            }
        }
        PinnedNumber(state) { GridLabel("${row + 1}", isActive = state.active?.row == row) }
    }
}

/** The start of a row, which stays at the start edge while the columns scroll below it. */
@Composable
private fun PinnedNumber(state: DataGridState, content: @Composable () -> Unit) {
    Box(
        Modifier
            .offset { IntOffset(state.columnsScroll.value, 0) }
            .size(NumbersWidth, RowHeight)
            .background(JewelTheme.globalColors.panelBackground)
            // A click here must not reach a cell that scrolled below it.
            .pointerInput(Unit) {},
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun GridLabel(text: String, isActive: Boolean) {
    Text(
        text,
        style = inspectorBodyStyle(),
        color = if (isActive) JewelTheme.globalColors.text.normal else inspectorSecondaryTextColor(),
    )
}

/** The rows of the grid when the person began to type in a cell, while the typed text is not saved. */
private class TypedIn(var rows: List<List<String>>? = null)

@Composable
private fun DataGridCell(
    cell: GridCell,
    text: String,
    isHeader: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    latestContent: State<DataGridContent>,
    state: DataGridState,
    metrics: DataGridMetrics,
    actions: DataGridActions,
    enabled: Boolean,
    tag: String,
    modifier: Modifier,
) {
    val typedIn = remember { TypedIn() }
    val edit = rememberElementTextEdit(text) { typed ->
        val isAccepted = actions.problemWith(cell, typed) == null
        if (isAccepted) actions.setCell(cell, typed, typedIn.rows)
        isAccepted
    }
    fun problem(): String? = edit.state.text.toString().let { if (it == text) null else actions.problemWith(cell, it) }
    val isTyped = edit.state.text.toString() != text
    val shownProblem = problem()
    SideEffect { typedIn.rows = if (isTyped) typedIn.rows ?: latestContent.value.rows else null }

    val requester = remember { FocusRequester() }
    DisposableEffect(state, cell, requester) {
        state.onCellComposed(cell, requester)
        onDispose { state.onCellDisposed(cell, requester) }
    }
    // The list keeps the row of the cell with the focus when it scrolls out of view.
    val pinnable = LocalPinnableContainer.current
    val isFocused = edit.focused
    DisposableEffect(pinnable, isFocused) {
        val pinned = if (isFocused) pinnable?.pin() else null
        onDispose { pinned?.release() }
    }
    var pasted by remember { mutableStateOf<List<List<String>>?>(null) }
    val pasteFilter = remember { PastedCellsFilter { pasted = it } }
    LaunchedEffect(pasted) {
        val cells = pasted ?: return@LaunchedEffect
        pasted = null
        edit.revert() // The pasted cells replace what was typed here and not saved.
        actions.paste(cell, cells)
    }

    // The field has its own undo history, only for typing that is not saved. What is saved is in the document's.
    fun save() {
        edit.commit()
        edit.state.undoState.clearHistory()
    }

    fun goTo(target: GridCell) {
        save()
        state.focus(target, metrics)
    }
    Box(
        modifier
            .size(ColumnWidth, RowHeight)
            .then(if (isHeader) Modifier.background(studioTrackFill()) else Modifier)
            .padding(CellGap),
    ) {
        TextField(
            state = edit.state,
            enabled = enabled,
            readOnly = edit.readOnly,
            outline = if (shownProblem != null) Outline.Error else Outline.None,
            inputTransformation = pasteFilter,
            outputTransformation = VisibleLineBreaks,
            textStyle = if (isHeader) inspectorBodyStyle().copy(fontWeight = FontWeight.Bold) else inspectorBodyStyle(),
            placeholder = if (isHeader) ({ Text("Header", style = inspectorBodyStyle()) }) else null,
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { focus ->
                    if (edit.focused && !focus.hasFocus) save()
                    edit.focused = focus.hasFocus
                    if (focus.hasFocus) state.onCellFocused(cell) { save() }
                }
                .trackAuthoringTextInputFocus()
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) {
                    if (problem() != null) return@claimShortcut
                    val rows = latestContent.value.rows
                    if (cell.row < rows.lastIndex) goTo(cell.copy(row = cell.row + 1)) else save()
                }
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Tab)), enabled = !isLast) {
                    val onSameRow = cell.column + 1 < latestContent.value.columnCount
                    goTo(if (onSameRow) cell.copy(column = cell.column + 1) else GridCell(cell.row + 1, 0))
                }
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Tab, shift = true)), enabled = !isFirst) {
                    val lastColumn = latestContent.value.columnCount - 1
                    goTo(if (cell.column > 0) cell.copy(column = cell.column - 1) else GridCell(cell.row - 1, lastColumn))
                }
                // A held Esc does not go on to close the dialog.
                .shortcut(StudioActions.Cancel, enabled = isTyped, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { edit.revert() }
                // The field undoes and redoes the typing that is not saved. After that, the keys do it with the saved edits.
                .shortcut(StudioActions.Undo, enabled = !isTyped && !edit.state.undoState.canUndo) {
                    // The next redo is for this edit, not for typing that was undone before it.
                    edit.state.undoState.clearHistory()
                    actions.undo()
                }
                .shortcut(StudioActions.Redo, enabled = !isTyped && !edit.state.undoState.canRedo) { actions.redo() }
                .focusRequester(requester)
                .semantics {
                    contentDescription = if (isHeader) "Header cell ${cell.name}" else "Cell ${cell.name}"
                    if (shownProblem != null) error(shownProblem)
                }
                .testTag(tag),
        )
    }
}

/** Shows a line break as `↵` in the field, which has only one line. The text keeps its line break. */
private val VisibleLineBreaks = OutputTransformation {
    for (index in 0 until length) if (charAt(index) == '\n') replace(index, index + 1, "↵")
}

/**
 * Finds pasted cells: text with tabs or line breaks that comes into the field in one go. One cell goes
 * into the field like other text. More cells stay out of the field and go to [onPaste].
 */
private class PastedCellsFilter(private val onPaste: (List<List<String>>) -> Unit) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount != 1) return
        val range = changes.getRange(0)
        val inserted = asCharSequence().subSequence(range.min, range.max).toString()
        if (!hasCellBreaks(inserted)) return
        val cells = parsePastedCells(inserted)
        val onlyCell = cells.singleOrNull()?.singleOrNull()
        if (onlyCell != null) {
            replace(range.min, range.max, onlyCell)
        } else {
            revertAllChanges()
            onPaste(cells)
        }
    }
}

/** The menus that insert and delete the row and the column of the cell that has the focus, or had it last. */
@Composable
internal fun DataGridActionsRow(
    content: DataGridContent,
    state: DataGridState,
    actions: DataGridActions,
    tag: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    words: DataGridWords = DataGridWords.Table,
) {
    val cell = state.active?.takeIf { it in content }
    // Saves the typed text first, because the edit moves the cells. Then the focus goes to [target].
    fun change(target: GridCell, edit: () -> Unit) {
        state.saveTyping()
        edit()
        state.focusAfterChange(target)
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        val rowLabel = if (cell != null && words.hasPlace) "${words.row} ${cell.row + 1}" else words.row
        ActionsMenu(rowLabel, "$tag-row-menu", enabled && cell != null) {
            if (cell == null) return@ActionsMenu
            val isFixed = cell.row < content.fixedRows
            menuAction("Insert ${words.row} Above", "$tag-insert-row-above", enabled = !isFixed) { change(cell) { actions.insertRow(cell.row) } }
            menuAction("Insert ${words.row} Below", "$tag-insert-row-below") {
                change(cell.copy(row = cell.row + 1)) { actions.insertRow(cell.row + 1) }
            }
            separator()
            menuAction("Delete ${words.row}", "$tag-delete-row", enabled = !isFixed && content.rows.size > content.fixedRows + 1) {
                change(cell.copy(row = cell.row.coerceAtMost(content.rows.size - 2))) { actions.deleteRow(cell.row) }
            }
        }
        val columnLabel = if (cell != null && words.hasPlace) "${words.column} ${columnLetters(cell.column)}" else words.column
        ActionsMenu(columnLabel, "$tag-column-menu", enabled && cell != null) {
            if (cell == null) return@ActionsMenu
            val isFixed = cell.column < content.fixedColumns
            menuAction("Insert ${words.column} Before", "$tag-insert-column-before", enabled = !isFixed) {
                change(cell) { actions.insertColumn(cell.column, like = cell.column) }
            }
            menuAction("Insert ${words.column} After", "$tag-insert-column-after") {
                change(cell.copy(column = cell.column + 1)) { actions.insertColumn(cell.column + 1, like = cell.column) }
            }
            separator()
            menuAction("Delete ${words.column}", "$tag-delete-column", enabled = !isFixed && content.columnCount > content.fixedColumns + 1) {
                change(cell.copy(column = cell.column.coerceAtMost(content.columnCount - 2))) { actions.deleteColumn(cell.column) }
            }
        }
    }
}

@Composable
private fun ActionsMenu(label: String, tag: String, enabled: Boolean, content: MenuScope.() -> Unit) {
    InspectorMenuComboBox(
        labelContent = { Text(label, style = inspectorBodyStyle()) },
        enabled = enabled,
        modifier = Modifier.width(120.dp).height(InspectorTokens.RowHeight).semantics { contentDescription = "$label actions" }.testTag(tag),
        content = content,
    )
}

private fun MenuScope.menuAction(label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    selectableItem(selected = false, enabled = enabled, onClick = onClick) {
        Text(label, style = inspectorBodyStyle(), modifier = Modifier.testTag(tag))
    }
}
