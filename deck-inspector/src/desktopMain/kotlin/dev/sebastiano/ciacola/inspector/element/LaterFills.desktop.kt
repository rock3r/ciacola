package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FillSerializer
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Where an element stores a fill, and how to read it. */
private class FillPlace(val path: List<String>, val fillOf: (NodeSpec) -> Fill?)

private val FILL_PLACES: List<FillPlace> = listOf(FillPlace(listOf(NodeKind.Shape.payloadKey, "fill")) { it.shape?.fill }) +
    listOf(NodeKind.Text, NodeKind.Code, NodeKind.Stack, NodeKind.Row, NodeKind.Column)
        .map { kind -> FillPlace(listOf(kind.payloadKey, "surface", "fill")) { surfaceOf(it)?.fill } }

/**
 * [edited], an edit of [node] on build [beat] alone, with the fills that the later builds of [node] set
 * themselves. A later build can set only a part of a gradient or an image, for example the angle. When the
 * edit takes away the fill it changes, that part alone is no fill, and the store refuses the edit.
 * So that build then stores the whole fill it drew before.
 */
internal fun withLaterFills(node: NodeSpec, edited: NodeSpec, beat: Int): NodeSpec {
    if (edited === node) return edited
    // The edit changes no build after [beat], so the same change is at the same position in both.
    val before = node.changesAfter(beat)
    return edited.changesAfter(beat).foldIndexed(edited) { position, result, index ->
        val change = result.builds[index] as Build.Change
        val place = FILL_PLACES.firstOrNull { jsonPathValue(change.set, it.path) is JsonObject } ?: return@foldIndexed result
        val was = before.getOrNull(position)?.let { place.fillOf(JsonMergePatch.resolveNodeAfterBuild(node, it)) } ?: return@foldIndexed result
        val now = try {
            place.fillOf(JsonMergePatch.resolveNodeAfterBuild(result, index))
        } catch (_: IllegalArgumentException) {
            null // Only a part of a fill is left.
        }
        // An edit inside the same gradient or image goes on to the later builds, as every edit there does.
        if (now != null && now::class == was::class) return@foldIndexed result
        val whole = JsonMergePatch.nestedPatch(place.path, Json.encodeToJsonElement(FillSerializer, was))
        result.copy(builds = result.builds.toMutableList().also { it[index] = change.copy(set = JsonMergePatch.composeSetPatch(change.set, whole)) })
    }
}
