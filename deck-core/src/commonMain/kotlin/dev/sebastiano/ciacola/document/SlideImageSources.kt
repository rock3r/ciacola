package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The `src` of every image this slide can show: its background, its nodes, and what `change` builds set. */
fun SlideSpec.imageSources(): Set<String> = buildSet {
    fun addNode(node: NodeSpec) {
        addAll(node.imageSources())
        node.children.forEach(::addNode)
    }
    addFill(background)
    nodes.forEach(::addNode)
}

/**
 * The `src` of every image this node can show, without its children: its own image and fills, and those
 * that `change` builds set. They are read from the changed node, because other settings, such as a
 * specimen's parameters, can be named `src` too.
 */
fun NodeSpec.imageSources(): Set<String> = buildSet {
    addShown(this@imageSources)
    builds.forEachIndexed { index, build ->
        if (build is Build.Change && imageSourcesIn(build.set).isNotEmpty()) {
            // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
            runCatching { JsonMergePatch.resolveNodeAfterBuild(this@imageSources, index) }.onSuccess { addShown(it) }
        }
    }
}

private fun MutableSet<String>.addShown(node: NodeSpec) {
    node.image?.let { add(it.src) }
    node.forEachFill { _, fill -> addFill(fill) }
}

/** Where an element has a [Fill]. */
internal enum class FillPlace { Surface, Shape, Lens }

/** Calls [visit] for each fill of this node as it is now, without its children and its builds. */
internal fun NodeSpec.forEachFill(visit: (place: FillPlace, fill: Fill) -> Unit) {
    text?.surface?.fill?.let { visit(FillPlace.Surface, it) }
    code?.surface?.fill?.let { visit(FillPlace.Surface, it) }
    shape?.fill?.let { visit(FillPlace.Shape, it) }
    stack?.surface?.fill?.let { visit(FillPlace.Surface, it) }
    row?.surface?.fill?.let { visit(FillPlace.Surface, it) }
    column?.surface?.fill?.let { visit(FillPlace.Surface, it) }
    loupe?.lensFill?.let { visit(FillPlace.Lens, it) }
}

private fun MutableSet<String>.addFill(fill: Fill?) {
    if (fill is Fill.Image) add(fill.image.src)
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
