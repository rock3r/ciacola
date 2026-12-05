package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Renames node id references inside a `Build.Change.set` merge patch, which has the shape of a node.
 * It covers the same fields that a rename updates on the node itself: connector `from`/`to`, loupe
 * `target`, particle field `target`, and physics body `text`/`node`.
 */
internal object NodeRefPatchRename {

    fun rename(set: JsonObject, oldId: String, newId: String): JsonObject {
        var patch = set
        patch = patch.updateObject("connector") { it.renameValues(setOf("from", "to"), oldId, newId) }
        patch = patch.updateObject("loupe") { it.renameValues(setOf("target"), oldId, newId) }
        patch = patch.updateObject("particles") { particles ->
            var p = particles.updateArray("fields") { it.renameValues(setOf("target"), oldId, newId) }
            p = p.updateObject("physics") { physics ->
                physics.updateArray("bodies") { it.renameValues(setOf("text", "node"), oldId, newId) }
            }
            p
        }
        return patch
    }

    private fun JsonObject.updateObject(key: String, transform: (JsonObject) -> JsonObject): JsonObject {
        val value = this[key] as? JsonObject ?: return this
        val updated = transform(value)
        return if (updated == value) this else JsonObject(this + (key to updated))
    }

    private fun JsonObject.updateArray(key: String, transform: (JsonObject) -> JsonObject): JsonObject {
        val value = this[key] as? JsonArray ?: return this
        val updated = JsonArray(value.map { element -> (element as? JsonObject)?.let(transform) ?: element })
        return if (updated == value) this else JsonObject(this + (key to updated))
    }

    private fun JsonObject.renameValues(keys: Set<String>, oldId: String, newId: String): JsonObject {
        val changed = keys.filter { k -> (this[k] as? JsonPrimitive)?.let { it.isString && it.content == oldId } == true }
        if (changed.isEmpty()) return this
        val replacement: Map<String, JsonElement> = changed.associateWith { JsonPrimitive(newId) }
        return JsonObject(this + replacement)
    }
}
