package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkEdits
import dev.sebastiano.ciacola.document.ManualDelayRemapNotice
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.render.resolveDeckTheme

internal fun rectOverlapArea(a: Rect, b: Rect): Float {
    val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
    val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    return if (w > 0f && h > 0f) w * h else 0f
}

/**
 * Coalesces sequential contiguous cursor edits recorded by [InputTransformation] into minimal
 * exact [TextRangeEdit] operations.
 *
 * For example, typing `'i'`, `'t'`, `'e'`, `'m'`, `' '` at UTF-16 offset `0` before `"item"`
 * coalesces into a single `TextRangeEdit(start = 0, removedLength = 0, insertedText = "item ")`
 * rather than transiently fusing `"i"` + `"item"` -> `"iitem"`.
 *
 * A deletion never joins an insertion next to it: as one replacement, the new text would take the
 * style of the deleted text on the stage, and another style once each step is saved on its own.
 */
internal fun coalesceTextRangeEdits(edits: List<TextRangeEdit>): List<TextRangeEdit> {
    if (edits.isEmpty()) return emptyList()
    val out = ArrayList<TextRangeEdit>(edits.size)
    for (next in edits) {
        if (next.removedLength == 0 && next.insertedText.isEmpty()) continue
        val prev = out.lastOrNull()
        if (prev == null) {
            out += next
            continue
        }
        val prevEndAfter = prev.start + prev.insertedText.length
        when {
            // Sequential typing / insertion immediately at the end of the previous edit.
            next.removedLength == 0 && prev.insertedText.isNotEmpty() && next.start == prevEndAfter -> {
                out[out.lastIndex] = prev.copy(insertedText = prev.insertedText + next.insertedText)
            }
            // Sequential backspace inside previously inserted text (shrinking insertedText).
            next.insertedText.isEmpty() &&
                next.start >= prev.start &&
                next.start + next.removedLength == prevEndAfter -> {
                val trimLen = next.removedLength
                val remaining = prev.insertedText.dropLast(trimLen)
                if (remaining.isEmpty() && prev.removedLength == 0) {
                    out.removeAt(out.lastIndex)
                } else {
                    out[out.lastIndex] = prev.copy(insertedText = remaining)
                }
            }
            // Sequential backspace extending before prev.start into original text.
            next.insertedText.isEmpty() &&
                prev.insertedText.isEmpty() &&
                next.start + next.removedLength == prev.start -> {
                out[out.lastIndex] = TextRangeEdit(
                    start = next.start,
                    removedLength = prev.removedLength + next.removedLength,
                    insertedText = "",
                )
            }
            // Sequential forward delete right at prevEndAfter.
            next.insertedText.isEmpty() && prev.insertedText.isEmpty() && next.start == prevEndAfter -> {
                out[out.lastIndex] = prev.copy(removedLength = prev.removedLength + next.removedLength)
            }
            else -> out += next
        }
    }
    return out
}

/**
 * The range edits that turn [oldText] into [finalText]: the coalesced [captured] edits when replaying
 * them reproduces [finalText] (covering a local `⌘Z` inside the field), otherwise one computed edit.
 */
internal fun inlineEditsToApply(oldText: String, captured: List<TextRangeEdit>, finalText: String): List<TextRangeEdit> {
    val coalesced = coalesceTextRangeEdits(captured)
    if (coalesced.isNotEmpty() && replayTextRangeEdits(oldText, coalesced) == finalText) return coalesced
    return listOfNotNull(DocumentThemeResolver.computeTextRangeEdit(oldText, finalText))
}

/** Replays a sequence of [TextRangeEdit]s against [initial] to verify exact final string parity. */
internal fun replayTextRangeEdits(initial: String, edits: List<TextRangeEdit>): String? {
    val sb = StringBuilder(initial)
    for (edit in edits) {
        if (edit.start < 0 || edit.removedLength < 0 || edit.start + edit.removedLength > sb.length) {
            return null
        }
        sb.replace(edit.start, edit.start + edit.removedLength, edit.insertedText)
    }
    return sb.toString()
}

/** Applies coalesced UTF-16 range edits to [doc] when [currentText] matches [oldText], else falls back cleanly. */
internal fun applyInlineRangeEditsToDocument(
    doc: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    oldText: String,
    finalText: String,
    currentText: String?,
    editsToApply: List<TextRangeEdit>,
    allBuilds: Boolean = false,
): Pair<DeckDocument, List<ManualDelayRemapNotice>> {
    if (currentText == null) return doc to emptyList()
    if (currentText != oldText) {
        return if (currentText == finalText) {
            doc to emptyList()
        } else {
            DeckStructureEdits.applyWholeTextReplacement(doc, slideId, nodeId, beat, finalText, allBeats = allBuilds)
        }
    }
    val collectedNotices = mutableListOf<ManualDelayRemapNotice>()
    var current = doc
    for (edit in editsToApply) {
        val (next, notices) = DeckStructureEdits.applyTextRangeEdit(current, slideId, nodeId, beat, edit, allBeats = allBuilds)
        current = next
        collectedNotices += notices
    }
    return current to collectedNotices
}

