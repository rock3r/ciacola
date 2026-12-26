package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/**
 * A Duplicate: the document it committed, the copies it made, the elements it copied, and the
 * primary one among them. [resultDocument] ties the record to that one history step: the store
 * restores the same document instance on Redo, and no other edit can produce it.
 */
internal class DuplicateOrigin(
    val resultDocument: DeckDocument,
    val copyIds: Set<String>,
    val sourceIds: Set<String>,
    val primarySourceId: String?,
)

private const val MAX_DUPLICATE_ORIGINS = 64

/**
 * Remembers that the Duplicate that just committed made [copyIds] from [sourceIds], so undoing that
 * step can select the originals again.
 */
internal fun DocumentElementInspectorController.recordDuplicate(
    copyIds: Collection<String>,
    sourceIds: Collection<String>,
    primarySourceId: String?,
) {
    duplicateOrigins.addLast(DuplicateOrigin(store.document, copyIds.toSet(), sourceIds.toSet(), primarySourceId))
    while (duplicateOrigins.size > MAX_DUPLICATE_ORIGINS) duplicateOrigins.removeFirst()
}

/**
 * Removes selected elements that a reload of the deck file removed, as [pruneMissingSelection] does after
 * Undo. A reload can also rename or remove the slide on stage. Then the active slide id is out of date
 * until the stage says which slide it shows, and [DocumentElementInspectorController.selectLocation]
 * prunes against that slide, so this changes nothing. An open stage text edit whose text is gone ends
 * itself and prunes the selection ([closeInlineEditIfTextIsGone]).
 */
fun DocumentElementInspectorController.pruneSelectionAfterReload(): Boolean {
    val slide = activeSlide()
    if (slide != null && slide.id != activeSlideId) return false
    if (isInlineEditedTextGone()) return false
    return pruneMissingSelection()
}

/**
 * Removes selected ids that no longer exist on the active slide, for example after Undo or Redo
 * removed the element.
 *
 * [undoneDocument] is the document an Undo just left. When it is the document a Duplicate
 * committed (so that Undo reverted exactly that Duplicate) and no selected element is left, it
 * selects the original elements again. Pass `null` after Redo.
 *
 * Returns whether the selection changed.
 */
fun DocumentElementInspectorController.pruneMissingSelection(undoneDocument: DeckDocument? = null): Boolean {
    val selected = selectedNodeIds
    if (selected.isEmpty()) return false
    val slide = activeSlide()
    val exists = { id: String -> slide != null && DocumentThemeResolver.findNode(slide.nodes, id) != null }
    val surviving = selected.filterTo(LinkedHashSet(), exists)
    if (surviving.size == selected.size) return false
    if (surviving.isEmpty()) {
        val origin = undoneDocument?.let { undone ->
            duplicateOrigins.lastOrNull { it.resultDocument === undone && it.copyIds.any { id -> id in selected } }
        }
        val sources = origin?.sourceIds?.filterTo(LinkedHashSet(), exists).orEmpty()
        if (sources.isNotEmpty()) {
            selectNodes(sources, primaryId = origin?.primarySourceId?.takeIf { it in sources })
            return true
        }
    }
    selectNodes(surviving, primaryId = selectedNodeId?.takeIf { it in surviving })
    return true
}
