package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.ZoomNavigation

/**
 * The morph that the Magic Move text bar [ref] plays when its transition sets none: the arriving
 * element's, else the leaving one's. It reads the same pair as the planner. So earlier steps' changes
 * count, and the two elements can have different ids when a match key pairs them. `null` when neither
 * has one, or when [ref] is not a text morph.
 */
internal fun pairedTextMorph(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar): TextMorphSpec? {
    if (!ref.isTextMorph) return null
    return pairedTextMorph(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)
}

private fun pairedTextMorph(doc: DeckDocument, fromSlideId: String, toSlideId: String, nodeId: String): TextMorphSpec? {
    val pair = MagicMovePathPresets.pair(doc, fromSlideId, toSlideId, nodeId) ?: return null
    return pair.toNode.text?.morph ?: pair.fromNode.text?.morph
}

/**
 * [after] with the new unit on every Magic Move text whose elements morph in another way than in [before].
 * A timing edit saves the whole morph on the transition, with the unit of that moment. That morph wins
 * over the elements' own ones, so it would keep the old unit. Its stagger and phases stay, but not the
 * hand-set starts of the old pieces ([withUnit]). Whether its
 * digits roll changes only when that changed on the elements.
 */
internal fun withTransitionMorphUnits(before: DeckDocument, after: DeckDocument): DeckDocument {
    val units = HashMap<String, Map<String, TextMorphSpec>>()
    ZoomNavigation.playedSlides(after).zipWithNext { from, to ->
        val saved = from.transition?.text.orEmpty()
        val next = saved.mapValues { (nodeId, morph) ->
            val own = pairedTextMorph(after, from.id, to.id, nodeId)
            val old = pairedTextMorph(before, from.id, to.id, nodeId)
            if (own == old) return@mapValues morph
            val digits = if (own?.digits == old?.digits) morph.digits else own?.digits
            morph.withUnit((own ?: TextMorphSpec()).by).copy(digits = digits)
        }
        if (next != saved) units[from.id] = next
    }
    if (units.isEmpty()) return after
    return after.copy(
        slides = after.slides.map { slide -> units[slide.id]?.let { slide.copy(transition = slide.transition?.copy(text = it)) } ?: slide },
    )
}
