package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Renames node id references inside a node-shaped JSON object: a `Build.Change.set` merge patch, or
 * the value of a reprise `overrides` entry. It covers every place a node object can name a node id:
 *
 * - its own `id`, and the `id` of nested nodes in `stack`, `row`, `column` and `loupe` `children`;
 * - `builds[].after` (`"id"` or `"id#build"`), the `set` patch of nested change builds, and the
 *   `stagger.manual` keys of builds delivered `by: child`;
 * - connector `from` and `to`, loupe `target`;
 * - particle field `target`, and physics body `text` and `node`.
 *
 * Other values are left alone, even when their text equals the old id.
 */
internal object NodeRefPatchRename {

    private val CONTAINER_KEYS = listOf("stack", "row", "column", "loupe")

    fun rename(node: JsonObject, oldId: String, newId: String): JsonObject {
        var n = node.renameValues(setOf("id"), oldId, newId)
        n = n.updateArray("builds") { build ->
            var b = build.updateString("after") { after ->
                when {
                    after == oldId -> newId
                    after.startsWith("$oldId#") -> newId + after.removePrefix(oldId)
                    else -> after
                }
            }
            b = b.updateObject("set") { rename(it, oldId, newId) }
            // A `by: child` delivery keys its manual stagger delays by child id.
            if ((b["by"] as? JsonPrimitive)?.content == "child") {
                b = b.updateObject("stagger") { stagger -> stagger.updateObject("manual") { it.renameKey(oldId, newId) } }
            }
            b
        }
        n = n.updateObject("connector") { it.renameValues(setOf("from", "to"), oldId, newId) }
        n = n.updateObject("loupe") { it.renameValues(setOf("target"), oldId, newId) }
        n = n.updateObject("particles") { particles ->
            var p = particles.updateArray("fields") { it.renameValues(setOf("target"), oldId, newId) }
            p = p.updateObject("physics") { physics ->
                physics.updateArray("bodies") { it.renameValues(setOf("text", "node"), oldId, newId) }
            }
            p
        }
        for (key in CONTAINER_KEYS) {
            n = n.updateObject(key) { container -> container.updateArray("children") { rename(it, oldId, newId) } }
        }
        return n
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

    private fun JsonObject.updateString(key: String, transform: (String) -> String): JsonObject {
        val value = this[key] as? JsonPrimitive ?: return this
        if (!value.isString) return this
        val updated = transform(value.content)
        return if (updated == value.content) this else JsonObject(this + (key to JsonPrimitive(updated)))
    }

    private fun JsonObject.renameKey(oldKey: String, newKey: String): JsonObject {
        if (oldKey !in this) return this
        return JsonObject(entries.associate { (k, v) -> (if (k == oldKey) newKey else k) to v })
    }

    private fun JsonObject.renameValues(keys: Set<String>, oldId: String, newId: String): JsonObject {
        val changed = keys.filter { k -> (this[k] as? JsonPrimitive)?.let { it.isString && it.content == oldId } == true }
        if (changed.isEmpty()) return this
        val replacement: Map<String, JsonElement> = changed.associateWith { JsonPrimitive(newId) }
        return JsonObject(this + replacement)
    }
}
