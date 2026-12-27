package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
    applyMutation("Edit code", useActiveGesture = false, at = at) { doc ->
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
    val source = JsonMergePatch.nestedPatch(listOf("code", "value"), JsonPrimitive(text))
    val edited = editEachBuild(node, anchorBeats, firstBeat = onlyBeat ?: 0) { was, now, isFirst ->
        val before = was.code ?: return@editEachBuild null
        val code = now.code ?: return@editEachBuild null
        // A later build that has its own source keeps it when only one build is edited.
        val value = if (onlyBeat == null || isFirst) text else code.value
        val lines = movedLines(before.highlightLines, before.value, value)
        val changes = buildJsonObject {
            if (value != code.value) put("value", value)
            if (lines != code.highlightLines) put("highlightLines", highlightLinesJson(lines))
        }
        if (changes.isEmpty()) null else JsonObject(mapOf("code" to changes))
    }
    // With all builds edited, every build has the source, so the later builds do not have to set it any more.
    return if (onlyBeat == null) JsonMergePatch.applyToAllBeats(edited, source, anchorBeats) else edited
}

/**
 * Sets the highlighted 0-based [lines] of the code blocks in [at], in one undo step. The lines were
 * typed for the source on that build, so a build that shows other source keeps the lines it had.
 */
internal fun DocumentElementInspectorController.setHighlightLines(lines: List<Int>, at: NodeEditTarget): Boolean =
    applyMutation("Edit highlighted lines", useActiveGesture = false, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                if (node.code == null) node else withHighlightLines(node, lines, at.beat, at.allBuilds, anchorBeats)
            }
        }
    }

/** [node] with [lines] highlighted on [beat], or on every build with the source of [beat] when [allBuilds]. */
internal fun withHighlightLines(node: NodeSpec, lines: List<Int>, beat: Int, allBuilds: Boolean, anchorBeats: Set<Int>): NodeSpec {
    val source = JsonMergePatch.resolveNodeAtBeat(node, beat).code?.value ?: return node
    fun patch(value: List<Int>) = JsonMergePatch.nestedPatch(listOf("code", "highlightLines"), highlightLinesJson(value))
    if (allBuilds && node.eachBuildState().all { it.code?.value == source }) return JsonMergePatch.applyToAllBeats(node, patch(lines), anchorBeats)

    // With one build edited, a later build takes the new lines from it, unless it sets its own.
    val laterChanges = node.builds.count { it is Build.Change && it.beat > beat }
    val inherited = JsonMergePatch.applyEditAtBeat(node, beat, patch(lines), anchorBeats).eachBuildState().takeLast(laterChanges).iterator()
    return editEachBuild(node, anchorBeats, firstBeat = if (allBuilds) 0 else beat) { was, now, isFirst ->
        val sameSource = was.code?.value == source
        val next = if (allBuilds || isFirst) lines else inherited.next().code?.highlightLines.orEmpty()
        val want = if (sameSource) next else was.code?.highlightLines.orEmpty()
        if (want == now.code?.highlightLines) null else patch(want)
    }
}

/**
 * Where the 0-based [lines] of [before] are in [after]. A line that is still there keeps its mark at
 * its new place, also with another indentation, as after a block was put around it. A rewritten line
 * keeps it in place, and a deleted line loses it. A line number past the end of [before] marks
 * nothing, so it stays as it is.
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

    fun keepCommonLines(oldEnd: Int, newEnd: Int, isCompared: (String) -> Boolean, onPair: (Int, Int) -> Unit) {
        val oldStart = oldNext
        val newStart = newNext
        for ((o, n) in commonLines(old.subList(oldStart, oldEnd), new.subList(newStart, newEnd), isCompared)) onPair(oldStart + o, newStart + n)
    }
    // Empty lines and lone brackets are all alike, so they only count between the lines that say more.
    fun keepWithLinesBefore(oldLine: Int, newLine: Int) {
        keepCommonLines(oldLine, newLine, isCompared = { true }, onPair = ::keep)
        keep(oldLine, newLine)
    }
    keepCommonLines(old.size - end, new.size - end, isCompared = ::hasWords, onPair = ::keepWithLinesBefore)
    for (offset in end downTo 1) keepWithLinesBefore(old.size - offset, new.size - offset)
    keepWithLinesBefore(old.size, new.size)
    return lines.mapNotNull { if (it in movedTo.indices) movedTo[it] else it }.distinct()
}

/** Whether [line] has more than brackets, punctuation and spaces. */
private fun hasWords(line: String): Boolean = line.any(Char::isLetterOrDigit)

/** The score of a common line in [commonLines]. It is more than the count of lines that can be compared. */
private const val COMMON_LINE = 4_096

/**
 * The most common lines of [old] and [new] that are in the same order, as pairs of positions. The
 * indentation does not count, but of two ways with as many lines, the one with more equal lines wins.
 * Only lines that pass [isCompared] take part.
 */
private fun commonLines(old: List<String>, new: List<String>, isCompared: (String) -> Boolean): List<Pair<Int, Int>> {
    if (old.isEmpty() || new.isEmpty() || old.size.toLong() * new.size > MAX_COMPARED_LINE_PAIRS) return emptyList()
    val oldTexts = old.map { line -> line.trim().takeIf(isCompared) }
    val newTexts = new.map { line -> line.trim().takeIf(isCompared) }
    fun score(o: Int, n: Int): Int = when {
        oldTexts[o] == null || oldTexts[o] != newTexts[n] -> 0
        old[o] == new[n] -> COMMON_LINE + 1
        else -> COMMON_LINE
    }

    val best = Array(old.size + 1) { IntArray(new.size + 1) }
    for (o in old.indices.reversed()) {
        for (n in new.indices.reversed()) {
            val skipped = maxOf(best[o + 1][n], best[o][n + 1])
            val score = score(o, n)
            best[o][n] = if (score == 0) skipped else maxOf(skipped, score + best[o + 1][n + 1])
        }
    }
    val pairs = mutableListOf<Pair<Int, Int>>()
    var o = 0
    var n = 0
    while (o < old.size && n < new.size) {
        val score = score(o, n)
        when {
            score > 0 && best[o][n] == score + best[o + 1][n + 1] -> pairs += o++ to n++
            best[o + 1][n] >= best[o][n + 1] -> o++
            else -> n++
        }
    }
    return pairs
}
