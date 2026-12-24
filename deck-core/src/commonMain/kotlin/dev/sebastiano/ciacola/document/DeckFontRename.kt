package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Renames font family references across a deck. It visits the same fields as [DeckFontReferences]:
 * theme typography roles, `fonts[].fallback`, `text.font`, inline runs, glyph particles, the `fonts`
 * argument of Font cycle builds and Magic Move motions, and those node fields inside a `change`
 * build's `set` or a reprise's `overrides`.
 *
 * It does not rename the declarations in `fonts` themselves. The caller decides which faces stay.
 */
object DeckFontRename {
    /**
     * Returns [document] with each family reference replaced by `rename(family)`. When [rename]
     * returns its argument for every reference, the result equals [document].
     */
    fun apply(document: DeckDocument, rename: (String) -> String): DeckDocument {
        val themes = document.themes.mapValues { (_, theme) ->
            theme.copy(typography = theme.typography.mapValues { (_, style) -> style.copy(font = style.font?.let(rename)) })
        }
        val fonts = document.fonts.map { face -> face.copy(fallback = face.fallback?.let(rename)) }
        val slides = document.slides.map { slide ->
            slide.copy(
                nodes = slide.nodes.map { it.renamed(rename) },
                overrides = slide.overrides.mapValues { (_, patch) -> renamedPatch(patch, rename) },
            )
        }
        return document.copy(themes = themes, fonts = fonts, slides = slides)
    }

    private fun NodeSpec.renamed(rename: (String) -> String): NodeSpec = copy(
        text = text?.renamed(rename),
        particles = particles?.let { it.copy(look = it.look.copy(font = it.look.font?.let(rename))) },
        magicMove = magicMove?.let { motion ->
            motion.copy(
                enter = motion.enter?.let { it.copy(args = renamedCycle(it.args, rename)) },
                exit = motion.exit?.let { it.copy(args = renamedCycle(it.args, rename)) },
            )
        },
        builds = builds.map { build ->
            when (build) {
                is Build.Enter -> build.copy(args = renamedCycle(build.args, rename))
                is Build.Exit -> build.copy(args = renamedCycle(build.args, rename))
                is Build.Emphasis -> build.copy(args = renamedCycle(build.args, rename))
                is Build.Change -> build.copy(set = renamedPatch(build.set, rename))
                else -> build
            }
        },
    ).withChildren(children.map { it.renamed(rename) })

    private fun TextPayload.renamed(rename: (String) -> String): TextPayload = copy(
        font = font?.let(rename),
        value = when (val current = value) {
            is RichTextValue.Runs -> RichTextValue.Runs(current.runs.map { run -> run.copy(font = run.font?.let(rename)) })
            else -> current
        },
    )

    /** [args] with each family in the comma-separated `fonts` value renamed. Spacing is kept. */
    private fun renamedCycle(args: Map<String, JsonElement>, rename: (String) -> String): Map<String, JsonElement> {
        val value = (args[FONTS_ARG] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return args
        val renamed = value.split(',').joinToString(",") { part ->
            val family = part.trim()
            if (family.isEmpty()) part else part.replace(family, rename(family))
        }
        return if (renamed == value) args else args + (FONTS_ARG to JsonPrimitive(renamed))
    }

    /** A node patch (a `change` build's `set`, or a reprise override) with `text.font`, `text.value[].font` and `particles.look.font` renamed. */
    private fun renamedPatch(set: JsonObject, rename: (String) -> String): JsonObject =
        set.update("text") { text ->
            text.update("font") { renamedString(it, rename) }.update("value") { value ->
                if (value !is JsonArray) value else JsonArray(value.map { run -> run.update("font") { renamedString(it, rename) } })
            }
        }.update("particles") { particles ->
            particles.update("look") { look -> look.update("font") { renamedString(it, rename) } }
        }

    private fun renamedString(element: JsonElement, rename: (String) -> String): JsonElement {
        val primitive = element as? JsonPrimitive ?: return element
        if (!primitive.isString) return element
        val renamed = rename(primitive.content)
        return if (renamed == primitive.content) element else JsonPrimitive(renamed)
    }

    /** This element with [key] replaced by `transform(value)` when it is an object that has [key]. */
    private fun JsonElement.update(key: String, transform: (JsonElement) -> JsonElement): JsonElement {
        val obj = this as? JsonObject ?: return this
        val current = obj[key] ?: return this
        val next = transform(current)
        return if (next == current) this else JsonObject(obj + (key to next))
    }

    private fun JsonObject.update(key: String, transform: (JsonElement) -> JsonElement): JsonObject =
        (this as JsonElement).update(key, transform) as JsonObject

    private const val FONTS_ARG = "fonts"
}
