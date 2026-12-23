package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** Past this many line pairs, [movedLines] compares changed lines by position only. */
private const val MAX_COMPARED_LINE_PAIRS = 4_000_000L

/** The stored form of `code.highlightLines` (0-based): no lines removes the field. */
internal fun highlightLinesJson(lines: List<Int>): JsonElement =
    if (lines.isEmpty()) JsonNull else JsonArray(lines.map(::JsonPrimitive))

/**
 * Writes the source of the code blocks in [at], on its build or on all builds, in one undo step.
 * The highlighted lines stay on their code: a line added above them moves them down by one, on each
 * build that shows the new source.
 */
internal fun DocumentElementInspectorController.setCodeSource(text: String, at: NodeEditTarget): Boolean =
    applyMutation("Edit code", useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                if (node.code == null) node else withCodeSource(node, text, at.beat.takeUnless { at.allBuilds }, anchorBeats)
            }
        }
    }

/** [node] with [text] as its source on [onlyBeat], or on every build when it is `null`. */
internal fun withCodeSource(node: NodeSpec, text: String, onlyBeat: Int?, anchorBeats: Set<Int>): NodeSpec {
    val beats = (buildBeats(node) + listOfNotNull(onlyBeat)).distinct().sorted()
    val before: Map<Int, CodePayload?> = beats.associateWith { beat -> JsonMergePatch.resolveNodeAtBeat(node, beat).code }
    val source = JsonMergePatch.nestedPatch(listOf("code", "value"), JsonPrimitive(text))
    var result = if (onlyBeat == null) {
        JsonMergePatch.applyToAllBeats(node, source, anchorBeats)
    } else {
        JsonMergePatch.applyEditAtBeat(node, onlyBeat, source, anchorBeats)
    }
    // Beats in order: lines written on one build reach the later builds, which are checked next.
    for (beat in beats) {
        val was = before[beat] ?: continue
        val now = JsonMergePatch.resolveNodeAtBeat(result, beat).code ?: continue
        val lines = movedLines(was.highlightLines, was.value, now.value)
        if (lines == now.highlightLines) continue
        val patch = JsonMergePatch.nestedPatch(listOf("code", "highlightLines"), highlightLinesJson(lines))
        result = JsonMergePatch.applyEditAtBeat(result, beat, patch, anchorBeats)
    }
    return result
}

/**
 * Where the 0-based [lines] of [before] are in [after]. A line that is still there keeps its mark at
 * its new place, a rewritten line keeps it in place, and a deleted line loses it. A line number past
 * the end of [before] marks nothing, so it stays as it is.
 */
internal fun movedLines(lines: List<Int>, before: String, after: String): List<Int> {
    if (lines.isEmpty() || before == after) return lines
    val old = before.lines()
    val new = after.lines()
    val movedTo = arrayOfNulls<Int>(old.size)
    var oldNext = 0
    var newNext = 0
    // The lines before a kept line were rewritten (paired in order), added or deleted.
    fun keep(oldLine: Int, newLine: Int) {
        for (offset in 0 until minOf(oldLine - oldNext, newLine - newNext)) movedTo[oldNext + offset] = newNext + offset
        if (oldLine < old.size) movedTo[oldLine] = newLine
        oldNext = oldLine + 1
        newNext = newLine + 1
    }

    var start = 0
    while (start < old.size && start < new.size && old[start] == new[start]) {
        keep(start, start)
        start++
    }
    var end = 0
    while (end < old.size - start && end < new.size - start && old[old.lastIndex - end] == new[new.lastIndex - end]) end++
    for ((o, n) in commonLines(old.subList(start, old.size - end), new.subList(start, new.size - end))) keep(start + o, start + n)
    for (offset in end downTo 1) keep(old.size - offset, new.size - offset)
    keep(old.size, new.size)
    return lines.mapNotNull { if (it in movedTo.indices) movedTo[it] else it }.distinct()
}

/** The longest common run of lines of [old] and [new], in order, as pairs of positions. */
private fun commonLines(old: List<String>, new: List<String>): List<Pair<Int, Int>> {
    if (old.isEmpty() || new.isEmpty() || old.size.toLong() * new.size > MAX_COMPARED_LINE_PAIRS) return emptyList()
    val lengths = Array(old.size + 1) { IntArray(new.size + 1) }
    for (o in old.indices.reversed()) {
        for (n in new.indices.reversed()) {
            lengths[o][n] = if (old[o] == new[n]) lengths[o + 1][n + 1] + 1 else maxOf(lengths[o + 1][n], lengths[o][n + 1])
        }
    }
    val pairs = mutableListOf<Pair<Int, Int>>()
    var o = 0
    var n = 0
    while (o < old.size && n < new.size) {
        when {
            old[o] == new[n] -> pairs += o++ to n++
            lengths[o + 1][n] >= lengths[o][n + 1] -> o++
            else -> n++
        }
    }
    return pairs
}