/**
 * Applies a stage text session to [doc]: its text edits and its [formats], in the order they were
 * made. Text edits between two format edits go through [applyInlineRangeEditsToDocument], so marks
 * and manual fragment delays remap as before; each format edit then applies to the text as it was
 * at that moment. With no format edits this is exactly [applyInlineRangeEditsToDocument].
 *
 * With [allBuilds], the session writes every build step itself. Typed text changes the text on every
 * step, and a step that showed the same text keeps its own formatting. Each format edit is replayed
 * on every step's own formatting ([RichTextFormatEdits.formatTextNodeOnAllBeats]), so only the
 * attribute and the characters the user chose spread, and values that one build step sets for itself
 * stay there.
 * A mark toggle adds or removes `mark` elements ([MarkEdits.setMark]) on the text as it was then.
 */
internal fun applyInlineSessionToDocument(
    doc: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    oldText: String,
    finalText: String,
    edits: List<TextRangeEdit>,
    formats: List<InlineFormatStep>,
    allBuilds: Boolean = false,
    themeName: String? = null,
    // Each build step can set its own text style, so each one resolves the role it inherits.
    roleAt: ((TextPayload) -> TextRoleBase)? = null,
): Pair<DeckDocument, List<ManualDelayRemapNotice>> {
    val stepRoles by lazy { roleAt ?: documentTextRoles(doc, themeName) }
    var current = doc
    var text = oldText
    var used = 0
    val notices = mutableListOf<ManualDelayRemapNotice>()
    fun textTo(target: String, upTo: Int) {
        val slice = edits.subList(used.coerceAtMost(upTo), upTo.coerceIn(0, edits.size))
        val (next, found) = applyInlineRangeEditsToDocument(
            doc = current, slideId = slideId, nodeId = nodeId, beat = beat,
            oldText = text, finalText = target,
            currentText = resolvedNodeText(current, slideId, nodeId, beat),
            editsToApply = if (text == target) emptyList() else inlineEditsToApply(text, slice, target),
            allBuilds = allBuilds,
        )
        current = next
        notices += found
        text = target
        used = upTo.coerceIn(0, edits.size)
    }
    for (step in formats) {
        textTo(step.text, step.afterEdits)
        val mark = step.mark
        val format = step.format
        current = when {
            // A mark is its own element: one mark serves every build step. The text edits after it remap it.
            mark != null -> MarkEdits.setMark(current, slideId, nodeId, mark.style, step.start, step.end, mark.on, beat) ?: current
            format == null -> current
            allBuilds -> RichTextFormatEdits.formatTextNodeOnAllBeats(current, slideId, nodeId, step.text, step.start, step.end, format, stepRoles)
            else -> RichTextFormatEdits.formatTextNode(current, slideId, nodeId, beat, step.start, step.end, format, step.role)
        }
    }
    textTo(finalText, edits.size)
    return current to notices
}

/** What a text payload inherits from its role in [doc]'s theme [themeName] (default: the deck's own), as the stage editor resolves it. */
internal fun documentTextRoles(doc: DeckDocument, themeName: String? = null): (TextPayload) -> TextRoleBase {
    val theme = resolveDeckTheme(doc, themeName)
    val overrides = DocumentThemeResolver.resolveThemeSpec(doc, themeName).typography
    return { resolveTextRoleBase(it, theme, overrides) }
}

/** The text payload of the node being edited on the stage, as it is now on the active build step (live preview included). */
internal fun DocumentElementInspectorController.inlineEditingPayload(): TextPayload? {
    val id = inlineEditingNodeId ?: return null
    val node = DocumentThemeResolver.findNode(activeSlide()?.nodes ?: return null, id) ?: return null
    return JsonMergePatch.resolveNodeAtBeat(node, activeBeat).text
}

/**
 * Puts [newText], typed in the inspector on [beat], on every build step. With [keepStepFormatting] it is
 * written as one edit found from the two texts, so a step that showed the same text keeps its own
 * formatting. In repeated text that edit can be placed on another copy of the same characters.
 */
internal fun applyTextOnAllBuilds(
    doc: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    newText: String,
    keepStepFormatting: Boolean,
): Pair<DeckDocument, List<ManualDelayRemapNotice>> {
    val oldText = if (keepStepFormatting) resolvedNodeText(doc, slideId, nodeId, beat) else null
    if (oldText == null) return DeckStructureEdits.applyWholeTextReplacement(doc, slideId, nodeId, beat = 0, newText = newText, allBeats = true)
    val edit = DocumentThemeResolver.computeTextRangeEdit(oldText, newText) ?: return doc to emptyList()
    return DeckStructureEdits.applyTextRangeEdit(doc, slideId, nodeId, beat, edit, allBeats = true)
}

/** Whether the text being edited on the stage is no longer in the document: its element or its slide was deleted. */
internal fun DocumentElementInspectorController.isInlineEditedTextGone(): Boolean {
    val id = inlineEditingNodeId ?: return false
    val slide = store.document.slides.firstOrNull { it.id == inlineStartSlideId } ?: return true
    return DocumentThemeResolver.findNode(slide.nodes, id)?.text == null
}

