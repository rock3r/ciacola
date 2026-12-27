package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.presenter.sameStep

/**
 * Removes timeline selections that no longer exist in the document, for example after Undo or Redo
 * removed an animation. Rows whose track or loop is gone leave the selection; the primary row moves
 * to the last remaining row. A Build Step header whose step is gone, or a transition header whose
 * slides no longer play one after the other, is cleared.
 *
 * It never changes the stage selection: the stage prunes its own selection. Call it after
 * [DocumentTimelineController.refreshSnapshot], so the snapshot matches the document.
 *
 * Returns whether the selection changed.
 */
fun DocumentTimelineController.pruneMissingSelection(): Boolean {
    val knownRows = snapshot.trackRefsByTrackId.keys + snapshot.snapshot.tracks.map { it.trackId }
    val morph = selectedMorphPhase
    if (morph != null && morph.first !in knownRows) selectedMorphPhase = null
    return when (selection) {
        DocumentTimelineSelection.None -> false
        is DocumentTimelineSelection.BeatHeader -> dropMissingStep()
        is DocumentTimelineSelection.TransitionHeader -> dropMissingTransition()
        is DocumentTimelineSelection.Track, is DocumentTimelineSelection.Loop -> pruneRows(knownRows)
    }
}

/** Clears the selection of a Build Step that no longer exists: Animate would have nothing to show for it. */
private fun DocumentTimelineController.dropMissingStep(): Boolean {
    val sel = selection as? DocumentTimelineSelection.BeatHeader ?: return false
    val slide = store.document.slides.firstOrNull { it.id == sel.slideId }
    return if (slide != null && sel.beatIndex in 0..slide.beats.lastIndex.coerceAtLeast(0)) false else dropSelectionQuietly()
}

/**
 * Keeps the selection on the same Build Step when steps come or go before it: a step has no id, only a
 * number, and Delete would then remove another step. A step that cannot be found leaves the selection.
 */
private fun DocumentTimelineController.followSelectedStep(oldDocument: DeckDocument, newDocument: DeckDocument): Boolean {
    val sel = selection as? DocumentTimelineSelection.BeatHeader ?: return false
    val old = oldDocument.slides.firstOrNull { it.id == sel.slideId }
    val new = newDocument.slides.firstOrNull { it.id == sel.slideId }
    // With as many steps as before, an edit changed them in place.
    if (old == null || new == null || old.beats.size == new.beats.size || sel.beatIndex !in old.beats.indices) return dropMissingStep()
    val step = sameStep(old.stepContents(), sel.beatIndex, new.stepContents()) ?: return dropSelectionQuietly()
    if (step == sel.beatIndex) return false
    selection = sel.copy(beatIndex = step)
    return true
}

/** What each Build Step has, without what an edit of another step can rewrite; `null` for an empty step. */
private fun SlideSpec.stepContents(): List<Any?> {
    val builds = HashMap<Int, MutableList<Pair<String, Build>>>()
    fun visit(node: NodeSpec) {
        for (build in node.builds) builds.getOrPut(build.beat) { ArrayList() } += node.id to build.withoutLinks()
        node.children.forEach(::visit)
    }
    nodes.forEach(::visit)
    return beats.mapIndexed { index, beat ->
        val settings = beat.copy(stagger = beat.stagger?.copy(manual = emptyMap()))
        val played = builds[index].orEmpty()
        if (played.isEmpty() && settings == BeatSpec()) null else settings to played
    }
}

/**
 * Clears the selection of a transition that no longer plays, for example because one of its slides
 * moved. Its settings are stored on the first slide, so an edit would change another transition.
 */
private fun DocumentTimelineController.dropMissingTransition(): Boolean {
    val sel = selection as? DocumentTimelineSelection.TransitionHeader ?: return false
    return if (snapshot.transitionHeader(sel.fromSlideId, sel.toSlideId) != null) false else dropSelectionQuietly()
}

