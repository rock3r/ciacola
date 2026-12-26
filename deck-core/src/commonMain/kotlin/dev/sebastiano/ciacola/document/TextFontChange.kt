package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.FontAxes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A new font for a whole text. The inspector and the text toolbar both set the font of a text here, so
 * the text keeps its weight in the same way.
 */
object TextFontChange {

    /**
     * The text [node] with its font set to [family] on build [beat], or on every build when [beat] is `null`.
     * Its weight and axes change with the font as [FontChange.carryText] says: on the build of the edit, and
     * in the changes of the later builds that still use this font. The words with a weight or axes of their
     * own change in the same way.
     *
     * With [clearWords], the words with a font of their own get the new font too. A later build that sets
     * its own words keeps their fonts when the edit is for one build.
     *
     * [roleAt] gives what a text inherits from its style.
     */
    fun setFont(
        node: NodeSpec,
        family: String?,
        beat: Int?,
        anchorBeats: Set<Int>,
        clearWords: Boolean,
        roleAt: (TextPayload) -> TextRoleBase,
    ): NodeSpec {
        val base = node.text ?: return node
        val edit = Edit(family, clearWords, roleAt)
        if (beat == null) {
            val fontPatch = JsonMergePatch.nestedPatch(listOf("text", "font"), family?.let(::JsonPrimitive) ?: JsonNull)
            val changed = edit.withCarriedChanges(node, node.copy(text = edit.changed(base)), after = null)
            return JsonMergePatch.applyToAllBeats(changed, fontPatch, anchorBeats)
        }
        val shown = JsonMergePatch.resolveNodeAtBeat(node, beat).text ?: return node
        // Picking the font that the build already shows adds no change to it.
        val patch = RichTextFormatEdits.payloadPatch(shown, edit.changed(shown)) ?: return node
        val edited = JsonMergePatch.applyEditAtBeat(node, beat, JsonObject(mapOf("text" to patch)), anchorBeats)
        return edit.withCarriedChanges(node, edited, after = beat)
    }

    /** [text] in the font [family], with its weight, its axes and its words as [setFont] says. */
    internal fun changed(text: TextPayload, family: String?, clearWords: Boolean, role: TextRoleBase): TextPayload {
        val italic = text.italic ?: role.italic
        val oldFont = text.font ?: role.font
        val newFont = family ?: role.font
        val own = FontChange.carryText(text, family, role, from = role.fontAxes?.tags(oldFont, italic), to = role.fontAxes?.tags(newFont, italic))
        val next = text.copy(font = family, weight = own.weight, axes = own.axes)
        val runs = RichTextFormatEdits.runsOf(text.value)
        val words = runs.map { run ->
            if (run.font != null && !clearWords) return@map run // It stays in its own font.
            val runItalic = run.italic ?: italic
            val carried = FontChange.carry(
                run.weight,
                run.axes,
                from = role.fontAxes?.tags(run.font ?: oldFont, runItalic),
                to = role.fontAxes?.tags(newFont, runItalic),
            )
            run.copy(font = null, weight = carried.weight, axes = carried.axes)
        }
        if (!clearWords && words == runs) return next
        // Without [clearWords], words that this does not change keep a font or another value of their own, also
        // when the whole text has the same one now: a later change of the text must not reach them.
        return next.copy(value = RichTextFormatEdits.normalize(next, words, role) { clearWords || it !in runs })
    }

    private class Edit(val family: String?, val clearWords: Boolean, val roleAt: (TextPayload) -> TextRoleBase) {

        fun changed(text: TextPayload, clearWords: Boolean = this.clearWords): TextPayload =
            TextFontChange.changed(text, family, clearWords, roleAt(text))

