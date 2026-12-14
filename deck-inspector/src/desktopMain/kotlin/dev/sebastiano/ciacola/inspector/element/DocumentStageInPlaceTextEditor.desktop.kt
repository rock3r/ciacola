@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.isShiftPressed as isPointerShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageTextLayout
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.ui.component.TextArea

/** How long a new session waits for its first layout before it skips the double-click word selection. */
private const val START_PLACEMENT_TIMEOUT_MS = 500L

/** Where a double-click that started an edit landed, in the overlay's pixels, so the edit selects the word there. */
internal data class InPlaceEditStart(val nodeId: String, val pointPx: Offset)

/**
 * In-place text editing on the stage (#162). The slide's own text renderer keeps drawing the
 * glyphs: there is one painter. Each keystroke goes through
 * [DocumentElementInspectorController.previewInlineTextEdits], so the text reflows in its real
 * font, size and layout.
 *
 * - A transparent Jewel [TextArea] owns the keyboard, the input method, the selection, the
 *   clipboard and the session's own `⌘Z` / `Ctrl+Z` history. It never draws and never takes the
 *   pointer.
 * - The caret, the selection and the IME underline are drawn from the renderer's own layout
 *   ([StageInspectionRegistry.textLayoutOf]), mapped through the stage zoom and the node's draw
 *   transform, so they match the glyphs on turned nodes and at any zoom.
 * - Pointer presses on the text map to offsets with `getOffsetForPosition`. A press outside the
 *   text is left to the stage, which ends the session.
 * - Enter types a new line. Esc leaves editing and keeps the change, as in Keynote; the node stays
 *   selected. `⌘⏎` / `Ctrl+Enter`, a blur, a click outside, or a change of node, slide or build step
 *   also end the session. The whole session is one document undo step.
 */
