package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.clampedRange
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The end of a mark's range that a field edits: From or To. */
internal enum class MarkEdge(val field: String) {
    Start("start"),
    End("end"),
    ;

    /** The stored value. `null` is an open end. */
    fun of(mark: MarkPayload): Int? = if (this == Start) mark.start else mark.end

    /** [mark] with this edge at [value] in a text of [length] characters. An end at the end of the text is open. */
    fun set(mark: MarkPayload, value: Int, length: Int): MarkPayload =
        if (this == Start) mark.copy(start = value) else mark.copy(end = value.takeIf { it < length })

    /** The value the field shows for [mark] on a text of [length] characters. */
    fun shown(mark: MarkPayload, length: Int): Int = (of(mark) ?: length).coerceIn(0, length)

    fun patch(mark: MarkPayload): JsonObject =
        JsonMergePatch.nestedPatch(listOf("mark", field), of(mark)?.let(::JsonPrimitive) ?: JsonNull)
}

/**
 * Sets [edge] of the marks in [at] to character [value] of their text, which has [textLength] characters
 * on the edited step. With **All builds**, the other steps move by the same difference: see [withMarkEdge].
 */
internal fun DocumentElementInspectorController.setMarkEdge(
    edge: MarkEdge,
    value: Int,
    textLength: Int,
    inGesture: Boolean,
    at: NodeEditTarget?,
): Boolean {
    if (at == null || !at.allBuilds) {
        val inText = value.coerceIn(0, textLength)
        val stored = if (edge == MarkEdge.End && inText >= textLength) null else JsonPrimitive(inText)
        return setMarkField(edge.field, stored, inGesture, at)
    }
    return applyMutation("Edit mark ${InspectorDisplayNames.fieldWords(edge.field)}", inGesture, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId } ?: return@applyMutation doc
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, id)
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { withMarkEdge(it, slide, edge, value, at.beat, anchorBeats) }
        }
    }
}

/**
 * The mark [node] with [edge] at [value] on [beat], and moved by the same difference on every other step
 * of [slide]. A range counts the characters of the text on its own step, so one value for all steps would
 * mark other words, or none, where the text is different.
 *
 * - Another step stays within its own text and keeps at least one marked character. A range that already
 *   marks nothing there stays as it is.
 * - A step where the mark is on another text keeps its range: the edit counts characters of this text.
 * - A step where the mark is not on the slide follows the step where it is shown, so it adds no change.
 */
internal fun withMarkEdge(node: NodeSpec, slide: SlideSpec, edge: MarkEdge, value: Int, beat: Int, anchorBeats: Set<Int>): NodeSpec {
    fun markAt(step: Int): MarkPayload? = JsonMergePatch.resolveNodeAtBeat(node, step).mark
    fun textOf(mark: MarkPayload, step: Int): String = markAnchorTextAt(slide, mark.anchor, step).orEmpty()
    val shown = markAt(beat) ?: return node
    val shownText = textOf(shown, beat)
    val typed = value.coerceIn(0, shownText.length)
    val delta = typed - edge.shown(shown, shownText.length)
    val wanted = edge.set(shown, typed, shownText.length)

    val textBeats = DocumentThemeResolver.findNode(slide.nodes, shown.anchor)?.builds.orEmpty().filterIsInstance<Build.Change>().map { it.beat }
    val steps = (textBeats + node.builds.map { it.beat } + beat + 0).toSortedSet().toList()

    fun moved(mark: MarkPayload, length: Int): MarkPayload {
        if (mark.anchor != shown.anchor || delta == 0) return mark
        val marked = mark.clampedRange(length) ?: return mark
        return when (edge) {
            MarkEdge.Start -> edge.set(mark, (marked.first + delta).coerceIn(0, marked.last), length)
            MarkEdge.End -> edge.set(mark, (marked.last + 1 + delta).coerceAtLeast(marked.first + 1), length)
        }
    }

    // What [mark], the mark as it is on [step], becomes there.
    fun wantedOn(step: Int, mark: MarkPayload): MarkPayload {
        if (step == beat && mark.hasRangeOf(shown)) return wanted
        if (!JsonMergePatch.isNodePresentAtBeat(node, step)) {
            val present = steps.filter { JsonMergePatch.isNodePresentAtBeat(node, it) }
            val other = present.firstOrNull { it > step } ?: present.lastOrNull { it < step }
            val there = other?.let(::markAt)
            if (other != null && there != null && mark.hasRangeOf(there)) return wantedOn(other, there)
        }
        val text = textOf(mark, step)
        val own = moved(mark, text.length)
        // One stored range can serve both steps when it marks the same characters here.
        val sharesRange = mark.hasRangeOf(shown) &&
            (text == shownText || wanted.clampedRange(text.length) == own.clampedRange(text.length))
        return if (sharesRange) wanted else own
    }

    val wantedMarks = steps.mapNotNull { step -> markAt(step)?.let { wantedOn(step, it) } }
    if (wantedMarks.distinctBy(edge::of).size == 1) {
        return JsonMergePatch.applyToAllBeats(node, edge.patch(wanted), anchorBeats)
    }
    // [editEachBuild] visits the first step, then each later change in the order they play.
    val changeBeats = node.builds.filter { it is Build.Change && it.beat > 0 }.map { it.beat }.sorted()
    val visited = (listOf(0) + changeBeats).iterator()
    val edited = editEachBuild(node, anchorBeats) { was, now, _ ->
        val want = was.mark?.let { wantedOn(visited.next(), it) } ?: return@editEachBuild null
        edge.patch(want).takeUnless { now.mark?.let(edge::of) == edge.of(want) }
    }
    // A step that changes only the text has no change of the mark yet.
    return steps.fold(edited) { result, step ->
        val want = markAt(step)?.let { wantedOn(step, it) } ?: return@fold result
        val now = JsonMergePatch.resolveNodeAtBeat(result, step).mark ?: return@fold result
        if (edge.of(now) == edge.of(want)) result else JsonMergePatch.applyEditAtBeat(result, step, edge.patch(want), anchorBeats)
    }
}

private fun MarkPayload.hasRangeOf(other: MarkPayload): Boolean =
    anchor == other.anchor && start == other.start && end == other.end