        /**
         * [edited] with the weight, axes and words that its changes set carried over to the new font: the
         * changes after build [after] up to one that sets a font itself, or all of them when it is `null`. The
         * change that sets a font leads to what it led to before the edit. [original] has the same changes
         * there, before the edit.
         */
        fun withCarriedChanges(original: NodeSpec, edited: NodeSpec, after: Int?): NodeSpec {
            val builds = edited.builds.toMutableList()
            val last = after ?: -1
            var hasOwnWords = false
            for ((from, to) in original.changesAfter(last).zip(edited.changesAfter(last))) {
                val change = original.builds[from] as Build.Change
                val text = change.set["text"] as? JsonObject ?: continue
                val shown = JsonMergePatch.resolveNodeAfterBuild(original, from).text ?: continue
                if ("value" in text) hasOwnWords = true
                val setsOtherFont = after != null && "font" in text
                val wanted = if (setsOtherFont) shown else changed(shown, clearWords && (after == null || !hasOwnWords))
                if (!setsOtherFont) {
                    newTags(shown)?.let { tags -> builds[to] = change.copy(set = carriedSet(change.set, text, tags, shown, wanted)) }
                }
                // What the change does not set comes from the builds before it, which the edit changed.
                val now = JsonMergePatch.resolveNodeAfterBuild(edited.copy(builds = builds.toList()), to).text ?: continue
                val missing = missingPatch(now, wanted)
                if (missing.isNotEmpty()) {
                    val result = builds[to] as Build.Change
                    builds[to] = result.copy(set = JsonMergePatch.composeSetPatch(result.set, JsonObject(mapOf("text" to JsonObject(missing)))))
                }
                if (setsOtherFont) break
            }
            return edited.copy(builds = builds)
        }

        private fun newTags(text: TextPayload): Set<String>? {
            val role = roleAt(text)
            return role.fontAxes?.tags(family ?: role.font, text.italic ?: role.italic)
        }

        /** What a change has to set in `text` so that a text that shows [now] shows the weight, axes and words of [wanted]. */
        private fun missingPatch(now: TextPayload, wanted: TextPayload): Map<String, JsonElement> {
            val role = roleAt(wanted)
            // Two values can be written differently and show the same words.
            fun words(text: TextPayload) = RichTextFormatEdits.normalize(wanted, RichTextFormatEdits.runsOf(text.value), role)
            val value = if (now.value == wanted.value || words(now) == words(wanted)) now.value else wanted.value
            return RichTextFormatEdits.payloadPatch(now, now.copy(weight = wanted.weight, axes = wanted.axes, value = value)).orEmpty()
        }
    }

    /**
     * The [set] of a change, whose `text` is [text], for a font with the axes [tags]. The change led to [shown],
     * and has to lead to [carried]. A change is left as it was when nothing else would be in it.
     */
    private fun carriedSet(
        set: JsonObject,
        text: JsonObject,
        tags: Set<String>,
        shown: TextPayload,
        carried: TextPayload,
    ): JsonObject {
        val axes = text["axes"] as? JsonObject
        val values = LinkedHashMap(text)
        if (axes != null) {
            val lostWeightAxis = FontAxes.WEIGHT in shown.axes && FontAxes.WEIGHT !in carried.axes
            val kept = axes.filterKeys { tag -> tag in tags && (tag != FontAxes.WEIGHT || !lostWeightAxis) }
            if (kept.isEmpty()) values.remove("axes") else values["axes"] = JsonObject(kept)
        }
        val setsWeight = "weight" in text || ("axes" in text && (axes == null || FontAxes.WEIGHT in axes))
        if (setsWeight && FontAxes.WEIGHT !in tags) values["weight"] = carried.weight?.let(::JsonPrimitive) ?: JsonNull
        if (values == text) return set
        val next = if (values.isEmpty()) set - "text" else set + ("text" to JsonObject(values))
        return if (next.isEmpty()) set else JsonObject(next)
    }

    /** The index of each `change` build on a step after [beat], in the order they play. */
    private fun NodeSpec.changesAfter(beat: Int): List<Int> =
        builds.indices.filter { builds[it] is Build.Change && builds[it].beat > beat }.sortedBy { builds[it].beat }
}
