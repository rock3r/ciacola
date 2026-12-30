package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A slide that was copied from [document], as both were at that moment. [document] is needed at the paste: it holds the
 * loop settings of the slide, the hub of a return slide, and the theme [themeName] that the slide was drawn with.
 */
@Immutable
data class CopiedSlide(
    val slide: SlideSpec,
    val document: DeckDocument,
    val themeName: String? = null,
)

/**
 * A slide that is ready for another deck, with the declarations that it brings: custom text [styles] for
 * the themes, and the slide palette. Both are empty when that deck has what the slide needs.
 */
@Immutable
data class AdaptedSlide(
    val slide: SlideSpec,
    val styles: Map<String, TextStyleOverride> = emptyMap(),
    val palettes: Map<String, SlidePaletteSpec> = emptyMap(),
)

/** The pure edits behind Paste Slide. The file work, for images and fonts, is up to the caller. */
object DeckSlidePaste {

    /**
     * Pastes [copied] in the deck that it came from, after [afterSlideId] or at the end, and returns
     * `(document, newSlideId)`.
     *
     * Right after its own unchanged original, the slide is a duplicate (see [DeckSlideEdits.duplicateSlide]).
     * With [keepId], for a slide that was cut, it takes its old id back when no slide has that id. A return slide
     * whose hub is gone becomes an ordinary slide.
     */
    fun pasteInSameDeck(
        document: DeckDocument,
        copied: CopiedSlide,
        afterSlideId: String?,
        reservedIds: Set<String> = emptySet(),
        keepId: Boolean = false,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): Pair<DeckDocument, String> =
        pasteInSameDeck(document, listOf(copied), afterSlideId, reservedIds, keepId, specimens).let { (pasted, ids) -> pasted to ids.single() }

    /**
     * Pastes the slides [copied] together from this deck, in their order, after [afterSlideId] or at the end, and
     * returns `(document, newSlideIds)`. Slides that refer to each other refer to the pasted ones, so a pasted
     * return slide shows the pasted hub. For the rest, each slide is as one that is pasted alone, but only a slide that
     * really is alone can be a duplicate.
     */
    fun pasteInSameDeck(
        document: DeckDocument,
        copied: List<CopiedSlide>,
        afterSlideId: String?,
        reservedIds: Set<String> = emptySet(),
        keepIds: Boolean = false,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): Pair<DeckDocument, List<String>> {
        copied.singleOrNull()?.let { only ->
            val id = only.slide.id
            if (afterSlideId == id && document.slides.firstOrNull { it.id == id } == only.slide && document.hasLoopsOf(only)) {
                return DeckSlideEdits.duplicateSlide(document, id, reservedIds).let { (pasted, newId) -> pasted to listOf(newId) }
            }
        }
        val present = document.slides.mapTo(HashSet()) { it.id }
        val newIds = newIds(copied, document.usedIds(reservedIds)) { keepIds && it !in present }
        val slides = copied.zip(detached(copied, specimens)) { one, alone ->
            val hubStays = document.slides.any { it.id == one.slide.reprise && it.reprise == null }
            if (hubStays) one.slide else alone
        }
        return insert(document, slides, copied, newIds, afterSlideId) to copied.map { newIds.getValue(it.slide.id) }
    }

    /**
     * Pastes [adapted], made from [copied] by [adapt], in another deck, after [afterSlideId] or at the end.
     * Returns `(document, newSlideId)`. The slide keeps its id when that is free. [themeName] is the theme
     * that the deck shows. It names the first theme of a deck that has none, when the slide brings a style.
     */
    fun pasteInOtherDeck(
        document: DeckDocument,
        copied: CopiedSlide,
        adapted: AdaptedSlide,
        afterSlideId: String?,
        reservedIds: Set<String> = emptySet(),
        themeName: String? = null,
    ): Pair<DeckDocument, String> {
        return pasteInOtherDeck(document, listOf(copied), listOf(adapted), afterSlideId, reservedIds, themeName).let { (pasted, ids) -> pasted to ids.single() }
    }

