@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.shortcut.plainShortcutText
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.ui.component.DefaultButton

/**
 * Inline stage text editor popover with real per-input UTF-16 range provenance and local `⌘Z`. The
 * stage previews the text live while typing (see [DocumentElementInspectorController.previewInlineTextEdits]).
 * Placement is stable: below the node when it fits, otherwise above, then beside it, and always
 * clamped inside the stage so it never clips off the top edge.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DocumentInlineTextEditorPopover(
    controller: DocumentElementInspectorController,
    editingNodeId: String,
    displayName: String,
    targetRectPx: Rect,
    siblingTextRectsPx: List<Rect>,
    overlaySizePx: IntSize,
    onRestoreStageFocus: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val colors = JewelTheme.globalColors
    var popoverMeasuredSize by remember(editingNodeId) { mutableStateOf(Size(340f, 160f)) }
    val gapPx = with(density) { 12.dp.toPx() }
    val clamped = computeClampedInlineEditorOffset(
        targetBounds = targetRectPx,
        popoverSizePx = popoverMeasuredSize,
        stageWidthPx = overlaySizePx.width.toFloat().coerceAtLeast(240f),
        stageHeightPx = overlaySizePx.height.toFloat().coerceAtLeast(160f),
        marginPx = INLINE_EDITOR_MARGIN_PX,
        gapPx = gapPx,
        siblingTextBounds = siblingTextRectsPx,
    )
    val textFieldState = rememberTextFieldState(initialText = controller.inlineOriginalText)
    val recordedEdits = remember(editingNodeId) { mutableStateListOf<TextRangeEdit>() }
    val focusRequester = remember(editingNodeId) { FocusRequester() }

    // Capture real UTF-16 edit ranges straight from Compose's TextFieldBuffer.changes.
    val provenanceRecorder = remember(editingNodeId) {
        InputTransformation {
            val ch = changes
            for (i in 0 until ch.changeCount) {
                val origRange = ch.getOriginalRange(i)
                val newRange = ch.getRange(i)
                val inserted = asCharSequence().subSequence(newRange.min, newRange.max).toString()
                recordedEdits += TextRangeEdit(start = origRange.min, removedLength = origRange.length, insertedText = inserted)
            }
        }
    }

    LaunchedEffect(editingNodeId) {
        textFieldState.setTextAndPlaceCursorAtEnd(controller.inlineOriginalText)
        recordedEdits.clear()
        runCatching { focusRequester.requestFocus() }
        // Live preview: the stage shows each keystroke (wrapping, size, position) in one open gesture
        // that commit replaces with one undo step and cancel rolls back to the original text.
        snapshotFlow { textFieldState.text.toString() }.collect { typed ->
            controller.previewInlineTextEdits(capturedEdits = recordedEdits.toList(), finalText = typed)
        }
    }

    fun commit(fromEnterKey: Boolean = false) {
        val edits = recordedEdits.toList()
        val finalText = textFieldState.text.toString()
        controller.commitInlineTextEdits(capturedEdits = edits, finalText = finalText, fromEnterKey = fromEnterKey)
        onRestoreStageFocus?.invoke()
    }

    fun commitFromEnter() = commit(fromEnterKey = true)

    // Add Highlight / Add Underline: commit the edit, then mark the selected characters (the whole
    // text when nothing is selected).
    fun commitAndMark(style: String) {
        val selection = textFieldState.selection
        val nodeId = editingNodeId
        commit()
        DocumentMarkOps.addMark(controller, style, nodeId, selection.min, selection.max)
    }

    Column(
        modifier = Modifier
            .onSizeChanged { popoverMeasuredSize = Size(it.width.toFloat(), it.height.toFloat()) }
            .offset { IntOffset(clamped.x.roundToInt(), clamped.y.roundToInt()) }
            .width(340.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.panelBackground)
            .border(1.dp, inspectorAccent(), RoundedCornerShape(6.dp))
            .padding(8.dp)
            // While the editor has focus, no window key binding runs on its keys (Space, the arrows,
            // Backspace, Enter…), except a clicker's start button; ⌘⏎ / Ctrl+Enter saves the edit.
            .yieldShortcutsToEditor(
                except = setOf(StudioActions.SaveEdit, StudioActions.ClickerStart, StudioActions.AddHighlight, StudioActions.AddUnderline),
            )
            // The text field types a space from the KEY_TYPED event and lets the Space key-down
            // bubble up. Keep that key-down here, or the deck's story navigation moves to the next step.
            .onKeyEvent { it.type == KeyEventType.KeyDown && it.key == Key.Spacebar && !it.isCtrlPressed && !it.isMetaPressed && !it.isAltPressed }
            .testTag("ciacola-doc-inline-text-popover"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Edit \u201C$displayName\u201D",
                style = inspectorBodyStyle(),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp).testTag("ciacola-doc-inline-text-header"),
            )
            Text(
                text = "${plainShortcutText(Key.Enter)} / ${StudioKeymap.Default.shortcutText(StudioActions.SaveEdit)} Commit · " +
                    "${plainShortcutText(Key.Enter, shift = true)} Newline · " +
                    "${StudioKeymap.Default.shortcutText(StudioActions.Cancel)} Cancel",
                style = inspectorCaptionStyle(),
                color = colors.text.info,
                maxLines = 1,
            )
        }

        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        NoTouchSelectionHandles {
            TextArea(
                state = textFieldState,
                inputTransformation = provenanceRecorder,
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 6),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp, max = 140.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { st -> controller.textInputHasFocus = st.isFocused }
                    .trackAuthoringTextInputFocus()
                    // Enter and ⌘⏎ / Ctrl+Enter commit; Shift+Enter stays a new line, and ⌘Z stays the field's undo.
                    // Once per press: the window's host latches a held Enter, so the press that opened the editor
                    // cannot commit it, and the one that commits it cannot reopen it from the stage.
                    .shortcut(StudioActions.SaveEdit, repeatPolicy = OnceUntilRelease, onInvoke = ::commitFromEnter)
                    .claimShortcut(EnterStroke, repeatPolicy = OnceUntilRelease, onInvoke = ::commitFromEnter)
                    .shortcut(StudioActions.AddHighlight, repeatPolicy = OnceUntilRelease) { commitAndMark(MarkStyles.HIGHLIGHTER) }
                    .shortcut(StudioActions.AddUnderline, repeatPolicy = OnceUntilRelease) { commitAndMark(MarkStyles.UNDERLINE) }
                    // Esc cancels the edit and returns to the stage.
                    .shortcut(StudioActions.Cancel) {
                        controller.cancelInlineTextEdit()
                        onRestoreStageFocus?.invoke()
                    }
                    .testTag("ciacola-doc-inline-text-field"),
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(
                onClick = { controller.cancelInlineTextEdit() },
                modifier = Modifier.testTag("ciacola-doc-inline-text-cancel"),
            ) { Text("Cancel", style = inspectorBodyStyle()) }
            Box(Modifier.width(6.dp))
            DefaultButton(
                onClick = { commit() },
                modifier = Modifier.testTag("ciacola-doc-inline-text-commit"),
            ) {
                Text("Commit", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private val EnterStroke = JewelKeySequence(JewelKeyStroke(Key.Enter))
private val OnceUntilRelease = ShortcutRepeatPolicy.OnceUntilRelease