private fun DocumentTimelineController.pruneRows(knownRows: Set<String>): Boolean {
    val rows = selectedTrackIds
    val surviving = rows.filter { it in knownRows }
    if (surviving.size == rows.size) return false
    if (surviving.isEmpty()) return dropSelectionQuietly()
    val current = selection
    val currentPrimary = when (current) {
        is DocumentTimelineSelection.Track -> current.trackId
        is DocumentTimelineSelection.Loop -> "doc:loop:${current.loopId}"
        else -> null
    }
    val primary = currentPrimary?.takeIf { it in surviving } ?: surviving.last()
    val anchor = rowSelection.anchor?.takeIf { it in surviving } ?: primary
    selection = if (primary == currentPrimary) {
        current
    } else {
        val ref = snapshot.trackRefsByTrackId[primary]
        if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
            DocumentTimelineSelection.Loop(ref.loopId)
        } else {
            val firstBlock = snapshot.snapshot.tracks.firstOrNull { it.trackId == primary }?.blocks?.firstOrNull()?.id
            DocumentTimelineSelection.Track(primary, firstBlock)
        }
    }
    if (surviving.size > 1) rowSelection.set(surviving, anchor)
    if (expandedTextTrackId != null && expandedTextTrackId !in knownRows) {
        expandedTextTrackId = null
        selectedFragmentAddress = null
    }
    return true
}

private fun DocumentTimelineController.dropSelectionQuietly(): Boolean {
    selection = DocumentTimelineSelection.None
    expandedTextTrackId = null
    selectedFragmentAddress = null
    return true
}

/**
 * Keeps the selection on the same animations when a re-plan moves them in their element's list, for
 * example when Undo puts back an animation before the selected one, or a reload adds one there. A
 * row id contains the animation's position in that list, so without this the selection would point
 * at another animation. A selected animation that is gone leaves the selection when another one
 * took its position. So does a transition that no longer plays, and a Build Step that is gone. A selected
 * Build Step is followed too, when other steps come or go before it.
 *
 * [before] is the snapshot planned from [oldDocument]; [DocumentTimelineController.snapshot] is
 * already planned from [newDocument]. Like [pruneMissingSelection], it never changes the stage selection.
 */
internal fun DocumentTimelineController.keepSelectionOnSameBuilds(
    before: DocumentTimelineSnapshot,
    oldDocument: DeckDocument,
    newDocument: DeckDocument,
) {
    if (oldDocument === newDocument) return
    if (dropMissingTransition() || followSelectedStep(oldDocument, newDocument)) return
    val rows = selectedTrackIds
    val expanded = expandedTextTrackId
    val morph = selectedMorphPhase
    val changed = HashMap<String, String?>()
    for (id in (rows + listOfNotNull(expanded, morph?.first)).distinct()) {
        val now = rowOfSameBuild(id, before, oldDocument, newDocument)
        if (now != id) changed[id] = now
    }
    if (changed.isEmpty()) return
    fun follow(id: String): String? = if (id in changed) changed[id] else id

    if (morph != null) selectedMorphPhase = follow(morph.first)?.let { it to morph.second }
    val nextExpanded = expanded?.let(::follow)
    if (rows.any { it in changed }) {
        val primary = (selection as? DocumentTimelineSelection.Track)?.trackId
        val nextRows = rows.mapNotNull(::follow)
        if (nextRows.isEmpty()) {
            dropSelectionQuietly()
            return
        }
        val nextPrimary = if (primary == null) null else follow(primary) ?: nextRows.last()
        val nextAnchor = rowSelection.anchor?.let(::follow) ?: nextPrimary ?: nextRows.last()
        // A loop row that is the primary one keeps its place; only the rows around it moved.
        selection = if (nextPrimary == null || nextPrimary == primary) selection else rowSelectionFor(nextPrimary)
        if (nextRows.size > 1) rowSelection.set(nextRows, nextAnchor)
    }
    if (nextExpanded != expanded) {
        expandedTextTrackId = nextExpanded
        if (nextExpanded == null) selectedFragmentAddress = null
    }
}

private fun DocumentTimelineController.rowSelectionFor(rowId: String): DocumentTimelineSelection {
    val ref = snapshot.trackRefsByTrackId[rowId]
    if (ref is DocumentTimelineTrackRef.LoopTrackBar) return DocumentTimelineSelection.Loop(ref.loopId)
    val firstBlock = snapshot.snapshot.tracks.firstOrNull { it.trackId == rowId }?.blocks?.firstOrNull()?.id
    return DocumentTimelineSelection.Track(rowId, firstBlock)
}

