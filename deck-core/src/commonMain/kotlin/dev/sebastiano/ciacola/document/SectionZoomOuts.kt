package dev.sebastiano.ciacola.document

/**
 * Keeps the zoom out of a section on its last playing slide when slides are added, removed, moved or
 * skipped. The zoom out leads to the return slide after the section (see [ZoomNavigation]).
 */
internal object SectionZoomOuts {

    /** [zoomOut] goes from slide [from], which ended the section, to slide [to], which ends it now. */
    private class Handover(val zoomOut: TransitionSpec, val from: String, val to: String)

    /**
     * [after] with each zoom out that led to a return slide in [before] on the slide that now plays right
     * before that return slide.
     *
     * The slide that ended the section gets the transition of the one that ends it now: none for a new
     * slide, as when "Return to hub after this section" is turned off. A transition that the author set is
     * so never lost while both slides exist, and the opposite edit puts both back. When the old
     * last slide was deleted, the transition into it goes too.
     *
     * Nothing changes for a section whose last slide had no zoom out to its return slide, or when the slide
     * that now comes before the return has another zoom of its own: a hub with no section left, or the
     * end of an inner section. [edited] has the slide that was deleted, moved or skipped. When it is a hub
     * or a return slide, the author changed the navigation itself, and [after] stays as it is. With several
     * edited slides, that holds for the sections whose hub or return slide is one of them.
     */
    fun follow(before: DeckDocument, after: DeckDocument, edited: Set<String> = emptySet()): DeckDocument {
        if (before.slides.none { it.reprise != null }) return after
        val ownNavigation = before.slides.filter { it.reprise != null && (it.reprise in edited || it.id in edited) }.mapTo(HashSet()) { it.id }
        if (edited.size == 1 && ownNavigation.isNotEmpty()) return after

        val endings = before.slides.filter { it.id !in ownNavigation }
            .mapNotNull { slide -> endingOf(before, slide.id)?.let { slide.id to it } }.toMap()
        val oldEnds = endings.values.mapTo(HashSet()) { it.id }
        val transitions = after.slides.associateTo(HashMap()) { it.id to it.transition }
        val handovers = endings.mapNotNull { (returnId, ending) ->
            val index = after.slides.indexOfFirst { it.id == returnId && it.reprise != null && !it.skipped }
            val now = after.slides.take(index.coerceAtLeast(0)).lastOrNull { !it.skipped } ?: return@mapNotNull null
            val otherZoom = now.transition?.type == TransitionType.Zoom && !leadsTo(now.transition, after.slides[index], after)
            if (now.id == ending.id || (otherZoom && now.id !in oldEnds)) return@mapNotNull null
            Handover(ending.transition!!, from = ending.id, to = now.id)
        }
        if (handovers.isEmpty()) return after

        // One move can take a slide from the end of a section to the end of another: first take every zoom out off.
        for (handover in handovers) {
            if (handover.from in transitions) transitions[handover.from] = null
            if (handover.to in oldEnds) transitions[handover.to] = null
        }
        for (handover in handovers) {
            val own = transitions[handover.to]
            // A copy of the last slide already has the zoom out.
            if (own?.type == TransitionType.Zoom) continue
            transitions[handover.to] = handover.zoomOut
            if (own == null) continue
            var free = handover.from
            // An old last slide that ends another section now is not free: go on to the one it took over from.
            repeat(handovers.size) { free = handovers.firstOrNull { it.to == free }?.from ?: free }
            if (free in transitions) transitions[free] = own
        }
        return after.copy(slides = after.slides.map { if (it.transition == transitions[it.id]) it else it.copy(transition = transitions[it.id]) })
    }

    /**
     * The slide whose zoom out leads to the playing return slide [returnId], or `null`. It is the slide that
     * plays right before. When that one has another zoom, all slides of the section can be skipped:
     * then it is the skipped slide that has the zoom out, for when it plays again.
     */
    private fun endingOf(document: DeckDocument, returnId: String): SlideSpec? {
        val index = document.slides.indexOfFirst { it.id == returnId }
        val target = document.slides[index]
        if (target.reprise == null || target.skipped) return null
        val earlier = document.slides.take(index)
        val playing = earlier.lastOrNull { !it.skipped }
        return when {
            leadsTo(playing?.transition, target, document) -> playing
            playing != null && playing.transition?.type != TransitionType.Zoom -> null
            else -> earlier.takeLastWhile { it.skipped }.lastOrNull { it.reprise == null && leadsTo(it.transition, target, document) }
        }
    }

    /** Whether [transition] is a zoom out that can fly to [target]: its `via`, if it has one, is a zoom node there. */
    private fun leadsTo(transition: TransitionSpec?, target: SlideSpec, document: DeckDocument): Boolean {
        if (transition == null || !ZoomNavigation.isZoomOut(transition)) return false
        val shown = ZoomNavigation.resolveReprise(target, document.slides.associateBy { it.id })
        return transition.via == null || ZoomNavigation.zoomNode(shown, transition.via) != null
    }
}
