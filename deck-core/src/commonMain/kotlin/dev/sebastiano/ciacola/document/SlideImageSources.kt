package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The `src` of every image this slide can show: its background, its nodes, and what `change` builds set. */
fun SlideSpec.imageSources(): Set<String> = buildSet {
    fun addFill(fill: Fill?) {
        if (fill is Fill.Image) add(fill.image.src)
    }
    fun addNode(node: NodeSpec) {
        node.image?.let { add(it.src) }
        addFill(node.text?.surface?.fill)
        addFill(node.code?.surface?.fill)
        addFill(node.shape?.fill)
        addFill(node.stack?.surface?.fill)
        addFill(node.row?.surface?.fill)
        addFill(node.column?.surface?.fill)
        addFill(node.loupe?.lensFill)
        for (build in node.builds) if (build is Build.Change) addAll(imageSourcesIn(build.set))
        node.children.forEach(::addNode)
    }
    addFill(background)
    nodes.forEach(::addNode)
}

/** Every `src` in the JSON of a deck, a slide or a patch. */
fun imageSourcesIn(json: JsonElement): Set<String> = buildSet { collectSources(json) }

private fun MutableSet<String>.collectSources(element: JsonElement) {
    when (element) {
        is JsonObject -> for ((key, value) in element) {
            if (key == "src" && value is JsonPrimitive && value.isString) add(value.content) else collectSources(value)
        }
        is JsonArray -> element.forEach { collectSources(it) }
        is JsonPrimitive -> Unit
    }
}
