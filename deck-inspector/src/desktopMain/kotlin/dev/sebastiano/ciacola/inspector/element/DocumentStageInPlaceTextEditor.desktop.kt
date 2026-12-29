@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageTextLayout
import dev.sebastiano.ciacola.theme.LocalDeckTheme
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import dev.sebastiano.ciacola.ui.withLineFeedsOnly
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.IOException
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.TextArea

/** How long a new session waits for its first layout before it skips the double-click word selection. */
private const val START_PLACEMENT_TIMEOUT_MS = 500L

/** How long a key that deletes up to the edge of a line waits for the slide to draw the text it was pressed on. */
private const val LINES_TIMEOUT_MS = 500L

/** Where a double-click that started an edit landed, in the overlay's pixels, so the edit selects the word there. */
internal data class InPlaceEditStart(val nodeId: String, val pointPx: Offset)

/**
 * In-place text editing on the stage (#162). The slide's own text renderer keeps drawing the
 * glyphs: there is one painter. Each keystroke goes through
 * [DocumentElementInspectorController.previewInlineTextEdits], so the text reflows in its real
 * font, size and layout.
 *
 * - A transparent Jewel [TextArea] owns the keyboard, the input method, the selection and the
 *   clipboard. It never draws and never takes the pointer, so it never opens its own context menu.
 * - Every paste key ([StudioActions.PasteText]: `⌘V` / `Ctrl+V`, `Shift+Insert`, the Paste key) pastes
 *   through [InPlacePastes]. It reads the clipboard off the UI thread, and the ways out of the session
 *   wait up to [PASTE_WAIT_MS] for a paste that is still reading, so a paste right before `Esc` is kept.
 *   Any other change to the text, the selection or the history waits for it the same way first.
 * - `⌘B`, `⌘I` and `⌘U` (`Ctrl+B`, `Ctrl+I`, `Ctrl+U`) format the selected characters through
 *   [RichTextFormatEdits]; at a collapsed caret they set the style of the text typed next.
 * - The floating [StageTextFormatToolbar] runs the same actions through [InPlaceFormatTarget], plus
 *   colour, size, font and style on the selection (or the whole text at a collapsed caret). Moving the
 *   keyboard into the toolbar (`⌥F10`) or into one of its pickers keeps the session open.
 * - [InPlaceTextSession] keeps the session's text and format edits in order, and its own
 *   `⌘Z` / `Ctrl+Z` history over both.
 * - The caret, the selection and the IME underline are drawn from the renderer's own layout
 *   ([StageInspectionRegistry.textLayoutOf]), mapped through the stage zoom and the node's draw
 *   transform, so they match the glyphs on turned nodes and at any zoom.
 * - Pointer presses on the text map to offsets with `getOffsetForPosition`. A press outside the
 *   text is left to the stage, which ends the session.
 * - Enter types a new line, and `⌥Tab` (`Ctrl+Tab`) a tab. Esc leaves editing and keeps the
 *   change, as in Keynote; the node stays selected. `⌘⏎` / `Ctrl+Enter`, a blur, a click outside,
 *   or a change of node, slide or build step also end the session. The whole session is one document undo step.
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
    /** The floating text toolbar, which formats this session through [InPlaceFormatTarget]. */
    toolbar: StageTextToolbarState? = null,
) {
    val windowInfo = LocalWindowInfo.current
    val accent = inspectorAccent()
    val halo = selectionHaloFor(LocalDeckTheme.current.colors.background)
    // A new text box opens with its placeholder selected, so the first keystroke replaces it.
    val state = remember(editingNodeId) {
        TextFieldState(controller.inlineOriginalText).apply { edit { if (controller.inlineSelectAllOnStart) selectAll() else placeCursorAtEnd() } }
    }
    val session = remember(editingNodeId) { InPlaceTextSession() }
    // Only the deck's themes, not the whole document: each keystroke writes the document, and the editor
    // (with its field) must not recompose for it.
    val themes by remember(controller) { derivedStateOf { controller.store.document.let { it.themes to it.defaultTheme } } }
    val themeName = controller.stageThemeName()
    val deckTheme = remember(themes, themeName) { resolveDeckTheme(controller.store.document, themeName) }
    val themeSpec = remember(themes, themeName) { DocumentThemeResolver.resolveThemeSpec(controller.store.document, themeName) }
    val focusRequester = remember(editingNodeId) { FocusRequester() }
    var editorCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var hitCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestRestore by rememberUpdatedState(onRestoreStageFocus)
    // The column that Up and Down keep while they run in a row. It only holds while the text and the
    // selection are what the last Up or Down left: a click, a drag, a horizontal move or an edit resets it.
    val column = remember(editingNodeId) { VerticalColumn() }
    // The field reports "not focused" once before it takes focus: only a later blur ends the session.
    val focusSeen = remember(editingNodeId) { booleanArrayOf(false) }
    val textFocused = remember(editingNodeId) { booleanArrayOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    // The weight and slant the node inherits from its theme role, so bold and italic toggle against what is drawn.
    fun role(payload: TextPayload? = controller.inlineEditingPayload()): TextRoleBase =
        payload?.let {
            resolveTextRoleBase(it, deckTheme, themeSpec.typography, controller.drawnFontWeights, controller.store.document.fonts, controller.fontAxisCatalog)
        } ?: TextRoleBase()

    // The session just before the current input method composition began (see settleComposition).
    val compositionStart = remember(editingNodeId) { arrayOfNulls<InPlaceTextSession.Checkpoint>(1) }

    // A composition that the input method committed becomes one plain edit, as if its text was typed:
    // its provisional steps leave the history. Called before anything else reads or changes the session.
    fun settleCommitted(text: String) {
        val start = compositionStart[0]?.takeIf { it.composed } ?: return
        compositionStart[0] = null
        // The composition's own edits, each at its real place, merged into the one it amounts to.
        val edit = InPlaceComposition.combined(session.editsSince(start), text)
        session.rollBack(start)
        edit?.let { session.recordInput(listOf(it), start.text, start.selection, text) { role() } }
    }

    // Set below: the session's pastes, which every other change to the session waits for.
    val pastesRef = remember(editingNodeId) { arrayOfNulls<InPlacePastes>(1) }
    // Set below: puts typed text in place of the selection, for text that waited for a paste.
    val typeRef = remember(editingNodeId) { arrayOfNulls<(String) -> Unit>(1) }

    // The settle point. Any action that changes the text, the selection or the history while a paste
    // reads first waits for the paste to land (at most PASTE_WAIT_MS), so the paste lands where it was
    // made and the action runs after it, as with an instant clipboard. False while Esc, ⌘⏎ or a blur
    // waits to end the session: the action is dropped. The window's shortcut host runs the editor's
    // key actions before the field sees a key, so each action calls this itself.
    fun settle(): Boolean {
        val pastes = pastesRef[0] ?: return true
        if (pastes.finishing) return false
        pastes.awaitBlocking()
        return true
    }

    // Capture real UTF-16 edit ranges straight from the field, so marks and manual delays remap.
    val provenanceRecorder = remember(editingNodeId) {
        InputTransformation {
            val pastes = pastesRef[0]
            // Esc, ⌘⏎ or a blur is waiting for a paste to land: what is typed (or dropped, or composed)
            // after it is not part of the edit.
            if (pastes?.finishing == true) {
                revertAllChanges()
                return@InputTransformation
            }
            // A key settles before the field sees it, but text can come without one (an input method,
            // a drop). It cannot wait here: it is put in at the selection once the paste lands.
            if (pastes?.hasPending == true) {
                val typed = if (changes.changeCount == 1 && changes.getOriginalRange(0) == originalSelection) {
                    changes.getRange(0).let { asCharSequence().subSequence(it.min, it.max).toString() }
                } else {
                    null // Not text typed over the selection (a deletion, an input method step): dropped.
                }
                revertAllChanges()
                if (!typed.isNullOrEmpty()) pastes.runAfterPastes { typeRef[0]?.invoke(typed) }
                return@InputTransformation
            }
            // This runs before the edit lands, so the state still has the composition as it was.
            val start = compositionStart[0]
            if (state.composition != null && start != null) {
                session.markComposed(start)
            } else {
                settleCommitted(originalText.toString())
                compositionStart[0] = session.checkpoint(originalText.toString(), originalSelection)
            }
            val ch = changes
            val edits = (0 until ch.changeCount).map { i ->
                val orig = ch.getOriginalRange(i)
                val now = ch.getRange(i)
                TextRangeEdit(orig.min, orig.length, asCharSequence().subSequence(now.min, now.max).toString())
            }
            // An input method replaces the whole text at each step. Place its edit from the composition
            // (or the selection) it worked on, never from a diff of the two strings.
            val whole = edits.singleOrNull()?.takeIf { it.start == 0 && it.removedLength == originalText.length }
            val placed = whole?.let {
                InPlaceComposition.located(originalText, asCharSequence(), state.composition ?: originalSelection, selection)
            }
            session.recordInput(placed?.let(::listOf) ?: edits, originalText.toString(), originalSelection, asCharSequence().toString()) { role() }
        }
    }

    fun textLayout(): StageTextLayout? = registry?.textLayoutOf(editingNodeId)

    // An input method's composition (Japanese kana, the macOS accent popup) is not text yet. The stage
    // shows it while it is composed. Anything else that uses the session first settles it: an open
    // composition is thrown away, with the text it replaced and its steps in the history, as if it never
    // began; a committed one becomes one plain edit. A Korean input method commits each syllable in the same
    // step that begins the next one, so one composition can hold committed text too: that text stays.
    fun settleComposition() {
        val start = compositionStart[0]
        if (state.composition == null || start == null) return settleCommitted(state.text.toString())
        compositionStart[0] = null
        val committed = state.composition?.let { InPlaceComposition.committedPart(InPlaceComposition.combined(session.editsSince(start), state.text), it) }
        session.rollBack(start)
        val text = committed?.applyTo(start.text) ?: start.text
        committed?.let { session.recordInput(listOf(it), start.text, start.selection, text) { role() } }
        state.edit {
            replace(0, length, text)
            selection = committed?.let { TextRange(it.start + it.insertedText.length) } ?: start.selection
        }
    }

    fun flushPreview() {
        if (controller.inlineEditingNodeId != editingNodeId) return
        controller.previewInlineTextEdits(capturedEdits = session.edits.toList(), finalText = state.text.toString(), formats = session.formats.toList())
    }

    fun restore(snapshot: InPlaceTextSession.Snapshot?) {
        snapshot ?: return
        state.edit {
            replace(0, length, snapshot.text)
            selection = snapshot.selection
        }
    }

    // ⌘Z / ⇧⌘Z step through the session's own history: typing bursts and format edits.
    fun undo() {
        if (!settle()) return
        settleComposition()
        restore(session.undo(state.text.toString(), state.selection))
    }
    fun redo() {
        if (!settle()) return
        settleComposition()
        restore(session.redo(state.text.toString(), state.selection))
    }

    // ⌘B, ⌘I and ⌘U format the selected characters. At a collapsed caret they set the style of the text typed next.
    // The text field drops its selection when it loses focus; the toolbar keeps formatting the one it had.
    var heldSelection by remember { mutableStateOf<TextRange?>(null) }

    // The toolbar's ⌘Z / ⇧⌘Z: the same history, stepped from the selection the toolbar holds, which then holds the result.
    fun stepFromToolbar(step: (String, TextRange) -> InPlaceTextSession.Snapshot?) {
        if (!settle()) return
        settleComposition()
        val snapshot = step(state.text.toString(), heldSelection ?: state.selection) ?: return
        restore(snapshot)
        if (heldSelection != null) heldSelection = snapshot.selection
    }

    fun toggle(toggle: TextFormatToggle) {
        if (!settle()) return
        settleComposition()
        flushPreview() // The format applies to the text as it is now, last keystroke included.
        val payload = controller.inlineEditingPayload() ?: return
        if (payload.value.plainText != state.text.toString()) return
        val base = role(payload)
        val sel = heldSelection ?: state.selection
        if (sel.collapsed) {
            // The font and italic chosen for the text typed next decide about Bold, not those of the text around the caret.
            val font = session.pendingValueAt(TextFormat.Font::class.java, sel.start) as TextFormat.Font?
            val italic = session.pendingAt(TextFormatToggle.Italic, sel.start)
            val (text, at) = if (toggle == TextFormatToggle.Bold) RichTextFormatEdits.typedAt(payload, sel.start, font, italic, base) to 0 else payload to sel.start
            if (!RichTextFormatEdits.canToggle(text, at, at, toggle, base)) return
            session.togglePending(toggle, sel.start, RichTextFormatEdits.isApplied(text, at, at, toggle, base))
        } else if (RichTextFormatEdits.canToggle(payload, sel.min, sel.max, toggle, base)) {
            val format = RichTextFormatEdits.toggled(payload, sel.min, sel.max, toggle, base)
            session.format(state.text.toString(), sel, sel.min, sel.max, format, base)
        }
    }

    // The toolbar's colour, size, font and style on the selection. At a collapsed caret, colour, size and
    // font set the style of the next text typed (as the format keys do); a style is always for the whole block.
    fun applyFormat(format: TextFormat) {
        if (!settle()) return
        settleComposition()
        flushPreview()
        val payload = controller.inlineEditingPayload() ?: return
        val text = state.text.toString()
        if (payload.value.plainText != text) return
        val sel = heldSelection ?: state.selection
        when {
            format is TextFormat.Style -> session.format(text, sel, 0, text.length, format, role(payload))
            sel.collapsed -> session.setPending(format, sel.start)
            else -> session.format(text, sel, sel.min, sel.max, format, role(payload))
        }
    }

    // Puts [text] in place of [range] (the selection by default), leaving the caret after it, and returns the caret.
    // Undo takes back an [ownStep] alone, without the text typed around it.
    fun replaceRange(text: String, range: TextRange? = null, ownStep: Boolean = false): Int {
        settleComposition()
        val selection = state.selection
        val before = state.text.toString()
        val target = (range ?: selection).let { TextRange(it.min.coerceIn(0, before.length), it.max.coerceIn(0, before.length)) }
        val after = before.substring(0, target.min) + text + before.substring(target.max)
        val edit = TextRangeEdit(target.min, target.length, text)
        session.recordInput(listOf(edit), before, selection, after, ownStep) { role() }
        state.edit {
            replace(target.min, target.max, text)
            this.selection = TextRange(target.min + text.length)
        }
        return target.min + text.length
    }

    // Deletes the selection, or from the caret to [edge] of its line on the slide. A paste or a key of this same
    // frame is not drawn yet, and by the old lines this could delete another line: then it waits for the new ones.
    fun deleteToEdge(edge: InPlaceTextGeometry.LineEdge) {
        val selection = state.selection
        val text = state.text.toString()
        fun deleteIfDrawn(): Boolean {
            val layout = textLayout()?.layout?.takeIf { it.layoutInput.text.text == text } ?: return false
            val deleted = InPlaceTextGeometry.deletedToEdge(layout, selection, edge)
            if (!deleted.collapsed) replaceRange("", deleted)
            return true
        }
        if (!selection.collapsed) {
            replaceRange("")
        } else if (!deleteIfDrawn()) {
            scope.launch {
                withTimeoutOrNull(LINES_TIMEOUT_MS) {
                    do {
                        withFrameNanos { }
                        // Another key came first, or the session ended.
                        val changed = state.text.toString() != text || state.selection != selection || state.composition != null
                    } while (!changed && controller.inlineEditingNodeId == editingNodeId && !deleteIfDrawn())
                }
            }
        }
    }
    typeRef[0] = { text -> if (controller.inlineEditingNodeId == editingNodeId) replaceRange(text) }

    // Every paste key (StudioActions.PasteText) pastes through here; the field's own paste never runs.
    // The clipboard is read on a background thread, so a slow clipboard (one shared with another
    // device) does not stop the UI. Everything else that changes the session settles first (see settle),
    // and the ways out of the session wait for it, so an Esc or ⌘⏎ pressed right after ⌘V keeps it.
    val pastes = remember(editingNodeId) {
        InPlacePastes(
            scope = scope,
            read = { clipboard.getClipEntry()?.plainText() },
            // The range selected when the paste started: a blur since then has dropped the field's selection.
            apply = { text, range -> if (controller.inlineEditingNodeId == editingNodeId) replaceRange(text, range, ownStep = true) else range.max },
        ).also { pastesRef[0] = it }
    }

    // Esc, ⌘⏎, Tab away or a click elsewhere: the typed text is kept, and the node stays selected.
    fun finish() {
        pastes.afterPastes {
            if (controller.inlineEditingNodeId != editingNodeId) return@afterPastes
            controller.saveInlineTextEdit() // Through the flush below, which settles a composition first.
            latestRestore?.invoke()
        }
    }

    fun select(range: TextRange) {
        val length = state.text.length
        state.edit { selection = TextRange(range.start.coerceIn(0, length), range.end.coerceIn(0, length)) }
    }

    // A deck mark over the selection (the whole text at a collapsed caret): on, or off when one covers it. One session step.
    fun toggleMarkOnSelection(style: String) {
        if (!settle()) return
        settleComposition() // The mark covers what the selection was before any thrown-away composition.
        flushPreview()
        val payload = controller.inlineEditingPayload() ?: return
        val text = state.text.toString()
        if (payload.value.plainText != text) return
        val sel = heldSelection ?: state.selection
        val on = !StageTextMarks.isOn(controller, editingNodeId, style, sel.min, sel.max)
        session.mark(text, sel, sel.min, sel.max, style, on, role(payload))
    }

    // Any way out of the session (a slide or node change, a mode switch) first writes the last keystroke.
    DisposableEffect(controller, editingNodeId) {
        // A way out that cannot wait (a slide change, a mode switch) still keeps a paste that is reading.
        val flush: () -> List<InPlaceTextSession.Snapshot> = {
            pastes.awaitBlocking()
            settleComposition()
            flushPreview()
            session.history(state.text.toString())
        }
        controller.inlineEditFlush = flush
        onDispose {
            if (controller.inlineEditFlush === flush) controller.inlineEditFlush = null
            controller.closeInlineEditIfTextIsGone() // The stage itself can go with the last slide.
        }
    }
    LaunchedEffect(editingNodeId) {
        runCatching { focusRequester.requestFocus() }
        // A double-click selects the word under the pointer in the rendered layout.
        // The editor is placed after its first composition: wait for that layout pass.
        val coords = if (start?.nodeId != editingNodeId) null else editorCoords
            ?: withTimeoutOrNull(START_PLACEMENT_TIMEOUT_MS) { snapshotFlow { editorCoords }.filterNotNull().first() }
        val text = textLayout()
        if (start != null && text != null && coords != null) {
            InPlaceTextGeometry.wordUnder(text.layout, start.pointPx, { text.targetToLocal(coords, it) }, slack = Float.MAX_VALUE)?.let(::select)
        }
        // At most one preview write per frame: keystrokes that arrive within one frame are written
        // together at the start of the next. A save writes any pending keystroke first (flushPreview).
        // A format edit, an undo or a redo can leave the text as it was: the session's version tells them apart.
        snapshotFlow { state.text.toString() to session.version }.conflate().collect {
            withFrameNanos { }
            flushPreview()
        }
    }
    // A reload of the deck file (an agent's edit, for example) can change this text before anything is
    // typed. The session takes the new text, or the first key would write the old text back over it.
    LaunchedEffect(editingNodeId) {
        snapshotFlow { controller.store.externalChangeRevision }.collect {
            if (pastes.hasPending || session.formats.isNotEmpty() || state.text.toString() != controller.inlineOriginalText) return@collect
            val text = controller.adoptReloadedInlineText() ?: return@collect
            session.clear()
            state.edit {
                replace(0, length, text)
                placeCursorAtEnd()
            }
        }
    }
    // The deck became read-only (its file got a newer format, for example) with no typed text to keep: it would
    // refuse what is typed from now on, and the stage would not show it. A session with typed text goes on.
    LaunchedEffect(editingNodeId) {
        snapshotFlow { controller.store.isReadOnly && !controller.isLiveTextEditOpen }.first { it }
        if (controller.inlineEditingNodeId != editingNodeId) return@LaunchedEffect
        controller.saveInlineTextEdit()
        latestRestore?.invoke()
    }
    // An outside change can delete this element or its slide: there is nothing left to edit or to save.
    LaunchedEffect(editingNodeId) {
        snapshotFlow { controller.isInlineEditedTextGone() }.collect { gone ->
            if (gone && controller.closeInlineEditIfTextIsGone()) latestRestore?.invoke()
        }
    }

    if (toolbar != null) {
        val toggleSelection: (TextFormatToggle) -> Unit = { toggle(it) }
        val frame by rememberUpdatedState(fallbackBoundsPx)
        val target = remember(editingNodeId) {
            object : InPlaceFormatTarget {
                override val selection: TextRange get() = heldSelection ?: state.selection
                override val revision: Int get() = session.version
                override fun toggle(toggle: TextFormatToggle) = toggleSelection(toggle)
                override fun apply(format: TextFormat) = applyFormat(format)
                override fun toggleMark(style: String) = toggleMarkOnSelection(style)
                override fun markOn(style: String): Boolean = selection.let { StageTextMarks.isOn(controller, editingNodeId, style, it.min, it.max) }
                override fun pendingAt(toggle: TextFormatToggle): Boolean? = selection.let { session.pendingAt(toggle, it.start).takeIf { _ -> it.collapsed } }
                override fun pendingValue(kind: Class<out TextFormat>): TextFormat? =
                    selection.let { session.pendingValueAt(kind, it.start).takeIf { _ -> it.collapsed } }
                override val hasTextFocus: Boolean get() = textFocused[0]
                // From the toolbar the field has no selection of its own: step from the held one and keep holding the result.
                override fun undo() = stepFromToolbar { text, sel -> session.undo(text, sel) }
                override fun redo() = stepFromToolbar { text, sel -> session.redo(text, sel) }
                override fun holdSelection() {
                    heldSelection = state.selection
                }
                override fun focusText() {
                    if (!settle()) return
                    heldSelection?.let { held -> state.edit { selection = TextRange(held.start.coerceAtMost(length), held.end.coerceAtMost(length)) } }
                    runCatching { focusRequester.requestFocus() }
                }
                override fun bounds(): Pair<Rect, Rect?>? {
                    // Without the drawn text (no renderer yet), the node's frame stands in, as for the field itself.
                    val text = textLayout() ?: return frame to null
                    val coords = editorCoords ?: return frame to null
                    val m = InPlaceTextGeometry.affineFrom { text.localToTarget(coords, it) } ?: return frame to null
                    return InPlaceTextGeometry.mappedBounds(text.layout, m) to selectionBounds(text.layout, state.selection, m)
                }
            }
        }
        DisposableEffect(toolbar, target) {
            toolbar.editor = target
            onDispose { if (toolbar.editor === target) toolbar.editor = null }
        }
    }

    // The field and the hit box cover the drawn text. They read its layout when they are placed, not
    // here: each keystroke reflows the text, and the editor (with its field) must not recompose for it.
    val latestFallback by rememberUpdatedState(fallbackBoundsPx)
    fun boundsPx(): Rect {
        val current = textLayout() ?: return latestFallback
        val coords = editorCoords ?: return latestFallback
        val m = InPlaceTextGeometry.affineFrom { current.localToTarget(coords, it) } ?: return latestFallback
        return InPlaceTextGeometry.mappedBounds(current.layout, m)
    }
    val boundsModifier = Modifier.layout { measurable, constraints ->
        val b = boundsPx()
        val placeable = measurable.measure(Constraints.fixed(b.width.roundToInt().coerceAtLeast(1), b.height.roundToInt().coerceAtLeast(1)))
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(b.left.roundToInt(), b.top.roundToInt()) }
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
                    except = setOf(
                        StudioActions.SaveEdit, StudioActions.ClickerStart, StudioActions.AddHighlight, StudioActions.AddUnderline,
                        StudioActions.FocusTextToolbar,
                    ),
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
                    // The same direction as the text on the stage, so ← and → move the caret to the side they name.
                    textStyle = JewelTheme.defaultTextStyle.copy(textDirection = TextDirection.Content),
                    lineLimits = TextFieldLineLimits.MultiLine(),
                    modifier = Modifier
                        .fillMaxSize()
                        // The field's own keys (typing, arrows, Backspace, ⌘A) settle a pending paste first, so
                        // they act after it. While leaving waits for a paste, they do nothing. The editor's key
                        // actions run before this and settle themselves.
                        .onPreviewKeyEvent { ev ->
                            when {
                                ev.type != KeyEventType.KeyDown || ev.key in ModifierKeys -> false
                                pastes.finishing -> true
                                else -> {
                                    if (pastes.hasPending) pastes.awaitBlocking()
                                    false
                                }
                            }
                        }
                        .focusRequester(focusRequester)
                        .onFocusChanged { st ->
                            textFocused[0] = st.isFocused
                            controller.textInputHasFocus = st.isFocused || toolbar?.keepsSession() == true
                            if (st.isFocused) {
                                focusSeen[0] = true
                                heldSelection = null
                            } else if (focusSeen[0] && windowInfo.isWindowFocused && controller.inlineEditingNodeId == editingNodeId &&
                                toolbar?.keepsSession() != true
                            ) {
                                // Focus moved elsewhere in this window (Tab, the inspector, the timeline): save,
                                // and leave the keyboard where it went. A paste still reading lands first.
                                pastes.afterPastes {
                                    if (controller.inlineEditingNodeId != editingNodeId) return@afterPastes
                                    onBlurSave()
                                    controller.saveInlineTextEdit()
                                }
                            }
                        }
                        .trackAuthoringTextInputFocus()
                        // ⌥Tab types a tab as Enter types a new line: through the session, or leaving would drop it.
                        .multiLineTextFieldTabKeys(state) { if (state.composition == null && settle()) replaceRange("\t") }
                        // Up and Down, the line start and end keys, and the keys that delete up to there follow
                        // the slide's own line breaks, not the hidden field's. Shift extends the selection from its anchor.
                        .onPreviewKeyEvent { ev ->
                            // While an input method composes, its own keys move inside the composition.
                            if (state.composition != null) return@onPreviewKeyEvent false
                            val lines = InPlaceTextGeometry.lineStepKey(ev.key, ev.isMetaPressed, ev.isCtrlPressed, ev.isAltPressed, IsMac)
                            val lineEdge = InPlaceTextGeometry.lineEdgeKey(ev.key, ev.isMetaPressed, ev.isCtrlPressed, ev.isAltPressed, IsMac)
                            val deletesTo = InPlaceTextGeometry.deleteToEdgeKey(
                                ev.key, ev.isMetaPressed, ev.isCtrlPressed, ev.isAltPressed, ev.isShiftPressed, IsMac,
                            )
                            if (lines == null && lineEdge == null && deletesTo == null) return@onPreviewKeyEvent false
                            val layout = textLayout()?.layout ?: return@onPreviewKeyEvent false
                            if (ev.type == KeyEventType.KeyDown && deletesTo != null) {
                                deleteToEdge(deletesTo)
                            } else if (ev.type == KeyEventType.KeyDown) {
                                val sel = state.selection
                                val text = state.text.toString()
                                val to = if (lineEdge != null) {
                                    InPlaceTextGeometry.lineEdge(layout, sel.end, lineEdge)
                                } else {
                                    val x = column.x?.takeIf { column.selection == sel && column.text == text }
                                        ?: InPlaceTextGeometry.columnX(layout, sel.end)
                                    InPlaceTextGeometry.verticalMove(layout, sel.end, lines ?: 0, x)
                                        .also { column.x = x }
                                }
                                select(if (ev.isShiftPressed) TextRange(sel.start, to) else TextRange(to))
                                if (lineEdge != null) column.x = null else column.keep(state.selection, text)
                            }
                            true
                        }
                        // Enter types a new line and never ends the session. Once per press: the Enter
                        // that opened the editor stays held without typing into it.
                        .claimShortcut(EnterStroke, repeatPolicy = OnceUntilRelease) {
                            // Enter that confirms a composition belongs to the input method.
                            if (state.composition == null && settle()) replaceRange("\n")
                        }
                        .shortcut(StudioActions.SaveEdit, repeatPolicy = OnceUntilRelease, onInvoke = ::finish)
                        .shortcut(StudioActions.AddHighlight, repeatPolicy = OnceUntilRelease) { toggleMarkOnSelection(MarkStyles.HIGHLIGHTER) }
                        .shortcut(StudioActions.AddUnderline, repeatPolicy = OnceUntilRelease) { toggleMarkOnSelection(MarkStyles.UNDERLINE) }
                        .shortcut(StudioActions.ToggleBold, repeatPolicy = OnceUntilRelease) { toggle(TextFormatToggle.Bold) }
                        .shortcut(StudioActions.ToggleItalic, repeatPolicy = OnceUntilRelease) { toggle(TextFormatToggle.Italic) }
                        .shortcut(StudioActions.ToggleTextUnderline, repeatPolicy = OnceUntilRelease) { toggle(TextFormatToggle.Underline) }
                        // ⌥F10 / Alt+F10 moves the keyboard to the floating toolbar; its Esc gives it back here.
                        .shortcut(StudioActions.FocusTextToolbar, enabled = toolbar != null, repeatPolicy = OnceUntilRelease) { if (settle()) toolbar?.focusToolbar() }
                        // Every paste key of the keymap (⌘V, Shift+Insert, the Paste key) pastes through `pastes`.
                        // Pastes in a row, with nothing in between, queue; a paste somewhere else settles first.
                        .shortcut(StudioActions.PasteText) {
                            if (!pastes.finishing && (pastes.chainsAt(state.selection) || settle())) pastes.paste(state.selection)
                        }
                        // The session's own history, not the field's, so format edits undo too.
                        .shortcut(StudioActions.Undo, onInvoke = ::undo)
                        .shortcut(StudioActions.Redo, onInvoke = ::redo)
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
                        // A press moves the caret: a paste still reading lands first.
                        if (!settle()) return@awaitEachGesture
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
                            clicks == 2 -> InPlaceTextGeometry.wordUnder(text.layout, down.position, toLocal) ?: TextRange(offset)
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
        for (segment in InPlaceComposition.underline(layout, c)) {
            drawLine(accent, m.map(segment.from), m.map(segment.to), strokeWidth = strokePx * 1.5f)
        }
    }
    if (start == end) {
        val caret = InPlaceTextGeometry.caretRect(layout, end)
        val top = m.map(Offset(caret.left, caret.top))
        val bottom = m.map(Offset(caret.left, caret.bottom))
        drawLine(halo, top, bottom, strokeWidth = strokePx * 4f)
        drawLine(accent, top, bottom, strokeWidth = strokePx * 2f)
    }
}

