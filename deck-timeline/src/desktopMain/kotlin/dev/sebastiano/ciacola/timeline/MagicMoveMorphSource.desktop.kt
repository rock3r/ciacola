package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TextMorphSpec

/**
 * The morph that the Magic Move text bar [ref] plays when its transition sets none: the arriving
 * element's, else the leaving one's. It reads the same pair as the planner. So earlier steps' changes
 * count, and the two elements can have different ids when a match key pairs them. `null` when neither
 * has one, or when [ref] is not a text morph.
 */
internal fun pairedTextMorph(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar): TextMorphSpec? {
    if (!ref.isTextMorph) return null
    val pair = MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId) ?: return null
    return pair.toNode.text?.morph ?: pair.fromNode.text?.morph
}
