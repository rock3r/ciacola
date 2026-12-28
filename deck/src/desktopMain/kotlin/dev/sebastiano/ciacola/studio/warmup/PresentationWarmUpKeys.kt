package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.imageSourcesIn
import dev.sebastiano.ciacola.document.render.resolveActiveThemeSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The warm-up key of each slide of [document] (by scene index, skipped slides left out), when it is
 * drawn with the theme [themeName].
 *
 * A key holds everything that decides how the slide looks. Part of it is truly deck-wide, and is in
 * every key: the theme name, the resolved theme spec (so editing the active theme changes every key
 * and the whole deck is drawn again), and the stage size.
 *
 * The rest of the deck-wide settings are maps that slides look up by name. A key holds only the
 * entries its slide uses, so an edit to one palette, loop or font re-warms only the slides that use
 * it. See [SlideReferences] for how the entries are found. An entry whose users cannot be worked out
 * is in every key: drawing a slide again for nothing is better than presenting it cold.
 *
 * Speaker notes are in no key: they are not drawn, so typing them re-warms nothing.
 *
 * The slides a slide shows are part of its key too: the slide it reprises and the slides its zoom
 * thumbnails show.
 *
 * [imageVersion] tells how often an image, by its `src`, was reloaded from disk. It is asked each time
 * a key is, so the key of a slide changes when an image that it shows was reloaded.
 */
internal fun presentationWarmUpSceneKey(
    document: DeckDocument,
    themeName: String?,
    imageVersion: (src: String) -> Int = { 0 },
): (sceneIndex: Int) -> Any? {
    val drawn = document.withoutNotes()
    val visible = drawn.slides.filterNot { it.skipped }
    val theme = resolveActiveThemeSpec(drawn, themeName)
    val references = SlideReferences(drawn, theme)
    val deckWide = DeckWideLook(themeName = themeName, theme = theme, stage = drawn.stage)
    val cache = arrayOfNulls<SceneLook>(visible.size)
    return { sceneIndex ->
        val slide = visible.getOrNull(sceneIndex)
        val look = if (slide == null) {
            SceneLook(emptyList(), deckWide, references.sharedUses, images = emptySet())
        } else {
            cache[sceneIndex] ?: references.lookOf(slide, deckWide).also { cache[sceneIndex] = it }
        }
        look to look.images.associateWith(imageVersion)
    }
}

/** Notes are not drawn, so editing them must not change how a slide looks. */
private fun DeckDocument.withoutNotes(): DeckDocument =
    copy(slides = slides.map { slide -> slide.copy(beats = slide.beats.map { it.copy(notes = null) }) })

private data class SceneLook(
    /** The slide, then every slide it shows: the slide it reprises and its zoom targets. */
    val slides: List<SlideSpec>,
    val deckWide: DeckWideLook,
    val uses: DeckEntries,
    /** The `src` of every image that [slides] show. */
    val images: Set<String>,
)

private data class DeckWideLook(
    val themeName: String?,
    val theme: DeckThemeSpec?,
    val stage: StageSize,
)

/** The entries of the deck-wide maps that one slide uses. Names that are not defined map to `null`. */
private data class DeckEntries(
    val palettes: Map<String, SlidePaletteSpec?>,
    val loopPeriodsMs: Map<String, Long>,
    val loopConfigs: Map<String, LoopConfigSpec>,
    val fonts: List<DeckFontDeclaration>,
    /** Whether the deck declares any font: with none, no font resolver is used at all. */
    val anyFontDeclared: Boolean,
)

/**
 * Works out which entries of the deck-wide maps each slide uses.
 *
 * - **Palettes.** A slide names its palette in [SlideSpec.palette]. The renderer looks up no other
 *   palette for it: there is no theme default palette.
 * - **Loops.** Loop periods and configs are keyed by loop id. A specimen declares its loops, and the
 *   id is `slideId/nodeId/name` for a per-node loop or `specimenRef/name` for a shared one. A slide
 *   uses the keys under its own id and under the refs of the specimens it shows. A key that starts
 *   with no slide id and no specimen ref of the deck cannot be attributed, so every slide uses it.
 * - **Fonts.** Text names a font family (a node's `font`, a theme typography role, a span). A slide
 *   uses the declarations whose family any of its strings or the theme's strings names, and their
 *   `fallback` families. These are in every key: declarations with a `role` (such as the emoji
 *   font, which any text can fall back to), and declarations whose family no slide or theme names.
 *   The last group is a safety margin: this cannot tell who uses them. A slide with a specimen uses
 *   every declaration, because a specimen draws text in code that this cannot read. Names match as
 *   the resolver matches them (see [familyKey]).
 *
 * Text that names no family cannot reach a declaration by name, even one whose family is named like
 * a theme family. Such text keeps the theme's Compose `FontFamily` (see
 * `DefaultDeckFonts`). The only resolver calls on that path, `clampStyleWeights` and `applyAxes`,
 * go through `DeckFontResolver.findResolvedFamily`, which matches by `FontFamily` object identity
 * against families the resolver built itself. Every lookup by name (`resolveFamily`) gets its name
 * from a string in the slide or theme JSON, which these strings already cover.
 */