/** The selection, or the caret when it is collapsed, mapped through [m] to the overlay's pixels. */
private fun selectionBounds(layout: TextLayoutResult, selection: TextRange, m: Matrix): Rect {
    val length = layout.layoutInput.text.length
    val local = if (selection.collapsed) {
        InPlaceTextGeometry.caretRect(layout, selection.end)
    } else {
        layout.getPathForRange(selection.min.coerceIn(0, length), selection.max.coerceIn(0, length)).getBounds()
    }
    val corners = listOf(local.topLeft, local.topRight, local.bottomRight, local.bottomLeft).map(m::map)
    return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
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
// Keys that only change what the next key means: pressing them does not settle a paste.
private val ModifierKeys = setOf(
    Key.ShiftLeft, Key.ShiftRight, Key.CtrlLeft, Key.CtrlRight, Key.AltLeft, Key.AltRight,
    Key.MetaLeft, Key.MetaRight, Key.CapsLock, Key.Function,
)
private val OnceUntilRelease = ShortcutRepeatPolicy.OnceUntilRelease
private val IsMac = DocumentElementAuthoringOps.isMacOs()

/** The clipboard's plain text with `\n` for every line break, or null when it has none. */
@OptIn(ExperimentalComposeUiApi::class)
private fun ClipEntry.plainText(): String? = try {
    (asAwtTransferable?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }?.getTransferData(DataFlavor.stringFlavor) as? String)
        ?.withLineFeedsOnly()
} catch (_: UnsupportedFlavorException) {
    null
} catch (_: IOException) {
    null
} catch (_: IllegalStateException) {
    null
}
