package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One character attribute that a format edit sets or clears (#162). */
sealed interface TextFormat {
    data class Bold(val on: Boolean) : TextFormat
    data class Italic(val on: Boolean) : TextFormat
    data class Underline(val on: Boolean) : TextFormat
    data class Strike(val on: Boolean) : TextFormat

    /** A colour (a theme token or a hex value). `null` inherits the block's colour. */
    data class Color(val value: String?) : TextFormat

    /** A size in document units. `null` inherits the block's size. */
    data class Size(val value: Double?) : TextFormat

    /** A font family name. `null` inherits the block's font. */
    data class Font(val value: String?) : TextFormat
}

/** The on/off formats, which a shortcut or a toolbar button toggles. */
enum class TextFormatToggle {
    Bold,
    Italic,
    Underline,
    Strike,
    ;

    fun format(on: Boolean): TextFormat = when (this) {
        Bold -> TextFormat.Bold(on)
        Italic -> TextFormat.Italic(on)
        Underline -> TextFormat.Underline(on)
        Strike -> TextFormat.Strike(on)
    }
}

/**
 * What a text block inherits from its theme role before its own fields apply. Only the weight and
 * the slant decide whether text is bold or italic, so only they are needed here.
 */
data class TextRoleBase(val weight: Int = RichTextFormatEdits.REGULAR_WEIGHT, val italic: Boolean = false)

/**
 * Pure format edits on a text payload: bold, italic, underline, strike, colour, size and font,
 * on a range of characters or on the whole block.
 *
 * A range edit splits the runs at the range edges, sets the attribute on the runs inside, and
 * normalises: a run value equal to the block's value is dropped (it inherits), equal neighbours
 * merge, and a single run with no attributes turns back into plain text. A whole-block edit sets the
 * payload field and removes the same attribute from the runs. Underline and strike have no payload
 * field, so a whole-block underline or strike sets every run.
 *
 * Format edits never change the plain text, so marks and manual fragment delays keep their offsets.
 */
object RichTextFormatEdits {

    const val REGULAR_WEIGHT: Int = 400
    const val BOLD_WEIGHT: Int = 700

    /** A weight at or above this reads as bold, as in common font naming (SemiBold and heavier). */
    const val BOLD_THRESHOLD: Int = 600

    /**
     * Whether every character in `[start, end)` has [toggle]. An empty range asks about the
     * character before [start] (the style that typing there continues), or the first character.
     */
    fun isApplied(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): Boolean {
        val runs = runsOf(payload.value)
        val length = runs.sumOf { it.text.length }
        if (length == 0) return blockHas(payload, toggle, role)
        val (from, to) = if (start == end) {
            val at = (start - 1).coerceIn(0, length - 1)
            at to at + 1
        } else {
            start.coerceIn(0, length) to end.coerceIn(0, length)
        }
        if (from >= to) return blockHas(payload, toggle, role)
        var offset = 0
        for (run in runs) {
            val runStart = offset
            offset += run.text.length
            if (offset <= from || runStart >= to || run.text.isEmpty()) continue
            if (!runHas(payload, run, toggle, role)) return false
        }
        return true
    }

    /** The format that toggles [toggle] on `[start, end)`: off when every character already has it. */
    fun toggled(payload: TextPayload, start: Int, end: Int, toggle: TextFormatToggle, role: TextRoleBase = TextRoleBase()): TextFormat =
        toggle.format(on = !isApplied(payload, start, end, toggle, role))

    /**
     * Applies [format] to the characters in `[start, end)`. A range that covers the whole text is a
     * whole-block edit ([applyToBlock]). An empty range changes nothing.
     */
    fun applyToRange(payload: TextPayload, start: Int, end: Int, format: TextFormat, role: TextRoleBase = TextRoleBase()): TextPayload {
        val length = payload.value.plainText.length
        val from = minOf(start, end).coerceIn(0, length)
        val to = maxOf(start, end).coerceIn(0, length)
        if (from == to) return payload
        if (from == 0 && to == length) return applyToBlock(payload, format, role)
        return payload.copy(value = formatRuns(payload, from, to, format, role))
    }

    /** Applies [format] to the whole block: the payload field changes and the runs drop the same attribute. */
    fun applyToBlock(payload: TextPayload, format: TextFormat, role: TextRoleBase = TextRoleBase()): TextPayload {
        val length = payload.value.plainText.length
        val updated = when (format) {
            is TextFormat.Bold -> {
                val target = boldTarget(format.on, role.weight)
                payload.copy(weight = target.takeIf { it != role.weight }, value = stripRuns(payload.value) { it.copy(weight = null) })
            }
            is TextFormat.Italic ->
                payload.copy(italic = format.on.takeIf { it != role.italic }, value = stripRuns(payload.value) { it.copy(italic = null) })
            is TextFormat.Underline, is TextFormat.Strike ->
                if (length == 0) payload else payload.copy(value = formatRuns(payload, 0, length, format, role))
            is TextFormat.Color -> payload.copy(color = format.value, value = stripRuns(payload.value) { it.copy(color = null) })
            is TextFormat.Size -> payload.copy(size = format.value, value = stripRuns(payload.value) { it.copy(size = null) })
            is TextFormat.Font -> payload.copy(font = format.value, value = stripRuns(payload.value) { it.copy(font = null) })
        }
        // The block value changed, so run values that now equal it inherit again.
        return updated.copy(value = normalize(updated, runsOf(updated.value), role))
    }

    /**
     * Applies [format] on `[start, end)` (or the whole block, see [applyToRange]) to the text node
     * [nodeId] at [beat]. Beat 0 edits the node itself; a later beat writes the change into that build
     * step's `change`. Returns [document] itself when nothing changes.
     */
    fun formatTextNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        start: Int,
        end: Int,
        format: TextFormat,
        role: TextRoleBase = TextRoleBase(),
    ): DeckDocument = patchTextNode(document, slideId, nodeId, beat) { applyToRange(it, start, end, format, role) }

    /** Writes the text fields that [transform] changes on [nodeId] at [beat]. Returns [document] itself when nothing changes. */
    private fun patchTextNode(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        beat: Int,
        transform: (TextPayload) -> TextPayload,
    ): DeckDocument {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return document
        val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
        var changed = false
        val nodes = slide.nodes.map { root ->
            rewrite(root) { node ->
                if (node.id != nodeId || node.text == null) return@rewrite node
                val before = JsonMergePatch.resolveNodeAtBeat(node, beat).text ?: return@rewrite node
                val patch = payloadPatch(before, transform(before)) ?: return@rewrite node
                changed = true
                JsonMergePatch.applyEditAtBeat(node, beat, JsonObject(mapOf("text" to patch)), anchorBeats)
            }
        }
        if (!changed) return document
        return document.copy(slides = document.slides.map { if (it.id == slideId) it.copy(nodes = nodes) else it })
    }

    /**
     * Applies one format edit to the text node [nodeId] on every build step, for an edit made with
     * "All builds". Each step gets the same operation (the same attribute on the same characters) on
     * its own formatting, so values that a build step sets for itself, such as a colour on another
     * word, stay on that step only. Steps run in order, so a step that inherits the text gets the
     * change from the step before it and writes nothing of its own. A step whose plain text is not
     * [text] is skipped, because the offsets would point at other characters there. A skipped step
     * keeps exactly the formatting it had: when an earlier step writes a field that it would inherit
     * (a whole-text bold sets `weight`, for example), the skipped step gets its old value back as its
     * own override. Every text field works this way: weight, italic, colour, size, font and the runs.
     *
     * A build step can change the text's style, so [roleAt] resolves what each step inherits from its
     * own payload there. Bold and italic then compare against that step's role, not the edited one's.
     */
    fun formatTextNodeOnAllBeats(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        text: String,
        start: Int,
        end: Int,
        format: TextFormat,
        roleAt: (TextPayload) -> TextRoleBase,
    ): DeckDocument {
        val beats = document.slides.firstOrNull { it.id == slideId }?.beats?.size ?: return document
        return (0 until maxOf(beats, 1)).fold(document) { doc, beat ->
            val payload = resolvedPayload(doc, slideId, nodeId, beat) ?: return@fold doc
            if (payload.value.plainText == text) {
                formatTextNode(doc, slideId, nodeId, beat, start, end, format, roleAt(payload))
            } else {
                // Skipped: pin what this step showed before the edit, so nothing it inherits changes it.
                val before = resolvedPayload(document, slideId, nodeId, beat) ?: return@fold doc
                patchTextNode(doc, slideId, nodeId, beat) { before }
            }
        }
    }

    private fun resolvedPayload(document: DeckDocument, slideId: String, nodeId: String, beat: Int): TextPayload? {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == nodeId) it else find(it.children) }
        val node = find(slide.nodes) ?: return null
        return JsonMergePatch.resolveNodeAtBeat(node, beat).text
    }

    /** The `text` merge patch that turns [before] into [after], or `null` when they are equal. */
    internal fun payloadPatch(before: TextPayload, after: TextPayload): JsonObject? {
        val fields = LinkedHashMap<String, JsonElement>()
        if (before.value != after.value) fields["value"] = RichTextValueEdits.encodeJson(after.value)
        if (before.weight != after.weight) fields["weight"] = after.weight?.let(::JsonPrimitive) ?: JsonNull
        if (before.italic != after.italic) fields["italic"] = after.italic?.let(::JsonPrimitive) ?: JsonNull
        if (before.color != after.color) fields["color"] = after.color?.let(::JsonPrimitive) ?: JsonNull
        if (before.size != after.size) fields["size"] = after.size?.let(::JsonPrimitive) ?: JsonNull
        if (before.font != after.font) fields["font"] = after.font?.let(::JsonPrimitive) ?: JsonNull
        return if (fields.isEmpty()) null else JsonObject(fields)
    }

    private fun formatRuns(payload: TextPayload, from: Int, to: Int, format: TextFormat, role: TextRoleBase): RichTextValue {
        val split = ArrayList<TextRun>()
        var offset = 0
        for (run in runsOf(payload.value)) {
            val runStart = offset
            val runEnd = offset + run.text.length
            offset = runEnd
            val cuts = listOf(runStart, from.coerceIn(runStart, runEnd), to.coerceIn(runStart, runEnd), runEnd).distinct()
            for (i in 0 until cuts.size - 1) {
                val piece = run.copy(text = run.text.substring(cuts[i] - runStart, cuts[i + 1] - runStart))
                split += if (cuts[i] >= from && cuts[i + 1] <= to) set(payload, piece, format, role) else piece
            }
        }
        return normalize(payload, split, role)
    }

    private fun set(payload: TextPayload, run: TextRun, format: TextFormat, role: TextRoleBase): TextRun = when (format) {
        is TextFormat.Bold -> run.copy(weight = boldTarget(format.on, blockWeight(payload, role)))
        is TextFormat.Italic -> run.copy(italic = format.on)
        is TextFormat.Underline -> run.copy(underline = format.on)
        is TextFormat.Strike -> run.copy(strike = format.on)
        is TextFormat.Color -> run.copy(color = format.value)
        is TextFormat.Size -> run.copy(size = format.value)
        is TextFormat.Font -> run.copy(font = format.value)
    }

    /** Bold keeps an inherited weight that is already bold (or already not bold); otherwise it is 700 or 400. */
    private fun boldTarget(on: Boolean, inherited: Int): Int = when {
        on && inherited >= BOLD_THRESHOLD -> inherited
        on -> BOLD_WEIGHT
        inherited < BOLD_THRESHOLD -> inherited
        else -> REGULAR_WEIGHT
    }

    private fun blockWeight(payload: TextPayload, role: TextRoleBase): Int = payload.weight ?: role.weight

    private fun blockItalic(payload: TextPayload, role: TextRoleBase): Boolean = payload.italic ?: role.italic

    private fun blockHas(payload: TextPayload, toggle: TextFormatToggle, role: TextRoleBase): Boolean = when (toggle) {
        TextFormatToggle.Bold -> blockWeight(payload, role) >= BOLD_THRESHOLD
        TextFormatToggle.Italic -> blockItalic(payload, role)
        TextFormatToggle.Underline, TextFormatToggle.Strike -> false
    }

    private fun runHas(payload: TextPayload, run: TextRun, toggle: TextFormatToggle, role: TextRoleBase): Boolean = when (toggle) {
        TextFormatToggle.Bold -> (run.weight ?: blockWeight(payload, role)) >= BOLD_THRESHOLD
        TextFormatToggle.Italic -> run.italic ?: blockItalic(payload, role)
        TextFormatToggle.Underline -> run.underline == true
        TextFormatToggle.Strike -> run.strike == true
    }

    /**
     * Drops run values that equal the block's own (they inherit), drops empty runs, merges equal
     * neighbours, and turns a single run with no attributes back into plain text.
     */
    private fun normalize(payload: TextPayload, runs: List<TextRun>, role: TextRoleBase): RichTextValue {
        val weight = blockWeight(payload, role)
        val italic = blockItalic(payload, role)
        val cleaned = runs.map { run ->
            run.copy(
                weight = run.weight?.takeIf { it != weight },
                italic = run.italic?.takeIf { it != italic },
                underline = run.underline?.takeIf { it },
                strike = run.strike?.takeIf { it },
                color = run.color?.takeIf { it != payload.color },
                size = run.size?.takeIf { it != payload.size },
                font = run.font?.takeIf { it != payload.font },
            )
        }
        val merged = ArrayList<TextRun>(cleaned.size)
        for (run in cleaned) {
            if (run.text.isEmpty()) continue
            val last = merged.lastOrNull()
            if (last != null && last.copy(text = "") == run.copy(text = "")) {
                merged[merged.lastIndex] = last.copy(text = last.text + run.text)
            } else {
                merged += run
            }
        }
        if (merged.isEmpty()) return RichTextValue.Plain("")
        val single = merged.singleOrNull()
        return if (single != null && single.copy(text = "") == TextRun(text = "")) RichTextValue.Plain(single.text) else RichTextValue.Runs(merged)
    }

    private fun stripRuns(value: RichTextValue, strip: (TextRun) -> TextRun): RichTextValue = when (value) {
        is RichTextValue.Plain -> value
        is RichTextValue.Runs -> RichTextValue.Runs(value.runs.map(strip))
    }

    private fun runsOf(value: RichTextValue): List<TextRun> = when (value) {
        is RichTextValue.Plain -> listOf(TextRun(text = value.text))
        is RichTextValue.Runs -> value.runs
    }

    private fun rewrite(node: NodeSpec, transform: (NodeSpec) -> NodeSpec): NodeSpec =
        transform(node.withChildren(node.children.map { rewrite(it, transform) }))
}
