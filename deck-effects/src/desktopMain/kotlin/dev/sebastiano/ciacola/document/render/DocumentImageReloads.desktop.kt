package dev.sebastiano.ciacola.document.render

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What [DocumentAssetReloader] reloaded, for work that keeps results drawn from images. Views of an
 * image follow its file by themselves.
 */
object DocumentImageReloads {
    /** How many reloads there were, of any image. Snapshot state, so a reader runs again after one. */
    val count: Int get() = DocumentAssetLoader.reloadCount.intValue

    /** How often the image [src] was reloaded: part of the key of a result that was drawn with it. */
    fun of(deckId: String, src: String, assetsRootDir: String?): Int =
        DocumentAssetLoader.version(deckId, src, assetsRootDir).intValue

    /** Every `src` in the JSON of a deck or slide, so images that `change` builds swap in are found too. */
    fun sourcesIn(json: JsonElement): Set<String> = buildSet { collectSources(json) }

    private fun MutableSet<String>.collectSources(element: JsonElement) {
        when (element) {
            is JsonObject -> for ((key, value) in element) {
                if (key == "src" && value is JsonPrimitive && value.isString) add(value.content) else collectSources(value)
            }
            is JsonArray -> element.forEach { collectSources(it) }
            is JsonPrimitive -> Unit
        }
    }
}
