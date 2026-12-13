package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/** A Duplicate: the copies it made, the elements it copied, and the primary one among them. */
internal class DuplicateOrigin(
    val copyIds: Set<String>,
    val sourceIds: Set<String>,
    val primarySourceId: String?,
)

private const val MAX_DUPLICATE_ORIGINS = 64

/** Remembers that Duplicate made [copyIds] from [sourceIds], so Undo can select the originals again. */
internal fun DocumentElementInspectorController.recordDuplicate(
    copyIds: Collection<String>,
    sourceIds: Collection<String>,
    primarySourceId: String?,
) {
    duplicateOrigins.addLast(DuplicateOrigin(copyIds.toSet(), sourceIds.toSet(), primarySourceId))
    while (duplicateOrigins.size > MAX_DUPLICATE_ORIGINS) duplicateOrigins.removeFirst()
}

/**
 * Removes selected ids that no longer exist on the active slide, for example after Undo or Redo
 * removed the element. When no selected element is left and the removed ones were copies made by
 * Duplicate, it selects the original elements again.
 *
 * Returns whether the selection changed.
 */
fun DocumentElementInspectorController.pruneMissingSelection(): Boolean {
    val selected = selectedNodeIds
    if (selected.isEmpty()) return false
    val slide = activeSlide()
    val exists = { id: String -> slide != null && DocumentThemeResolver.findNode(slide.nodes, id) != null }
    val surviving = selected.filterTo(LinkedHashSet(), exists)
    if (surviving.size == selected.size) return false
    if (surviving.isEmpty()) {
        val origin = duplicateOrigins.lastOrNull { origin -> origin.copyIds.any { it in selected } }
        val sources = origin?.sourceIds?.filterTo(LinkedHashSet(), exists).orEmpty()
        if (sources.isNotEmpty()) {
            selectNodes(sources, primaryId = origin?.primarySourceId?.takeIf { it in sources })
            return true
        }
    }
    selectNodes(surviving, primaryId = selectedNodeId?.takeIf { it in surviving })
    return true
}