@Composable
internal fun DocumentStageInPlaceTextEditor(
    controller: DocumentElementInspectorController,
    editingNodeId: String,
    registry: StageInspectionRegistry?,
    fallbackBoundsPx: Rect,
    start: InPlaceEditStart?,
    onRestoreStageFocus: (() -> Unit)?,
    /** Called when a blur ends the session, so the stage does not take the keyboard back. */
    onBlurSave: () -> Unit = {},
) {
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val accent = inspectorAccent()
    val halo = selectionHaloFor(LocalDeckTheme.current.colors.background)
    val state = remember(editingNodeId) { TextFieldState(controller.inlineOriginalText).apply { edit { placeCursorAtEnd() } } }
    val recordedEdits = remember(editingNodeId) { mutableStateListOf<TextRangeEdit>() }
    val focusRequester = remember(editingNodeId) { FocusRequester() }
    var editorCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var hitCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestRestore by rememberUpdatedState(onRestoreStageFocus)
    // The column that Up and Down keep while they run in a row. It only holds while the text and the
    // selection are what the last Up or Down left: a click, a drag, a horizontal move or an edit resets it.
    val column = remember(editingNodeId) { VerticalColumn() }
    // The field reports "not focused" once before it takes focus: only a later blur ends the session.
    val focusSeen = remember(editingNodeId) { booleanArrayOf(false) }

    // Capture real UTF-16 edit ranges straight from the field, so marks and manual delays remap.
    val provenanceRecorder = remember(editingNodeId) {
        InputTransformation {
            val ch = changes
            for (i in 0 until ch.changeCount) {
                val orig = ch.getOriginalRange(i)
                val now = ch.getRange(i)
                recordedEdits += TextRangeEdit(orig.min, orig.length, asCharSequence().subSequence(now.min, now.max).toString())
            }
        }
    }

    fun textLayout(): StageTextLayout? = registry?.textLayoutOf(editingNodeId)

    fun flushPreview() {
        if (controller.inlineEditingNodeId != editingNodeId) return
        controller.previewInlineTextEdits(capturedEdits = recordedEdits.toList(), finalText = state.text.toString())
    }

    // Esc, ⌘⏎, Tab away or a click elsewhere: the typed text is kept, and the node stays selected.
    fun finish() {
        if (controller.inlineEditingNodeId != editingNodeId) return
        controller.saveInlineTextEdit()
        latestRestore?.invoke()
    }

    fun replaceSelection(text: String) {
        val sel = state.selection
        recordedEdits += TextRangeEdit(sel.min, sel.length, text)
        state.edit {
            replace(sel.min, sel.max, text)
            selection = TextRange(sel.min + text.length)
        }
    }

    fun select(range: TextRange) {
        val length = state.text.length
        state.edit { selection = TextRange(range.start.coerceIn(0, length), range.end.coerceIn(0, length)) }
    }

    fun commitAndMark(style: String) {
        val selection = state.selection
        finish()
        DocumentMarkOps.addMark(controller, style, editingNodeId, selection.min, selection.max)
    }

    // Any way out of the session (a slide or node change, a mode switch) first writes the last keystroke.
    DisposableEffect(controller, editingNodeId) {
        val flush: () -> Unit = { flushPreview() }
        controller.inlineEditFlush = flush
        onDispose { if (controller.inlineEditFlush === flush) controller.inlineEditFlush = null }
    }
    LaunchedEffect(editingNodeId) {
        recordedEdits.clear()
        runCatching { focusRequester.requestFocus() }
        // A double-click selects the word under the pointer in the rendered layout.
        // The editor is placed after its first composition: wait for that layout pass.
        val coords = if (start?.nodeId != editingNodeId) null else editorCoords
            ?: withTimeoutOrNull(START_PLACEMENT_TIMEOUT_MS) { snapshotFlow { editorCoords }.filterNotNull().first() }
        val text = textLayout()
        if (start != null && text != null && coords != null) {
            InPlaceTextGeometry.offsetAt(text.layout, start.pointPx, { text.targetToLocal(coords, it) }, slack = Float.MAX_VALUE)
                ?.let { select(InPlaceTextGeometry.wordAt(text.layout, it)) }
        }
        // At most one preview write per frame: keystrokes that arrive within one frame are written
        // together at the start of the next. A save writes any pending keystroke first (flushPreview).
        snapshotFlow { state.text.toString() }.conflate().collect {
            withFrameNanos { }
            flushPreview()
        }
    }

    val current = textLayout()
    val matrix = editorCoords?.let { coords -> current?.let { t -> InPlaceTextGeometry.affineFrom { t.localToTarget(coords, it) } } }
    val boundsPx = if (current != null && matrix != null) InPlaceTextGeometry.mappedBounds(current.layout, matrix) else fallbackBoundsPx
    val boundsModifier = with(density) {
        Modifier
            .offset { IntOffset(boundsPx.left.roundToInt(), boundsPx.top.roundToInt()) }
            .size(boundsPx.width.coerceAtLeast(1f).toDp(), boundsPx.height.coerceAtLeast(1f).toDp())
    }

    Box(Modifier.fillMaxSize().onPlaced { editorCoords = it }.testTag("ciacola-doc-inline-text-editor")) {
        Canvas(Modifier.fillMaxSize()) {
            val text = textLayout() ?: return@Canvas
            val coords = editorCoords ?: return@Canvas
            val m = InPlaceTextGeometry.affineFrom { text.localToTarget(coords, it) } ?: return@Canvas
            drawEditingChrome(text.layout, m, state.selection, state.composition, accent, halo)
        }

        // The keyboard side: a transparent field that never draws and never takes the pointer.
        Box(
            boundsModifier
                .alpha(0f)
                // While the editor has focus, no window key binding runs on its keys (Space, the arrows,
                // Backspace, Enter, ⌘Z…), except save, a clicker's start button and the two marks.
                .yieldShortcutsToEditor(
                    except = setOf(StudioActions.SaveEdit, StudioActions.ClickerStart, StudioActions.AddHighlight, StudioActions.AddUnderline),
                )
                // The field types a space from the KEY_TYPED event and lets the Space key-down bubble up.
                // Keep it here, or the deck's story navigation moves to the next step.
                .onKeyEvent { it.type == KeyEventType.KeyDown && it.key == Key.Spacebar && !it.isCtrlPressed && !it.isMetaPressed && !it.isAltPressed },
        ) {
            // Code focuses this field: keep ⌘A from showing touch handles (CMP-8946).
            NoTouchSelectionHandles {
                TextArea(
                    state = state,
                    inputTransformation = provenanceRecorder,
                    undecorated = true,
                    lineLimits = TextFieldLineLimits.MultiLine(),
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(focusRequester)
                        .onFocusChanged { st ->
                            controller.textInputHasFocus = st.isFocused
                            if (st.isFocused) {
                                focusSeen[0] = true
                            } else if (focusSeen[0] && windowInfo.isWindowFocused && controller.inlineEditingNodeId == editingNodeId) {
                                // Focus moved elsewhere in this window (Tab, the inspector, the timeline): save,
                                // and leave the keyboard where it went.
                                onBlurSave()
                                controller.saveInlineTextEdit()
                            }
                        }
                        .trackAuthoringTextInputFocus()
                        .multiLineTextFieldTabKeys(state)
                        // Up and Down, and the line start and end keys, follow the slide's own line
                        // breaks, not the hidden field's. Shift extends the selection from its anchor.
                        .onPreviewKeyEvent { ev ->
                            val vertical = (ev.key == Key.DirectionUp || ev.key == Key.DirectionDown) &&
                                !ev.isMetaPressed && !ev.isCtrlPressed && !ev.isAltPressed
                            val toLineEnd = InPlaceTextGeometry.lineEdgeKey(ev.key, ev.isMetaPressed, ev.isCtrlPressed, ev.isAltPressed, IsMac)
                            if (!vertical && toLineEnd == null) return@onPreviewKeyEvent false
                            val layout = textLayout()?.layout ?: return@onPreviewKeyEvent false
                            if (ev.type == KeyEventType.KeyDown) {
                                val sel = state.selection
                                val text = state.text.toString()
                                val to = if (toLineEnd != null) {
                                    InPlaceTextGeometry.lineEdge(layout, sel.end, toLineEnd)
                                } else {
                                    val x = column.x?.takeIf { column.selection == sel && column.text == text }
                                        ?: InPlaceTextGeometry.columnX(layout, sel.end)
                                    InPlaceTextGeometry.verticalMove(layout, sel.end, if (ev.key == Key.DirectionUp) -1 else 1, x)
                                        .also { column.x = x }
                                }
                                select(if (ev.isShiftPressed) TextRange(sel.start, to) else TextRange(to))
                                if (toLineEnd != null) column.x = null else column.keep(state.selection, text)
                            }
                            true
                        }
                        // Enter types a new line and never ends the session. Once per press: the Enter
                        // that opened the editor stays held without typing into it.
                        .claimShortcut(EnterStroke, repeatPolicy = OnceUntilRelease) { replaceSelection("\n") }
                        .shortcut(StudioActions.SaveEdit, repeatPolicy = OnceUntilRelease, onInvoke = ::finish)
                        .shortcut(StudioActions.AddHighlight, repeatPolicy = OnceUntilRelease) { commitAndMark(MarkStyles.HIGHLIGHTER) }
                        .shortcut(StudioActions.AddUnderline, repeatPolicy = OnceUntilRelease) { commitAndMark(MarkStyles.UNDERLINE) }
                        // Esc leaves editing and keeps the change; the next Esc clears the selection.
                        .shortcut(StudioActions.Cancel, repeatPolicy = OnceUntilRelease, onInvoke = ::finish)
                        .testTag("ciacola-doc-inline-text-field"),
                )
            }
        }

        // The pointer side: presses on the text place the caret by the rendered layout.
        Box(
            boundsModifier
                .onPlaced { hitCoords = it }
                .pointerInput(editingNodeId) {
                    var lastUpMs = -1L
                    var lastDownPos = Offset.Zero
                    var clicks = 0
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val text = textLayout() ?: return@awaitEachGesture
                        val coords = hitCoords ?: return@awaitEachGesture
                        val toLocal = { p: Offset -> text.targetToLocal(coords, p) }
                        val offset = InPlaceTextGeometry.offsetAt(text.layout, down.position, toLocal) ?: return@awaitEachGesture
                        down.consume()
                        runCatching { focusRequester.requestFocus() }
                        val near = hypot(down.position.x - lastDownPos.x, down.position.y - lastDownPos.y) < viewConfiguration.touchSlop
                        clicks = if (near && lastUpMs >= 0 && down.uptimeMillis - lastUpMs <= viewConfiguration.doubleTapTimeoutMillis) clicks + 1 else 1
                        lastDownPos = down.position
                        val shift = currentEvent.keyboardModifiers.isPointerShiftPressed
                        // A single press or a Shift-press drags from a fixed end: the press point, or
                        // the start of the selection that was there before the Shift-press.
                        val fixedEnd = when {
                            clicks >= 2 -> null
                            shift -> state.selection.start
                            else -> offset
                        }
                        val anchor = when {
                            clicks >= 3 -> TextRange(0, state.text.length)
                            clicks == 2 -> InPlaceTextGeometry.wordAt(text.layout, offset)
                            shift -> TextRange(state.selection.start, offset)
                            else -> TextRange(offset)
                        }
                        select(anchor)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) {
                                lastUpMs = change.uptimeMillis
                                break
                            }
                            if (clicks >= 3) continue
                            val local = toLocal(change.position) ?: continue
                            val to = text.layout.getOffsetForPosition(local)
                            if (fixedEnd != null) {
                                select(TextRange(fixedEnd, to))
                            } else {
                                // A double-click drag keeps the whole first word and grows from its far side.
                                select(TextRange(if (to < anchor.min) anchor.max else anchor.min, if (to < anchor.min) to else maxOf(to, anchor.max)))
                            }
                        }
                    }
                },
        )
    }
}

