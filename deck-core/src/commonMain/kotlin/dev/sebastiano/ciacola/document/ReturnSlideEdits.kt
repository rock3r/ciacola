package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * Edits of an element on a return slide. The slide stores no elements, so an edit goes into its
 * [SlideSpec.overrides]: the hub and its other return slides stay as they are.
 */
object ReturnSlideEdits {

    /**
     * [doc] with [motion] as the Magic Move motion of the element [nodeId] on the return slide [slideId]. The
     * slide stores only what differs from its hub. Any other slide or an unknown element returns [doc].
     */
    fun setMagicMove(doc: DeckDocument, slideId: String, nodeId: String, motion: MagicMoveNodeMotion?): DeckDocument {
        val slide = doc.slides.firstOrNull { it.id == slideId && it.reprise != null } ?: return doc
        val withoutOwn = ZoomNavigation.resolveReprise(slide.copy(overrides = slide.overrides - nodeId), doc.slides.associateBy { it.id })
        val ofHub = findNode(withoutOwn.nodes, nodeId) ?: return doc
        val change = changeOf(ofHub.magicMove?.let(::encode), motion?.let(::encode))
        val patch = LinkedHashMap<String, JsonElement>(slide.overrides[nodeId].orEmpty())
        if (change == null) patch.remove("magicMove") else patch["magicMove"] = change
        val overrides = LinkedHashMap(slide.overrides)
        if (patch.isEmpty()) overrides.remove(nodeId) else overrides[nodeId] = JsonObject(patch)
        if (overrides == slide.overrides) return doc
        return doc.copy(slides = doc.slides.map { if (it.id == slideId) it.copy(overrides = overrides) else it })
    }

    private fun encode(motion: MagicMoveNodeMotion): JsonElement =
        JsonMergePatch.strictJson.encodeToJsonElement(MagicMoveNodeMotion.serializer(), motion)

    /** The merge patch that makes [from] into [to], with `null` for what goes away. No patch when they are equal. */
    private fun changeOf(from: JsonElement?, to: JsonElement?): JsonElement? = when {
        from == to -> null
        to == null -> JsonNull
        from is JsonObject && to is JsonObject ->
            JsonObject((from.keys + to.keys).mapNotNull { key -> changeOf(from[key], to[key])?.let { key to it } }.toMap())
        else -> to
    }

    private fun findNode(nodes: List<NodeSpec>, id: String): NodeSpec? =
        nodes.firstNotNullOfOrNull { if (it.id == id) it else findNode(it.children, id) }
}
