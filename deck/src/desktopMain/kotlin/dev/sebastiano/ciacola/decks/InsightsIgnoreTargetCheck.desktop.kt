package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry

/** How many ids an error message lists before it says how many more there are. */
private const val MAX_LISTED_IDS = 12

/**
 * What is wrong with the slide or element id of [entry] in [document], with the valid form; `null` when
 * the deck has both. An ignore with an unknown id is saved without complaint and never hides anything.
 * The rule is not checked: there is no single list of all rules.
 */
internal fun unknownIgnoreTarget(document: DeckDocument, entry: InsightsIgnoreEntry): String? {
    val slideId = entry.slideId ?: return null
    val slides = document.slides.filter { it.id == slideId }
    if (slides.isEmpty()) return unknownSlide(document, slideId)
    val nodeId = entry.nodeId ?: return null
    // A return slide shows the elements of its hub, and findings name them.
    val resolved = ZoomNavigation.resolveReprises(document).slides.filter { it.id == slideId }
    val nodeIds = (slides + resolved).flatMap { nodeIdsOf(it.nodes) }.distinct()
    if (nodeId in nodeIds) return null
    if (nodeIds.isEmpty()) return "Unknown element '$nodeId': slide '$slideId' has no elements."
    return "Unknown element '$nodeId' on slide '$slideId'. --node needs the id of an element on that slide: ${listed(nodeIds)}."
}

private fun unknownSlide(document: DeckDocument, slideId: String): String {
    if (document.slides.isEmpty()) return "Unknown slide '$slideId': the deck has no slides."
    val number = slideId.toIntOrNull()
    val numbered = number?.let { slideNumbered(document, it) }
    return when {
        numbered != null -> "Unknown slide '$slideId'. --slide needs the slide id, not its number: slide $number is '${numbered.id}'."
        number != null -> "Unknown slide '$slideId'. --slide needs the slide id, not its number: ${listed(document.slides.map { it.id })}."
        else -> "Unknown slide '$slideId'. --slide needs a slide id of this deck: ${listed(document.slides.map { it.id })}."
    }
}

/** The slide with this 1-based number in Studio, which does not count skipped slides. */
private fun slideNumbered(document: DeckDocument, number: Int): SlideSpec? =
    document.slides.filterNot { it.skipped }.getOrNull(number - 1)

private fun nodeIdsOf(nodes: List<NodeSpec>): List<String> = nodes.flatMap { listOf(it.id) + nodeIdsOf(it.children) }

private fun listed(ids: List<String>): String {
    val more = ids.size - MAX_LISTED_IDS
    return ids.take(MAX_LISTED_IDS).joinToString() + if (more > 0) " and $more more" else ""
}
