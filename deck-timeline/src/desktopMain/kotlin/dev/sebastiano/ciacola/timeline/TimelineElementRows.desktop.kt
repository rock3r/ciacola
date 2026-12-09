package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry

/**
 * The rows the timeline panel lists: one row per element and slide.
 *
 * The planner makes one track for each build of an element and one for each cross-slide move
 * (Magic Move) out of the slide. The panel shows all of an element's tracks on a slide in a single
 * row, so a text Change and the Magic Move that follows it read as one line of motion. Each bar in
 * the merged row keeps its own track id ([TimelineBlockBar.trackId]), so selecting, dragging and
 * the Animate pane still work on one build or move at a time.
 *
 * Only element tracks merge: slide-wide transition tracks, specimen parameter tracks and loop rows
 * stay as they are. A row with one track keeps its own label; a merged row shows the element's
 * name from [elementName], then the types of its tracks in time order (`Change · Magic Move`).
 *
 * The merged row takes the id, the position and the category of the element's first track.
 *
 * Rows merge per slide they are listed under ([TimelineTrackRow.sceneIndex]). A transition track is
 * listed under the slide it leaves, except in the `Slide` scope, which also lists the transition
 * into the slide under that slide (see [filterTracksForScope]). There a Magic Move or an entrance
 * joins the element's row on the slide it arrives on: those tracks use the arriving slide's node id.
 */
internal fun groupTrackRowsByElement(
    rows: List<TimelineTrackRow>,
    refs: Map<String, DocumentTimelineTrackRef>,
    elementName: (DocumentTimelineTrackRef) -> String?,
): List<TimelineTrackRow> {
    val keyed = rows.map { row -> row to refs[row.trackId]?.let { elementRowKey(it, row.sceneIndex) } }
    val members = keyed.mapNotNull { (row, key) -> key?.let { it to row } }.groupBy({ it.first }, { it.second })
    val out = ArrayList<TimelineTrackRow>(rows.size)
    val emitted = HashSet<ElementRowKey>()
    for ((row, key) in keyed) {
        if (key == null) {
            out += row
            continue
        }
        if (!emitted.add(key)) continue
        val group = members.getValue(key)
        if (group.size == 1) {
            out += row
            continue
        }
        val name = refs[row.trackId]?.let(elementName) ?: row.name
        // Types in time order: a transition into the slide is listed last but plays first.
        val kind = group.sortedBy { it.blocks.minOfOrNull(TimelineBlockBar::startMs) ?: Int.MAX_VALUE }
            .mapNotNull { it.kind }.distinct().joinToString(" · ").ifEmpty { null }
        out += row.copy(label = name, name = name, kind = kind, blocks = group.flatMap { it.blocks }.sortedBy { it.startMs })
    }
    return out
}

/** The track ids shown in [this] row: the row's own and those of every bar merged into it. */
internal fun TimelineTrackRow.memberTrackIds(): List<String> =
    (listOf(trackId) + blocks.map { it.trackId }).distinct()

/** The row in [rows] that shows [trackId], as its own id or as one of its bars. */
internal fun List<TimelineTrackRow>.indexOfRowShowing(trackId: String): Int =
    indexOfFirst { row -> row.trackId == trackId || row.blocks.any { it.trackId == trackId } }

/** The id of the row in [this] list that shows [trackId], or `null` when no row shows it. */
internal fun List<TimelineTrackRow>.rowIdShowing(trackId: String): String? =
    getOrNull(indexOfRowShowing(trackId))?.trackId

/**
 * The track a right-click on [this] row acts on. In a merged row each bar is its own build or move,
 * so the menu targets the bar under the pointer ([clickedTrackId]). Without one (a click on the
 * row's label) it targets the row's selected bar, else the row's first track.
 */
internal fun TimelineTrackRow.menuTargetTrackId(clickedTrackId: String?, selectedIds: Collection<String>): String {
    val members = memberTrackIds()
    return clickedTrackId?.takeIf { it in members }
        ?: members.firstOrNull { it in selectedIds }
        ?: trackId
}

/** The element name for a merged row, from the slide the track belongs to. */
internal fun timelineElementName(
    document: DeckDocument,
    specimens: DeckSpecimenRegistry,
    ref: DocumentTimelineTrackRef,
): String? {
    val (slideId, nodeId) = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.slideId to ref.nodeId
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.fromSlideId to ref.nodeId
        else -> return null
    }
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(document, slideId, nodeId)
        ?: (ref as? DocumentTimelineTrackRef.TransitionTrackBar)
            ?.let { DocumentTimelineMutationSupport.findNodeOnSlide(document, it.toSlideId, nodeId) }
    node?.mark?.let { mark ->
        val anchorText = DocumentTimelineMutationSupport.findNodeOnSlide(document, slideId, mark.anchor)?.text?.value?.plainText
        return TimelineDisplayNames.markName(mark, anchorText)
    }
    return TimelineDisplayNames.nodeName(node, nodeId, specimens)
}

private data class ElementRowKey(val sceneIndex: Int, val nodeId: String)

private fun elementRowKey(ref: DocumentTimelineTrackRef, listedSceneIndex: Int?): ElementRowKey? = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> ElementRowKey(ref.sceneIndex, ref.nodeId)
    is DocumentTimelineTrackRef.TransitionTrackBar ->
        // Slide-wide transition tracks (`@transition…`) are not an element.
        if (ref.isSlideWide()) null else ElementRowKey(listedSceneIndex ?: ref.fromSceneIndex, ref.nodeId)
    else -> null
}