private class SlideReferences(private val document: DeckDocument, theme: DeckThemeSpec?) {
    private val shownSlides = ShownSlides(document)
    private val slideIds: Set<String> = document.slides.mapTo(HashSet()) { it.id }
    private val specimenRefs: Set<String> = document.slides.flatMapTo(HashSet()) { slide ->
        specimenRefsIn(shownSlides.statesOf(slide) ?: allNodes(slide.nodes))
    }
    private val themeStrings: Set<String> = theme?.let { stringsOf(json.encodeToJsonElement(DeckThemeSpec.serializer(), it)) }
        .orEmpty()
    private val namedFamilies: Set<String> = buildSet {
        addAll(themeStrings)
        document.slides.forEach { addAll(stringsOf(it)) }
    }

    /** The entries every slide uses. */
    val sharedUses: DeckEntries = DeckEntries(
        palettes = emptyMap(),
        loopPeriodsMs = document.loopPeriodsMs.filterKeys { !attributable(it) },
        loopConfigs = document.loopConfigs.filterKeys { !attributable(it) },
        fonts = withFallbacks(document.fonts.filter { it.role != null || !named(it.family, namedFamilies) || named(it.family, themeStrings) }),
        anyFontDeclared = document.fonts.isNotEmpty(),
    )

    fun lookOf(slide: SlideSpec, deckWide: DeckWideLook): SceneLook {
        val shown = shownSlides.of(slide)
        val ids = shown.mapTo(HashSet()) { it.id }
        val refs = shown.flatMapTo(HashSet()) { specimenRefsIn(shownSlides.statesOf(it) ?: allNodes(it.nodes)) }
        val prefixes = (ids + refs).map { "$it/" }
        fun usesLoop(key: String) = !attributable(key) || prefixes.any { key.startsWith(it) }
        val fonts = if (refs.isNotEmpty()) {
            document.fonts
        } else {
            val strings = shown.flatMapTo(HashSet()) { stringsOf(it) }
            withFallbacks(
                document.fonts.filter { it in sharedUses.fonts || named(it.family, strings) },
            )
        }
        val uses = DeckEntries(
            palettes = shown.mapNotNull { it.palette }.distinct().associateWith { document.palettes[it] },
            loopPeriodsMs = document.loopPeriodsMs.filterKeys(::usesLoop),
            loopConfigs = document.loopConfigs.filterKeys(::usesLoop),
            fonts = fonts,
            anyFontDeclared = document.fonts.isNotEmpty(),
        )
        val images = shown.flatMapTo(HashSet()) {
            imageSourcesIn(json.encodeToJsonElement(SlideSpec.serializer(), it))
        }
        return SceneLook(shown, deckWide, uses, images)
    }

    private fun attributable(loopKey: String): Boolean {
        val head = loopKey.substringBefore('/')
        return head in slideIds || specimenRefs.any { loopKey.startsWith("$it/") }
    }

    /** [fonts] plus the declarations their `fallback` chains reach, in declaration order. */
    private fun withFallbacks(fonts: List<DeckFontDeclaration>): List<DeckFontDeclaration> {
        val families = fonts.mapTo(HashSet()) { familyKey(it.family) }
        var grew = true
        while (grew) {
            grew = false
            for (decl in document.fonts) {
                if (familyKey(decl.family) in families) {
                    val fallback = decl.fallback?.let(::familyKey) ?: continue
                    if (families.add(fallback)) grew = true
                }
            }
        }
        return document.fonts.filter { familyKey(it.family) in families }
    }

    private fun stringsOf(slide: SlideSpec): Set<String> =
        stringsOf(json.encodeToJsonElement(SlideSpec.serializer(), slide))

    private companion object {
        val json = Json { encodeDefaults = false }

        fun specimenRefsIn(nodes: List<NodeSpec>): List<String> = nodes.mapNotNull { it.specimen?.ref }

        /**
         * Every string value in [element] as a [familyKey], and each part of it split at commas (a
         * family list).
         */
        fun stringsOf(element: JsonElement): Set<String> {
            val out = HashSet<String>()
            fun walk(e: JsonElement) {
                when (e) {
                    is JsonObject -> e.values.forEach(::walk)
                    is JsonArray -> e.forEach(::walk)
                    is JsonPrimitive -> if (e.isString) {
                        val value = e.content
                        out += familyKey(value)
                        if (',' in value) value.split(',').mapTo(out, ::familyKey)
                    }
                }
            }
            walk(element)
            return out
        }

        fun named(family: String, strings: Set<String>): Boolean = familyKey(family) in strings

        /**
         * A family name as the font resolver matches it by name: `DeckFontResolver.resolveFamily`
         * falls back to `MacOsSystemFontLookup.normalizeFamilyName`, which keeps only letters and
         * digits, in lower case. Matching the same way means a slide that spells a family loosely
         * ("warmup-test sans") still uses the declaration the renderer finds for it.
         */
        fun familyKey(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }
    }
}

/** [nodes] and all their descendants. */
internal fun allNodes(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + allNodes(it.children) }