/** Closes the stage editor without writing anything when its text is gone. Returns whether it closed. */
internal fun DocumentElementInspectorController.closeInlineEditIfTextIsGone(): Boolean {
    if (!isInlineEditedTextGone()) return false
    cancelInlineTextEdit()
    pruneMissingSelection()
    return true
}

/**
 * Starts the open stage session again from the document's text, when a reload of the deck file changed
 * it before anything was typed. Returns the new text, or `null` when there is nothing to take over.
 */
internal fun DocumentElementInspectorController.adoptReloadedInlineText(): String? {
    if (isLiveTextEditOpen) return null
    val text = inlineEditingPayload()?.value?.plainText?.takeIf { it != inlineOriginalText } ?: return null
    inlineOriginalText = text
    return text
}

/**
 * Ends an open stage text edit and keeps its changes, then closes the editor. Every way out of the
 * editor calls this (Esc, a slide or step change, another selection, an empty-stage click, a mode
 * switch, closing Studio or the deck), so typed text is never dropped.
 *
 * Each step of the session (a typing burst or a format edit) becomes its own document undo step, as
 * in Keynote, so `⌘Z` after leaving takes back the last action, as it does while editing.
 */
fun DocumentElementInspectorController.saveInlineTextEdit() {
    if (inlineEditingNodeId == null) return
    val history = inlineEditFlush?.invoke() // The keystroke typed in this frame is part of the session.
    when {
        liveTextOwner != LiveTextOwner.Stage || !isLiveTextEditOpen -> cancelInlineTextEdit() // Unchanged text: nothing to save.
        history == null -> commitGesture() // No editor to ask for its steps: the preview is one step. Also closes the editor.
        else -> commitInlineSteps(history)
    }
}

/**
 * Rolls back the stage preview and closes the editor, then writes each step between two states of
 * [history] as its own document edit. Each step replays only its own text edits and format edits
 * on the document the previous step left, so marks and manual fragment delays remap step by step.
 */
private fun DocumentElementInspectorController.commitInlineSteps(history: List<InPlaceTextSession.Snapshot>) {
    val id = inlineEditingNodeId ?: return
    val slideId = inlineStartSlideId
    val beat = inlineStartBeat
    var previous = InPlaceTextSession.Snapshot(inlineOriginalText, TextRange.Zero, emptyList(), emptyList())
    cancelInlineTextEdit()
    for (state in history) {
        val edits = state.edits.size
        val formats = state.formats.size
        if (edits < previous.edits.size || formats < previous.formats.size) continue // Not on this line of history.
        if (edits == previous.edits.size && formats == previous.formats.size) continue
        val steps = state.formats.subList(previous.formats.size, formats).map { it.copy(afterEdits = it.afterEdits - previous.edits.size) }
        val typed = continuingEdits(previous, state.edits.subList(previous.edits.size, edits))
        commitInlineEditsInternal(id, previous.text, state.text, slideId, beat, typed, formats = steps)
        previous = state
    }
}

/**
 * The [edits] of the step after [before], ready to be saved on their own. The stage preview joins text
 * typed right after a replacement to that replacement ([coalesceTextRangeEdits]), so a mark over the
 * replaced words covers all of it. A step after a pause or a new line knows only its own edits, and
 * would leave its text outside the mark. So its first edit replaces the text it continues with the
 * same text plus its own, which keeps the mark as the stage showed it.
 */
private fun continuingEdits(before: InPlaceTextSession.Snapshot, edits: List<TextRangeEdit>): List<TextRangeEdit> {
    val next = edits.firstOrNull() ?: return edits
    // The preview never joins edits across a format edit.
    val sinceFormat = before.edits.drop(before.formats.lastOrNull()?.afterEdits ?: 0)
    val last = coalesceTextRangeEdits(sinceFormat).lastOrNull() ?: return edits
    val continues = last.removedLength > 0 && last.insertedText.isNotEmpty() &&
        next.removedLength == 0 && next.start == last.start + last.insertedText.length
    if (!continues) return edits
    return listOf(TextRangeEdit(last.start, last.insertedText.length, last.insertedText + next.insertedText)) + edits.drop(1)
}

/**
 * Saves every open live text edit into the document, whichever editor owns it: the stage session
 * (as Save does) and then the inspector Text field's edit. Leaving the deck (quit, closing the
 * window, switching or opening a deck) and starting Present call this first, before anything
 * cancels gestures or flushes, so typed text is never cancelled on the way out.
 */
fun DocumentElementInspectorController.saveOpenTextEdits() {
    saveInlineTextEdit()
    commitLiveTextEdit()
}

/** Which editor owns the open live text transaction: the stage text editor or the inspector Text field. */
enum class LiveTextOwner { Stage, Inspector }

internal data class LiveTextEdit(val owner: LiveTextOwner, val notices: List<ManualDelayRemapNotice>)