    /**
     * Pastes the slides [copied] together from another deck, in their order. [adapted] has what [adapt] made of each
     * one. A style or a palette that several of them bring comes once. Returns `(document, newSlideIds)`.
     */
    fun pasteInOtherDeck(
        document: DeckDocument,
        copied: List<CopiedSlide>,
        adapted: List<AdaptedSlide>,
        afterSlideId: String?,
        reservedIds: Set<String> = emptySet(),
        themeName: String? = null,
    ): Pair<DeckDocument, List<String>> {
        require(copied.size == adapted.size) { "Every copied slide needs its adapted one." }
        val used = document.usedIds(reservedIds)
        val newIds = newIds(copied, used) { it !in used }
        val styles = adapted.fold(emptyMap<String, TextStyleOverride>()) { all, one -> all + one.styles }
        val palettes = adapted.fold(emptyMap<String, SlidePaletteSpec>()) { all, one -> all + one.palettes }
        val ready = document
            .withStyles(styles, themeName ?: document.defaultTheme ?: DEFAULT_THEME_NAME)
            .copy(palettes = document.palettes + palettes.filterKeys { it !in document.palettes })
        return insert(ready, adapted.map { it.slide }, copied, newIds, afterSlideId) to copied.map { newIds.getValue(it.slide.id) }
    }

    /**
     * [copied] as an ordinary slide that needs no other slide: a return slide keeps the content of its hub
     * (see [DeckSlideEdits.materializeReprise]).
     */
    fun detached(copied: CopiedSlide, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty): SlideSpec {
        if (copied.slide.reprise == null) return copied.slide
        val slide = DeckSlideEdits.materializeReprise(copied.slide, copied.document.slides.associateBy { it.id }, specimens)
        // Without a hub in its own deck either, it shows only what it holds itself.
        return if (slide.reprise == null) slide else slide.copy(reprise = null, overrides = emptyMap())
    }

    /**
     * The slides [copied] together, each as one that needs no slide outside of them: a return slide whose hub was
     * copied too stays a return slide.
     */
    fun detached(copied: List<CopiedSlide>, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty): List<SlideSpec> {
        val hubs = copied.filter { it.slide.reprise == null }.mapTo(HashSet()) { it.slide.id }
        return copied.map { if (it.slide.reprise in hubs) it.slide else detached(it, specimens) }
    }

    /**
     * [slide], the [detached] slide of [copied], as [target] with the theme [targetThemeName] can draw it.
     *
     * A colour token or a text style that both decks have takes the look of [target]. A colour token that
     * only the source deck has becomes the colour that it had there. A custom text style that only the source
     * deck has comes along, and so does the slide palette.
     */
    fun adapt(copied: CopiedSlide, slide: SlideSpec, target: DeckDocument, targetThemeName: String?): AdaptedSlide {
        val sourceTheme = copied.document.shownTheme(copied.themeName)
        val targetTheme = target.shownTheme(targetThemeName)

        // A return slide without a palette is drawn with the one of its hub.
        val paletteName = slide.palette ?: slide.reprise?.let { hub -> copied.document.slides.firstOrNull { it.id == hub }?.palette }
        val sourcePalette = paletteName?.let { copied.document.palettes[it] }
        val broughtPalette = sourcePalette?.takeIf { paletteName !in target.palettes }?.let { palette ->
            val literal = literals(ThemeColorTokens.resolver(sourceTheme, palette), ThemeColorTokens.resolver(targetTheme))
            palette.copy(
                canvas = palette.canvas?.let(literal),
                ink = palette.ink?.let(literal),
                mutedInk = palette.mutedInk?.let(literal),
                accent = palette.accent?.let(literal),
                surface = palette.surface?.let(literal),
                border = palette.border?.let(literal),
            )
        }
        val targetPalette = paletteName?.let { target.palettes[it] } ?: broughtPalette
        val literal = literals(
            ThemeColorTokens.resolver(sourceTheme, sourcePalette),
            ThemeColorTokens.resolver(targetTheme, targetPalette),
        )
        val styleLiteral = literals(ThemeColorTokens.resolver(sourceTheme), ThemeColorTokens.resolver(targetTheme))
        val styles = textStyles(slide)
            .filter { !isBuiltInTextStyle(it) && it !in targetTheme.typography }
            .mapNotNull { name -> sourceTheme.typography[name]?.let { name to it.copy(color = it.color?.let(styleLiteral)) } }
            .toMap()
        return AdaptedSlide(
            slide = slide.rewritten { it.recoloured(isColour = false, literal) },
            styles = styles,
            palettes = if (paletteName != null && broughtPalette != null) mapOf(paletteName to broughtPalette) else emptyMap(),
        )
    }

    /**
     * [slide] with each image `src` replaced by `renamed[src]`, in its background, its elements, their
     * fills and what `change` builds set. The settings of a specimen or an effect can be named `src` too. They stay.
     */
    fun withImageSources(slide: SlideSpec, renamed: Map<String, String>): SlideSpec =
        if (renamed.none { (from, to) -> from != to }) slide else slide.rewritten { it.withImageSources(renamed) }