/** The row that now shows the animation [rowId] showed in [before]; `null` when it is gone and [rowId] shows another one. */
private fun DocumentTimelineController.rowOfSameBuild(
    rowId: String,
    before: DocumentTimelineSnapshot,
    oldDocument: DeckDocument,
    newDocument: DeckDocument,
): String? {
    val ref = before.trackRefsByTrackId[rowId] as? DocumentTimelineTrackRef.SlideBuildTrack ?: return rowId
    val old = DocumentTimelineMutationSupport.findNodeOnSlide(oldDocument, ref.slideId, ref.nodeId)?.builds ?: return rowId
    val new = DocumentTimelineMutationSupport.findNodeOnSlide(newDocument, ref.slideId, ref.nodeId)?.builds ?: return rowId
    if (old == new || ref.buildIndex !in old.indices) return rowId
    val newIndices = matchBuilds(old, new)
    val index = newIndices[ref.buildIndex]
    if (index == ref.buildIndex) return rowId
    if (index >= 0) {
        // A delivery over several steps has a row on each of them, so the row moves as far as the build did.
        val beat = ref.beatIndex + new[index].beat - old[ref.buildIndex].beat
        val moved = snapshot.trackRefsByTrackId.values.firstOrNull {
            it is DocumentTimelineTrackRef.SlideBuildTrack && it.slideId == ref.slideId && it.nodeId == ref.nodeId &&
                it.buildIndex == index && it.beatIndex == beat
        }
        if (moved != null) return moved.trackId
    }
    return if (ref.buildIndex in newIndices && rowId in snapshot.trackRefsByTrackId) null else rowId
}

/**
 * For each build of [old], its index in [new], or -1 when none is known to be the same one.
 *
 * Builds that did not change or have the same id match first. An edit can make a build equal to what
 * its neighbour was: a longer duration, or a Build Step inserted before both. So when the list is as
 * long as before and was not only reordered, a build that still has its kind and effect at its own
 * index was edited there. Other builds match an equal one at another index, and then one that differs
 * only in its id, step and `after`, which deleting another build can rewrite.
 */
internal fun matchBuilds(old: List<Build>, new: List<Build>): IntArray {
    val result = IntArray(old.size) { -1 }
    val free = new.indices.toMutableSet()
    fun open() = old.indices.filter { result[it] < 0 }
    fun inPlace(same: (Build, Build) -> Boolean) {
        for (i in open()) if (i in free && same(old[i], new[i])) {
            result[i] = i
            free -= i
        }
    }
    fun anywhere(same: (Build, Build) -> Boolean) {
        for (i in open()) {
            val at = free.firstOrNull { same(old[i], new[it]) } ?: continue
            result[i] = at
            free -= at
        }
    }
    fun reordered(key: (Build) -> Build): Boolean =
        open().groupingBy { key(old[it]) }.eachCount() == free.groupingBy { key(new[it]) }.eachCount()

    inPlace { a, b -> a == b }
    anywhere { a, b -> a.id != null && a.id == b.id }
    if (old.size == new.size && !reordered { it }) {
        inPlace { a, b -> a.withoutLinks() == b.withoutLinks() }
        if (!reordered { it.withoutLinks() }) inPlace { a, b -> (a.id == null || b.id == null) && a.look() == b.look() }
    }
    anywhere { a, b -> a == b }
    anywhere { a, b -> a.withoutLinks() == b.withoutLinks() }
    return result
}

/** What a build plays, without how: its kind, and its effect, action or changed properties. */
private fun Build.look(): Pair<Any, Any> = when (this) {
    is Build.Enter -> Build.Enter::class to effect
    is Build.Exit -> Build.Exit::class to effect
    is Build.Emphasis -> Build.Emphasis::class to effect
    is Build.Change -> Build.Change::class to set.keys
    is Build.Playback -> Build.Playback::class to action
    is Build.Sim -> Build.Sim::class to (action to target)
}

private fun Build.withoutLinks(): Build = when (this) {
    is Build.Enter -> copy(id = null, beat = 0, after = null)
    is Build.Exit -> copy(id = null, beat = 0, after = null)
    is Build.Emphasis -> copy(id = null, beat = 0, after = null)
    is Build.Change -> copy(id = null, beat = 0, after = null)
    is Build.Playback -> copy(id = null, beat = 0)
    is Build.Sim -> copy(id = null, beat = 0)
}
