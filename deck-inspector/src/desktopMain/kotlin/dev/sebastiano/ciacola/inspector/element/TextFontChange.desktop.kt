package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FontChange
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The patch that sets the font of a text, or clears it with `null`. */
internal fun textFontPatch(family: String?): JsonObject =
    JsonMergePatch.nestedPatch(listOf("text", "font"), family?.let(::JsonPrimitive) ?: JsonNull)

/**
 * The text [node] with its font set to [family] on build [beat], or on every build when [beat] is `null`.
 * Its own weight and axes change with the font as [FontChange.carry] says: on the build of the edit, and
 * in the changes of the later builds that still use this font.
 *
 * [typography] holds the theme's roles, and [axisTags] the axes of a font, by its name and italic.
 */
internal fun withTextFont(
    node: NodeSpec,
    family: String?,
    beat: Int?,
    anchorBeats: Set<Int>,
    typography: Map<String, TextStyleOverride>,
    axisTags: (family: String?, italic: Boolean) -> Set<String>?,
): NodeSpec {
    val base = node.text ?: return node
    fun newTags(text: TextPayload): Set<String>? {
        val role = text.style?.let(typography::get)
        return axisTags(family ?: role?.font, text.italic ?: role?.italic ?: false)
    }
    fun carried(text: TextPayload): FontChange.WeightAndAxes {
        val role = text.style?.let(typography::get)
        val oldTags = axisTags(text.font ?: role?.font, text.italic ?: role?.italic ?: false)
        return FontChange.carry(text.weight, text.axes, from = oldTags, to = newTags(text))
    }

    if (beat == null) {
        val own = carried(base)
        val changed = node.copy(text = base.copy(weight = own.weight, axes = own.axes))
        return JsonMergePatch.applyToAllBeats(withCarriedChanges(node, changed, after = null, ::newTags, ::carried), textFontPatch(family), anchorBeats)
    }
    val shown = JsonMergePatch.resolveNodeAtBeat(node, beat).text ?: return node
    val own = carried(shown)
    val values = LinkedHashMap<String, JsonElement>()
    values["font"] = family?.let(::JsonPrimitive) ?: JsonNull
    if (own.weight != shown.weight) values["weight"] = JsonPrimitive(own.weight)
    val dropped = shown.axes.keys - own.axes.keys
    if (dropped.isNotEmpty()) values["axes"] = JsonObject(dropped.associateWith { JsonNull })
    val edited = JsonMergePatch.applyEditAtBeat(node, beat, JsonObject(mapOf("text" to JsonObject(values))), anchorBeats)
    // Picking the font that the build already shows adds no change to it, as in patchNodesTransform.
    if (beat > 0 && showsTheSame(node, edited, beat)) return node
    return withCarriedChanges(node, edited, after = beat, ::newTags, ::carried)
}

/**
 * [edited] with the weight and axes that its changes set carried over to the new font: the changes after
 * build [after] up to one that sets a font itself, or all of them when it is `null`. The change that sets
 * a font leads to the weight and axes that it led to before the edit. [original] has the same changes
 * there, before the edit.
 */
private fun withCarriedChanges(
    original: NodeSpec,
    edited: NodeSpec,
    after: Int?,
    newTags: (TextPayload) -> Set<String>?,
    carried: (TextPayload) -> FontChange.WeightAndAxes,
): NodeSpec {
    val builds = edited.builds.toMutableList()
    val last = after ?: -1
    for ((from, to) in original.changesAfter(last).zip(edited.changesAfter(last))) {
        val change = original.builds[from] as Build.Change
        val text = change.set["text"] as? JsonObject ?: continue
        val shown = JsonMergePatch.resolveNodeAfterBuild(original, from).text ?: continue
        val setsOtherFont = after != null && "font" in text
        val wanted = if (setsOtherFont) FontChange.WeightAndAxes(shown.weight, shown.axes) else carried(shown)
        if (!setsOtherFont) {
            val tags = newTags(shown) ?: continue
            builds[to] = change.copy(set = carriedSet(change.set, text, tags, shown, wanted))
        }
        // A weight or an axis that the change does not set comes from the builds before it, which the edit changed.
        val now = JsonMergePatch.resolveNodeAfterBuild(edited.copy(builds = builds.toList()), to).text ?: continue
        val missing = weightAndAxesPatch(now, wanted)
        if (missing.isNotEmpty()) {
            val result = builds[to] as Build.Change
            builds[to] = result.copy(set = JsonMergePatch.composeSetPatch(result.set, JsonObject(mapOf("text" to JsonObject(missing)))))
        }
        if (setsOtherFont) break
    }
    return edited.copy(builds = builds)
}

/** What a change has to set in `text` so that a text that shows [now] shows the weight and axes of [wanted]. */
private fun weightAndAxesPatch(now: TextPayload, wanted: FontChange.WeightAndAxes): Map<String, JsonElement> {
    val values = LinkedHashMap<String, JsonElement>()
    if (now.weight != wanted.weight) values["weight"] = wanted.weight?.let(::JsonPrimitive) ?: JsonNull
    val axes = LinkedHashMap<String, JsonElement>()
    for (tag in now.axes.keys - wanted.axes.keys) axes[tag] = JsonNull
    for ((tag, value) in wanted.axes) if (now.axes[tag] != value) axes[tag] = JsonPrimitive(value)
    if (axes.isNotEmpty()) values["axes"] = JsonObject(axes)
    return values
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
    carried: FontChange.WeightAndAxes,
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
