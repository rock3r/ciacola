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
    ): Pair<DeckDocument, String> {
        val id = copied.slide.id
        val original = document.slides.firstOrNull { it.id == id }
        if (afterSlideId == id && original == copied.slide && document.hasLoopsOf(copied)) {
            return DeckSlideEdits.duplicateSlide(document, id, reservedIds)
        }
        val newId = if (keepId && original == null) id else DeckSlideEdits.nextCopyId(id, document.usedIds(reservedIds))
        val hubStays = document.slides.any { it.id == copied.slide.reprise && it.reprise == null }
        val slide = if (hubStays) copied.slide else detached(copied, specimens)
        return insert(document, slide.copy(id = newId), afterSlideId, copied) to newId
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
        val used = document.usedIds(reservedIds)
        val newId = copied.slide.id.takeIf { it !in used } ?: DeckSlideEdits.nextCopyId(copied.slide.id, used)
        val ready = document
            .withStyles(adapted.styles, themeName ?: document.defaultTheme ?: DEFAULT_THEME_NAME)
            .copy(palettes = document.palettes + adapted.palettes.filterKeys { it !in document.palettes })
        return insert(ready, adapted.slide.copy(id = newId), afterSlideId, copied) to newId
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
     * [slide], the [detached] slide of [copied], as [target] with the theme [targetThemeName] can draw it.
     *
     * A colour token or a text style that both decks have takes the look of [target]. A colour token that
     * only the source deck has becomes the colour that it had there. A custom text style that only the source
     * deck has comes along, and so does the slide palette.
     */
    fun adapt(copied: CopiedSlide, slide: SlideSpec, target: DeckDocument, targetThemeName: String?): AdaptedSlide {
        val sourceTheme = copied.document.shownTheme(copied.themeName)
        val targetTheme = target.shownTheme(targetThemeName)

        val sourcePalette = slide.palette?.let { copied.document.palettes[it] }
        val broughtPalette = sourcePalette?.takeIf { slide.palette !in target.palettes }?.let { palette ->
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
        val targetPalette = slide.palette?.let { target.palettes[it] } ?: broughtPalette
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
            palettes = if (slide.palette != null && broughtPalette != null) mapOf(slide.palette to broughtPalette) else emptyMap(),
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

    /** Puts [slide] after [afterSlideId], or at the end, with the loop settings that [copied] had in its deck. */
    private fun insert(document: DeckDocument, slide: SlideSpec, afterSlideId: String?, copied: CopiedSlide): DeckDocument {
        val anchor = document.slides.indexOfFirst { it.id == afterSlideId }
        val at = if (anchor < 0) document.slides.size else anchor + 1
        val pasted = document.copy(
            slides = document.slides.take(at) + slide + document.slides.drop(at),
            loopPeriodsMs = document.loopPeriodsMs + copied.document.loopPeriodsMs.copiedLoops(copied.slide.id, slide.id) { it },
            loopConfigs = document.loopConfigs + copied.document.loopConfigs.copiedLoops(copied.slide.id, slide.id) { it },
        )
        return SectionZoomOuts.follow(before = document, after = pasted)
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
