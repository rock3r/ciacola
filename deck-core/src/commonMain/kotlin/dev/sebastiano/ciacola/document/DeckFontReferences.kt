package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One place in a deck that names a font family. [address] uses the validator's address style. */
data class DeckFontReference(val family: String, val address: String, val kind: Kind) {
    enum class Kind { ThemeRole, Text, TextRun, BuildPatch, FontCycle }

    /** The validator's message for a reference to an undeclared family. */
    val message: String
        get() = when (kind) {
            Kind.ThemeRole -> "Theme typography role references undeclared font '$family'."
            Kind.Text -> "Text node references undeclared font '$family'."
            Kind.TextRun -> "Text run references undeclared font '$family'."
            Kind.BuildPatch -> "Build step sets text to undeclared font '$family'."
            Kind.FontCycle -> "Font cycle references undeclared font '$family'."
        }
}

/**
 * Every font family a deck names: theme roles, text nodes and their inline runs, text that a later
 * build step patches in, and the families a font cycle swaps through. Validation and font removal
 * share this walk, so a family that validation checks is also one that removal keeps.
 */
object DeckFontReferences {
    fun of(document: DeckDocument): List<DeckFontReference> = buildList {
        for ((themeName, theme) in document.themes) {
            for ((role, style) in theme.typography) {
                style.font?.let { add(DeckFontReference(it, "<root>/themes/$themeName/$role", DeckFontReference.Kind.ThemeRole)) }
            }
        }
        for (slide in document.slides) walk(slide.id, slide.nodes)
    }

    /** The families [node]'s own text names: the whole text first, then each inline run. */
    fun ofText(node: NodeSpec, address: String): List<DeckFontReference> {
        val text = node.text ?: return emptyList()
        return buildList {
            text.font?.let { add(DeckFontReference(it, address, DeckFontReference.Kind.Text)) }
            (text.value as? RichTextValue.Runs)?.runs?.forEach { run ->
                run.font?.let { add(DeckFontReference(it, address, DeckFontReference.Kind.TextRun)) }
            }
        }
    }

    /** The families a `change` build adds to the text: those of [after] that [before] does not name. */
    fun patchedText(before: NodeSpec, after: NodeSpec, buildAddr: String): List<DeckFontReference> {
        val known = ofText(before, buildAddr).map { it.family }.toSet()
        return ofText(after, buildAddr)
            .filter { it.family !in known }
            .map { it.copy(kind = DeckFontReference.Kind.BuildPatch) }
            .distinctBy { it.family }
    }

    /** The families in a font cycle's comma-separated `fonts` argument. */
    fun cycleFonts(args: Map<String, JsonElement>): List<String> =
        (args[FONTS_ARG] as? JsonPrimitive)?.contentOrNull.orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun MutableList<DeckFontReference>.walk(slideId: String, nodes: List<NodeSpec>) {
        for (node in nodes) {
            val addr = "$slideId/${node.id}"
            addAll(ofText(node, addr))
            node.magicMove?.let { motion ->
                listOfNotNull(motion.enter, motion.exit).forEach { addCycle(it.args, "$addr/magicMove") }
            }
            for ((idx, build) in node.builds.withIndex()) {
                val buildAddr = build.id?.let { "$addr#$it" } ?: "$addr#builds[$idx]"
                when (build) {
                    is Build.Enter -> addCycle(build.args, buildAddr)
                    is Build.Exit -> addCycle(build.args, buildAddr)
                    is Build.Emphasis -> addCycle(build.args, buildAddr)
                    is Build.Change -> patchedNode(node, build)?.let { after ->
                        addAll(patchedText(node, after, buildAddr))
                    }
                    else -> Unit
                }
            }
            walk(slideId, node.children)
        }
    }

    private fun MutableList<DeckFontReference>.addCycle(args: Map<String, JsonElement>, address: String) {
        cycleFonts(args).forEach { add(DeckFontReference(it, address, DeckFontReference.Kind.FontCycle)) }
    }

    /** [node] with [build]'s `set` merged in, or null when the result does not decode. */
    private fun patchedNode(node: NodeSpec, build: Build.Change): NodeSpec? = runCatching {
        val base = JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        JsonMergePatch.strictJson.decodeFromJsonElement(NodeSpec.serializer(), JsonMergePatch.apply(base, build.set))
    }.getOrNull()

    private const val FONTS_ARG = "fonts"
}
