package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextTokenizer

/** Whether [by] splits a text, so that its pieces have no place of their own on the stage. */
internal fun splitsText(by: DeliveryBy): Boolean =
    by == DeliveryBy.Paragraph || by == DeliveryBy.Word || by == DeliveryBy.Character

/**
 * The orders Studio offers for the pieces of a text. `From Left` does not work there: the pieces play in
 * layer order. It is in the list only when the deck already has it ([stored]), so the author sees what is set.
 */
internal fun textStaggerOrders(stored: StaggerOrder): List<StaggerOrder> =
    StaggerOrder.entries.filter { it != StaggerOrder.LeftToRight || stored == it }

/** Why [order] does nothing useful for the pieces of a text; `null` when it works. See [fromTopStartsTogether]. */
internal fun textStaggerOrderProblem(order: StaggerOrder, fromTopStartsTogether: Boolean): String? = when {
    order == StaggerOrder.LeftToRight -> "Not for text: the pieces play in layer order"
    order == StaggerOrder.TopToBottom && fromTopStartsTogether -> "No line break between the pieces, so they all start together"
    else -> null
}

/**
 * Whether `From Top` starts all pieces of the text behind [ref] together. The planner gives one start to
 * all pieces of a line, and a line ends only at a typed line break: a wrapped line does not count. A morph
 * orders its leaving, kept and arriving pieces apart, so one of these groups on two lines is enough for the
 * order to work. A text with one piece has nothing to order, so it is `false` there.
 */
internal fun DocumentTimelineController.fromTopStartsTogether(ref: DocumentTimelineTrackRef): Boolean {
    val groups = textPieceLines(store.document, ref, currentTextMorphSpec(ref))
    return groups.any { it.size > 1 } && groups.all { it.distinct().size <= 1 }
}

/** The line of each text piece of [ref], one list for each group of pieces that the planner orders. */
private fun textPieceLines(doc: DeckDocument, ref: DocumentTimelineTrackRef, morph: TextMorphSpec?): List<List<Int>> = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> {
        val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId)
        val build = node?.builds?.getOrNull(ref.buildIndex)
        when {
            node == null || build == null -> emptyList()
            morph != null -> morphPieceLines(
                from = JsonMergePatch.resolveNodeBeforeBuild(node, ref.buildIndex),
                to = JsonMergePatch.resolveNodeAfterBuild(node, ref.buildIndex),
                morph = morph,
            )
            else -> listOf(deliveryPieceLines(node, build, ref.buildIndex))
        }
    }
    is DocumentTimelineTrackRef.TransitionTrackBar ->
        if (morph == null) {
            emptyList()
        } else {
            MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)
                ?.let { morphPieceLines(it.fromNode, it.toNode, morph) }
                .orEmpty()
        }
    else -> emptyList()
}

/** The pieces are those of the text when the build starts, as in the planner. */
private fun deliveryPieceLines(node: NodeSpec, build: Build, buildIndex: Int): List<Int> {
    val shown = (if (build.beat > 0) ChartDelivery.nodeAtBuild(node, buildIndex) else null)
        ?: JsonMergePatch.resolveNodeAtBeat(node, build.beat)
    return TextTokenizer.tokenizeForDelivery(plainText(shown), BuildEffectEdits.byOf(build)).map { it.lineIndex }
}

private fun morphPieceLines(from: NodeSpec, to: NodeSpec, morph: TextMorphSpec): List<List<Int>> {
    val diff = TextTokenizer.diff(plainText(from), plainText(to), morph.by, morph.pruneStopwords)
    return listOf(diff.exiting, diff.kept, diff.entering).map { group -> group.map { it.lineIndex } }
}

private fun plainText(node: NodeSpec): String = node.text?.value?.plainText.orEmpty()
