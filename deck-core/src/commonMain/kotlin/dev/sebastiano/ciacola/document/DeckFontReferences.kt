package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One place in a deck that names a font family. [address] uses the validator's address style. */
data class DeckFontReference(val family: String, val address: String, val kind: Kind) {
    enum class Kind { ThemeRole, Text, TextRun, ParticleGlyph, BuildPatch, FontCycle, SystemFallback, EmojiFallback }

    /** The validator's message for a reference to an undeclared family. */
    val message: String
        get() = when (kind) {
            Kind.ThemeRole -> "Theme typography role references undeclared font '$family'."
            Kind.Text -> "Text node references undeclared font '$family'."
            Kind.TextRun -> "Text run references undeclared font '$family'."
            Kind.ParticleGlyph -> "Particle glyphs reference undeclared font '$family'."
            Kind.BuildPatch -> "Build step sets undeclared font '$family'."
            Kind.FontCycle -> "Font cycle references undeclared font '$family'."
            Kind.SystemFallback -> "System font falls back to undeclared font '$family'."
            Kind.EmojiFallback -> "Emoji fallback font '$family' is not declared."
        }
}

/**
 * Every font family a deck uses. Validation and font removal share this walk, so a family that
 * validation checks is also one that removal keeps.
 *
 * These are all the fields that name a family. Charts, tables, code, connectors and specimens have
 * no font field of their own: they draw with a theme typography role (charts and tables use `body`,
 * code uses `code` and `codeCompact`), so the theme roles cover them.
 * - `themes.<name>.typography.<role>.font`
 * - `text.font` and `text.value[].font` (inline runs)
 * - `particles.look.font` (glyph particles)
 * - the comma-separated `fonts` argument of a `fontCycle` build or Magic Move motion
 * - any of the node fields above that a `change` build's `set` patches in
 * - the text and particle fields above that a reprise's `overrides` patch in
 * - `fonts[].fallback` (the bundled family a system font falls back to)
 * - a face with `role: "emoji"`: the renderer falls back to it for any glyph the main face lacks,
 *   so it is in use whenever the deck draws text
 */
object DeckFontReferences {
    fun of(document: DeckDocument): List<DeckFontReference> = buildList {
        for ((themeName, theme) in document.themes) {
            for ((role, style) in theme.typography) {
                style.font?.let { add(DeckFontReference(it, "<root>/themes/$themeName/$role", DeckFontReference.Kind.ThemeRole)) }
            }
        }
        for (face in document.fonts) {
            face.fallback?.let { add(DeckFontReference(it, "<root>/fonts/${face.family}", DeckFontReference.Kind.SystemFallback)) }
        }
        val slidesById = document.slides.associateBy { it.id }
        for (slide in document.slides) {
            walk(slide.id, slide.nodes)
            addAll(ofOverrides(slide, slidesById))
        }
        if (document.slides.any { slide -> anyNode(slide.nodes) { it.drawsText() } }) {
            document.fonts.filter { it.role == DeckFontDeclaration.ROLE_EMOJI }.map { it.family }.distinct().forEach {
                add(DeckFontReference(it, "<root>/fonts/$it", DeckFontReference.Kind.EmojiFallback))
            }
        }
    }

    /** The families [node] itself names: its text, then each inline run, then its particle glyphs. */
    fun ofNode(node: NodeSpec, address: String): List<DeckFontReference> = buildList {
        node.text?.let { text ->
            text.font?.let { add(DeckFontReference(it, address, DeckFontReference.Kind.Text)) }
            (text.value as? RichTextValue.Runs)?.runs?.forEach { run ->
                run.font?.let { add(DeckFontReference(it, address, DeckFontReference.Kind.TextRun)) }
            }
        }
        node.particles?.look?.font?.let { add(DeckFontReference(it, address, DeckFontReference.Kind.ParticleGlyph)) }
    }

    /** The families a `change` build adds to a node: those [after] names that [before] does not. */
    fun patched(before: NodeSpec, after: NodeSpec, buildAddr: String): List<DeckFontReference> {
        val known = ofNode(before, buildAddr).map { it.family }.toSet()
        return ofNode(after, buildAddr)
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
            addAll(ofNode(node, addr))
            node.magicMove?.let { motion ->
                listOfNotNull(motion.enter, motion.exit).forEach { addCycle(it.args, "$addr/magicMove") }
            }
            for ((idx, build) in node.builds.withIndex()) {
                val buildAddr = build.id?.let { "$addr#$it" } ?: "$addr#builds[$idx]"
                when (build) {
                    is Build.Enter -> addCycle(build.args, buildAddr)
                    is Build.Exit -> addCycle(build.args, buildAddr)
                    is Build.Emphasis -> addCycle(build.args, buildAddr)
                    is Build.Change -> patchedNode(node, build)?.let { after -> addAll(patched(node, after, buildAddr)) }
                    else -> Unit
                }
            }
            walk(slideId, node.children)
        }
    }

    /** The families a reprise's `overrides` add to the hub's nodes: those the hub does not name there. Empty for any other slide. */
    fun ofOverrides(slide: SlideSpec, slidesById: Map<String, SlideSpec>): List<DeckFontReference> = buildList {
        if (slide.reprise == null || slide.overrides.isEmpty()) return@buildList
        fun shown(reprise: SlideSpec): Map<String, NodeSpec> = buildMap {
            fun collect(nodes: List<NodeSpec>): Unit = nodes.forEach { put(it.id, it); collect(it.children) }
            collect(ZoomNavigation.resolveReprise(reprise, slidesById).nodes)
        }
        val hubNodes = shown(slide.copy(overrides = emptyMap()))
        val shownNodes = shown(slide)
        for (id in slide.overrides.keys) {
            val addr = "${slide.id}/overrides/$id"
            val known = hubNodes[id]?.let { ofNode(it, addr) }.orEmpty().map { it.family }.toSet()
            addAll(shownNodes[id]?.let { ofNode(it, addr) }.orEmpty().filter { it.family !in known })
        }
    }

    private fun MutableList<DeckFontReference>.addCycle(args: Map<String, JsonElement>, address: String) {
        cycleFonts(args).forEach { add(DeckFontReference(it, address, DeckFontReference.Kind.FontCycle)) }
    }

    /** Whether [node] draws characters: text, code, a chart's labels, the cells of a table, or glyph particles. */
    private fun NodeSpec.drawsText(): Boolean =
        text != null || code != null || chart != null || table != null || particles?.look?.kind == ParticleLookKinds.GLYPH

    private fun anyNode(nodes: List<NodeSpec>, predicate: (NodeSpec) -> Boolean): Boolean =
        nodes.any { predicate(it) || anyNode(it.children, predicate) }

    /** [node] with [build]'s `set` merged in, or null when the result does not decode. */
    private fun patchedNode(node: NodeSpec, build: Build.Change): NodeSpec? = runCatching {
        val base = JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), node).jsonObject
        JsonMergePatch.strictJson.decodeFromJsonElement(NodeSpec.serializer(), JsonMergePatch.apply(base, build.set))
    }.getOrNull()

    private const val FONTS_ARG = "fonts"
}
