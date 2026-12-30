package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.HistoryTarget
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * Where an Undo or Redo changed the deck: the slide and Build Step to show, and the elements to
 * select. `null` when the change is deck-wide (the theme) and the stage stays where it is.
 */
internal data class HistoryReveal(val slideId: String, val beat: Int, val nodeIds: Set<String>)

/** Where the Studio is now, for the undo step of an edit that starts now. */
internal fun StudioWorkspaceController.currentHistoryTarget(): HistoryTarget = HistoryTarget(
    slideId = presentedSlideId,
    beat = elementController.activeBeat,
    nodeIds = elementController.selectedNodeIds.toSet(),
)

/**
 * What an Undo or Redo from [before] to [after] should show, as Keynote and Figma do:
 * - the slide: the one the edit was made on ([target]) when the step changed it, else the first
 *   slide the step added, else the first it changed, else the edit's slide when only the slide order
 *   changed. A slide that plays goes before one that is skipped. A step that changed no slide (the
 *   theme) shows nothing new.
 * - the Build Step: the one the edit was made on, on that slide; else the first.
 * - the elements: those the step added or changed on that slide; when it only removed elements,
 *   those selected when the edit was made. Only elements that exist after the step count. A slide that
 *   the step added comes with nothing selected: `Delete` or `Copy` right after it would otherwise act on
 *   everything on the slide.
 */
internal fun historyReveal(target: HistoryTarget?, before: DeckDocument, after: DeckDocument): HistoryReveal? {
    val beforeSlides = before.slides.associateBy { it.id }
    val changed = after.slides.filter { beforeSlides[it.id] != it }
    val addedFirst = changed.sortedBy { it.id in beforeSlides }
    val recorded = target?.slideId?.let { id -> after.slides.firstOrNull { it.id == id } }
    val slide = when {
        recorded != null && recorded in changed -> recorded
        changed.isNotEmpty() -> addedFirst.firstOrNull { !it.skipped } ?: addedFirst.first()
        before.slides.map { it.id } != after.slides.map { it.id } -> recorded
        else -> null
    } ?: return null
    val beat = if (slide.id == target?.slideId) target.beat.coerceIn(0, slide.beats.lastIndex.coerceAtLeast(0)) else 0
    val beforeSlide = beforeSlides[slide.id] ?: return HistoryReveal(slide.id, beat, emptySet())
    val afterNodes = flatten(slide.nodes)
    val beforeNodes = flatten(beforeSlide.nodes)
    val touched = changedNodeIds(beforeNodes, afterNodes, slide)
    val nodeIds = touched.ifEmpty { target?.nodeIds.orEmpty().filterTo(LinkedHashSet()) { it in afterNodes } }
    return HistoryReveal(slide.id, beat, nodeIds)
}

/**
 * Elements added or changed. A group does not count when only the elements inside it changed, or
 * when the step only removed or reordered some of them.
 */
private fun changedNodeIds(before: Map<String, NodeSpec>, after: Map<String, NodeSpec>, slide: SlideSpec): Set<String> {
    val changed = after.filter { (id, node) -> before[id]?.withoutChildren() != node.withoutChildren() }.keys
    if (changed.isEmpty()) return emptySet()
    val parents = HashMap<String, String>()
    fun visit(nodes: List<NodeSpec>, parent: String?) {
        for (node in nodes) {
            if (parent != null) parents[node.id] = parent
            visit(node.children, node.id)
        }
    }
    visit(slide.nodes, null)
    val ancestors = changed.flatMapTo(HashSet()) { id -> generateSequence(parents[id]) { parents[it] }.toList() }
    return changed.filterTo(LinkedHashSet()) { it !in ancestors }
}

private fun NodeSpec.withoutChildren(): NodeSpec = if (children.isEmpty()) this else copy(
    stack = stack?.copy(children = emptyList()),
    row = row?.copy(children = emptyList()),
    column = column?.copy(children = emptyList()),
    loupe = loupe?.copy(children = emptyList()),
)

private fun flatten(nodes: List<NodeSpec>): Map<String, NodeSpec> = buildMap {
    fun visit(list: List<NodeSpec>) {
        for (node in list) {
            put(node.id, node)
            visit(node.children)
        }
    }
    visit(nodes)
}

/**
 * Shows [reveal] after an Undo or Redo: moves the stage to its slide and Build Step when it is not
 * there yet, and selects its elements (or nothing). A slide that does not play (skipped) cannot be
 * shown, so the stage stays where it is. While the audience sees the stage, it stays too, and the
 * selection with it: Studio goes to the slide on stage when presenting ends.
 */
internal fun StudioWorkspaceController.showHistoryReveal(reveal: HistoryReveal) {
    val playing = store.document.slides.filter { !it.skipped }
    val sceneIdx = playing.indexOfFirst { it.id == reveal.slideId }
    if (sceneIdx < 0) return
    val moves = presentedSlideId != reveal.slideId || elementController.activeBeat != reveal.beat
    if (moves && isTimelineBackgroundSyncPaused) return
    if (moves) {
        elementController.selectLocation(reveal.slideId, reveal.beat)
        timelineController.updatePresentedLocation(reveal.slideId, sceneIdx, reveal.beat)
        if (timelineController.onPlayheadChanged != null) pendingSlideJump.request(reveal.slideId, reveal.beat)
    }
    elementController.selectNodes(reveal.nodeIds, primaryId = reveal.nodeIds.lastOrNull())
}