/** The caret, the selection, the IME underline and a thin frame, drawn from the rendered layout through [m]. */
private fun DrawScope.drawEditingChrome(
    layout: TextLayoutResult,
    m: Matrix,
    selection: TextRange,
    composition: TextRange?,
    accent: Color,
    halo: Color,
) {
    val length = layout.layoutInput.text.length
    val strokePx = 1.dp.toPx()
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()
    val frame = Path().apply {
        val corners = listOf(Offset.Zero, Offset(w, 0f), Offset(w, h), Offset(0f, h)).map(m::map)
        moveTo(corners[0].x, corners[0].y)
        corners.drop(1).forEach { lineTo(it.x, it.y) }
        close()
    }
    drawPath(frame, halo, style = Stroke(strokePx * 3f))
    drawPath(frame, accent, style = Stroke(strokePx, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * strokePx, 3f * strokePx))))

    val start = selection.min.coerceIn(0, length)
    val end = selection.max.coerceIn(0, length)
    if (start != end) {
        val path = layout.getPathForRange(start, end)
        withTransform({ transform(m) }) { drawPath(path, accent.copy(alpha = 0.35f)) }
    }
    composition?.let { c ->
        val cs = c.min.coerceIn(0, length)
        val ce = c.max.coerceIn(0, length)
        if (cs < ce) {
            for (line in layout.getLineForOffset(cs)..layout.getLineForOffset(ce)) {
                val from = maxOf(cs, layout.getLineStart(line))
                val to = minOf(ce, layout.getLineEnd(line))
                if (from >= to) continue
                val y = layout.getLineBaseline(line) + 2f
                val a = m.map(Offset(layout.getHorizontalPosition(from, true), y))
                val b = m.map(Offset(layout.getHorizontalPosition(to, true), y))
                drawLine(accent, a, b, strokeWidth = strokePx * 1.5f)
            }
        }
    }
    if (start == end) {
        val caret = layout.getCursorRect(end)
        val top = m.map(Offset(caret.left, caret.top))
        val bottom = m.map(Offset(caret.left, caret.bottom))
        drawLine(halo, top, bottom, strokeWidth = strokePx * 4f)
        drawLine(accent, top, bottom, strokeWidth = strokePx * 2f)
    }
}

/** The column Up and Down keep, with the selection and text it belongs to. */
private class VerticalColumn {
    var x: Float? = null
    var selection: TextRange? = null
    var text: String? = null

    fun keep(selection: TextRange, text: String) {
        this.selection = selection
        this.text = text
    }
}

private val EnterStroke = JewelKeySequence(JewelKeyStroke(Key.Enter))
private val OnceUntilRelease = ShortcutRepeatPolicy.OnceUntilRelease
private val IsMac = DocumentElementAuthoringOps.isMacOs()
