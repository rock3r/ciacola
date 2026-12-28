package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** Whether a `change` of this node sets [key] on [lastBeat] or before it, or on any build when that is `null`. */
internal fun NodeSpec.hasChangeOf(key: String, lastBeat: Int?): Boolean =
    builds.any { it is Build.Change && key in it.set && (lastBeat == null || it.beat <= lastBeat) }

/**
 * Edits the value under the top-level [key] of [node] on [onlyBeat], or on every build when that is
 * `null`. [valueOf] reads the value of a node as JSON, and [wanted] gives the one it must have, or `null`
 * for none. Only the fields that differ are written, so a build keeps the other fields it sets.
 */
internal fun editPayloadOnBuilds(
    node: NodeSpec,
    key: String,
    onlyBeat: Int?,
    anchorBeats: Set<Int>,
    valueOf: (NodeSpec) -> JsonObject?,
    wanted: (NodeSpec) -> JsonObject?,
): NodeSpec {
    if (onlyBeat == null) sameEditOnAllBuilds(node, key, anchorBeats, valueOf, wanted)?.let { return it }
    return editBuilds(node, onlyBeat, anchorBeats) { was, now -> payloadPatch(key, valueOf(now), wanted(was)) }
}

/**
 * [node] with one edit in its base values and without the edited fields in its changes, as the other
 * sections edit all builds. `null` when a build would then not have the value [wanted] gives it.
 */
private fun sameEditOnAllBuilds(
    node: NodeSpec,
    key: String,
    anchorBeats: Set<Int>,
    valueOf: (NodeSpec) -> JsonObject?,
    wanted: (NodeSpec) -> JsonObject?,
): NodeSpec? {
    val patch = node.eachBuildState().mapNotNull { payloadPatch(key, valueOf(it), wanted(it)) }
        .reduceOrNull { all, next -> JsonMergePatch.composeSetPatch(all, next) } ?: return node
    val edited = JsonMergePatch.applyToAllBeats(node, patch, anchorBeats)
    val fits = try {
        buildBeats(node).all { beat ->
            valueOf(JsonMergePatch.resolveNodeAtBeat(edited, beat)) == wanted(JsonMergePatch.resolveNodeAtBeat(node, beat))
        }
    } catch (_: IllegalArgumentException) {
        false // A build that needs a value of its own does not decode without it.
    }
    return edited.takeIf { fits }
}

/** The merge patch that turns the value [now] under [key] into [want], or `null` when they are the same. */
private fun payloadPatch(key: String, now: JsonObject?, want: JsonObject?): JsonObject? {
    if (now == want) return null
    val value = when {
        want == null -> JsonNull
        now == null -> want
        else -> changedFields(now, want)
    }
    return JsonObject(mapOf(key to value))
}

/**
 * The fields of [want] that differ from [now], and `null` for those that go. A field that is an object is
 * written whole: a part of it, such as only the X of a step, is no valid value once an earlier build loses it.
 */
private fun changedFields(now: JsonObject, want: JsonObject): JsonObject {
    val changed = LinkedHashMap<String, JsonElement>()
    for (field in now.keys + want.keys) {
        val old = now[field]
        val new = want[field]
        if (old == new) continue
        changed[field] = if (old is JsonObject && new is JsonObject) JsonObject((old.keys - new.keys).associateWith { JsonNull } + new) else new ?: JsonNull
    }
    return JsonObject(changed)
}