    /** How many zooms of [slide], set by itself or by a `change` build, show a slide that [document] does not have. */
    fun zoomsWithoutSlide(document: DeckDocument, slide: SlideSpec): Int {
        val ids = document.slides.mapTo(HashSet()) { it.id }
        var count = 0
        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> element.forEach { (key, value) ->
                    if (key in OPAQUE_KEYS) return@forEach
                    val target = if (key == "zoom") (value as? JsonObject)?.get("target").stringOrNull() else null
                    if (target != null && target !in ids) count++
                    visit(value)
                }
                is JsonArray -> element.forEach(::visit)
                is JsonPrimitive -> Unit
            }
        }
        visit(JsonMergePatch.strictJson.encodeToJsonElement(SlideSpec.serializer(), slide))
        return count
    }

    /** The new id for each slide of [copied], by its old one: that one again where [keeps] says so, and a free one otherwise. */
    private fun newIds(copied: List<CopiedSlide>, used: Set<String>, keeps: (String) -> Boolean): Map<String, String> {
        val (kept, others) = copied.map { it.slide.id }.partition(keeps)
        val newIds = kept.associateWithTo(LinkedHashMap()) { it }
        // The kept ids come first, so a new one cannot take the id that another slide of the set keeps.
        val taken = HashSet(used + kept)
        for (id in others) newIds[id] = DeckSlideEdits.nextCopyId(id, taken).also { taken += it }
        return newIds
    }

    /**
     * Puts [slides] after [afterSlideId], or at the end, under their [newIds] and with the loop settings that
     * [copied] had in its deck. What they say about each other uses the new ids too.
     */
    private fun insert(
        document: DeckDocument,
        slides: List<SlideSpec>,
        copied: List<CopiedSlide>,
        newIds: Map<String, String>,
        afterSlideId: String?,
    ): DeckDocument {
        val anchor = document.slides.indexOfFirst { it.id == afterSlideId }
        val at = if (anchor < 0) document.slides.size else anchor + 1
        val renamed = newIds.filter { (old, new) -> old != new }
        val ready = slides.map { slide ->
            val linked = if (slides.size > 1 && renamed.isNotEmpty()) slide.rewritten { it.withZoomTargets(renamed) } else slide
            linked.copy(id = newIds.getValue(slide.id), reprise = slide.reprise?.let { newIds[it] ?: it })
        }
        val pasted = copied.fold(document.copy(slides = document.slides.take(at) + ready + document.slides.drop(at))) { deck, one ->
            val newId = newIds.getValue(one.slide.id)
            deck.copy(
                loopPeriodsMs = deck.loopPeriodsMs + one.document.loopPeriodsMs.copiedLoops(one.slide.id, newId) { it },
                loopConfigs = deck.loopConfigs + one.document.loopConfigs.copiedLoops(one.slide.id, newId) { it },
            )
        }
        return SectionZoomOuts.follow(before = document, after = pasted)
    }

    /** This JSON with the zooms on the slides that [renamed] names on their new ids, also those that `change` builds set. */
    private fun JsonElement.withZoomTargets(renamed: Map<String, String>): JsonElement = when (this) {
        is JsonObject -> JsonObject(
            mapValues { (key, value) ->
                val changed = if (key in OPAQUE_KEYS) value else value.withZoomTargets(renamed)
                val target = if (key == "zoom") (changed as? JsonObject)?.get("target").stringOrNull()?.let(renamed::get) else null
                if (target == null) changed else JsonObject((changed as JsonObject) + ("target" to JsonPrimitive(target)))
            },
        )
        is JsonArray -> JsonArray(map { it.withZoomTargets(renamed) })
        is JsonPrimitive -> this
    }

    private fun DeckDocument.usedIds(reservedIds: Set<String>): Set<String> = slides.mapTo(HashSet(reservedIds)) { it.id }

    private fun DeckDocument.hasLoopsOf(copied: CopiedSlide): Boolean {
        val id = copied.slide.id
        return loopPeriodsMs.copiedLoops(id, id) { it } == copied.document.loopPeriodsMs.copiedLoops(id, id) { it } &&
            loopConfigs.copiedLoops(id, id) { it } == copied.document.loopConfigs.copiedLoops(id, id) { it }
    }

    /** The theme that the renderer draws with for [name]. A deck without themes draws with the default one. */
    private fun DeckDocument.shownTheme(name: String?): DeckThemeSpec =
        (name ?: defaultTheme)?.let { themes[it] } ?: themes.values.firstOrNull() ?: DeckThemeSpec()

    /** Adds [styles] to each theme that lacks them. A deck without themes gets the one it draws with, named [themeName]. */
    private fun DeckDocument.withStyles(styles: Map<String, TextStyleOverride>, themeName: String): DeckDocument {
        if (styles.isEmpty()) return this
        val named = if (themes.isEmpty()) {
            copy(themes = mapOf(themeName to DeckThemeSpec()), defaultTheme = defaultTheme ?: themeName)
        } else {
            this
        }
        return named.copy(
            themes = named.themes.mapValues { (_, theme) ->
                theme.copy(typography = theme.typography + styles.filterKeys { it !in theme.typography })
            },
        )
    }

    /** Turns a token that only [source] knows into the colour it has there. Every other text stays as it is. */
    private fun literals(
        source: (String) -> Color?,
        target: (String) -> Color?,
    ): (String) -> String = { raw -> if (target(raw) != null) raw else source(raw)?.let(ColorListArg::toHex) ?: raw }

    /** The names of the text styles that [slide] uses, also those that `change` builds set. */
    private fun textStyles(slide: SlideSpec): Set<String> = buildSet {
        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> element.forEach { (key, value) ->
                    if (key in OPAQUE_KEYS) return@forEach
                    if (key == "text") (value as? JsonObject)?.get("style").stringOrNull()?.let(::add)
                    visit(value)
                }
                is JsonArray -> element.forEach(::visit)
                is JsonPrimitive -> Unit
            }
        }
        visit(JsonMergePatch.strictJson.encodeToJsonElement(SlideSpec.serializer(), slide))
    }

    private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /**
     * This slide with its JSON changed by [transform]. `change` patches are plain JSON, so the JSON
     * covers them and the typed settings in the same way.
     */
    private fun SlideSpec.rewritten(transform: (JsonElement) -> JsonElement): SlideSpec {
        val json = JsonMergePatch.strictJson.encodeToJsonElement(SlideSpec.serializer(), this)
        val changed = transform(json)
        return if (changed == json) this else JsonMergePatch.strictJson.decodeFromJsonElement(SlideSpec.serializer(), changed)
    }

    /** This JSON with each colour passed through [literal]. [isColour] says whether a text right here is a colour. */
    private fun JsonElement.recoloured(isColour: Boolean, literal: (String) -> String): JsonElement = when (this) {
        is JsonObject -> JsonObject(
            mapValues { (key, value) ->
                value.recoloured(isColour = isColourKey(key) || (isColour && key in RAMP_KEYS), literal)
            },
        )
        is JsonArray -> JsonArray(map { it.recoloured(isColour, literal) })
        is JsonPrimitive -> if (isColour && isString) JsonPrimitive(recolouredText(content, literal)) else this
    }

    /** [text] is one colour, or the comma-separated list of an effect's `colors` setting. */
    private fun recolouredText(text: String, literal: (String) -> String): String {
        if (',' !in text || '(' in text) return literal(text)
        val entries = text.split(',')
        val changed = entries.map { literal(it.trim()) }
        return if (changed == entries.map { it.trim() }) text else changed.joinToString(", ")
    }

    private fun isColourKey(key: String): Boolean =
        key in COLOUR_KEYS || key.endsWith("color", ignoreCase = true) || key.endsWith("colors", ignoreCase = true)

    private fun JsonElement.withImageSources(renamed: Map<String, String>): JsonElement = when (this) {
        is JsonObject -> JsonObject(
            mapValues { (key, value) ->
                val changed = if (key in OPAQUE_KEYS) value else value.withImageSources(renamed)
                val src = if (key == "image") (changed as? JsonObject)?.get("src").stringOrNull()?.let(renamed::get) else null
                if (src == null) changed else JsonObject((changed as JsonObject) + ("src" to JsonPrimitive(src)))
            },
        )
        is JsonArray -> JsonArray(map { it.withImageSources(renamed) })
        is JsonPrimitive -> this
    }

    /** The settings of specimens and effects. Their names mean what the specimen or the effect says. */
    private val OPAQUE_KEYS = setOf("specimen", "args")

    /** A colour that is not named `…color`. */
    private val COLOUR_KEYS = setOf("tint", "background", "fill", "lensFill", "headerFill", "bandFill")

    /** The two ends of a repeater's colours. */
    private val RAMP_KEYS = setOf("from", "to")

    private const val DEFAULT_THEME_NAME = "default"
}
