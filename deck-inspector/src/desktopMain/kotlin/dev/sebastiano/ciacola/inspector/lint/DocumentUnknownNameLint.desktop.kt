package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.ColorListArg
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.isLightThemePreset
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** A colour that is neither a literal nor a colour of the theme. */
internal const val UNKNOWN_COLOR: String = "UNKNOWN_COLOR"

/** A text `style` that is neither a built-in role nor a role of the theme. */
internal const val UNKNOWN_TEXT_STYLE: String = "UNKNOWN_TEXT_STYLE"

/** A code `language` that the highlighter does not have. */
internal const val UNKNOWN_CODE_LANGUAGE: String = "UNKNOWN_CODE_LANGUAGE"

/** A theme `preset` that is neither a dark nor a light one. */
internal const val UNKNOWN_THEME_PRESET: String = "UNKNOWN_THEME_PRESET"

/**
 * A warning for each name in [document] that the renderer does not know. The deck loads and draws, but
 * not as written: a shape with an unknown `fill` is invisible, an unknown text `style` draws as body text,
 * an unknown `language` is coloured as Kotlin and an unknown theme `preset` is dark.
 *
 * Elements are checked as written and after each `change` build. Names in the parameters of a specimen
 * are left out, because only the specimen knows what they mean.
 */
internal fun unknownNameIssues(document: DeckDocument, effects: BuildEffectRegistry): List<DocumentIssue> =
    UnknownNameLint(document, effects).run()

private class UnknownNameLint(private val document: DeckDocument, private val effects: BuildEffectRegistry) {

    /** What an unknown name is reported for: the start of the address, and the element with its Build Step. */
    private class Place(val address: String, val nodeId: String? = null, val beat: Int? = null)

    // A deck without themes draws with the default dark one.
    private val themes: Map<String, DeckThemeSpec> = document.themes.ifEmpty { mapOf("" to DeckThemeSpec()) }
    private val colorsOf = themes.mapValues { (_, theme) -> ThemeColorTokens.resolver(theme) }
    private val typography = DeckThemes.buildTypography()

    /** By address and value, so a value that stays through several builds is reported once. */
    private val issues = LinkedHashMap<Pair<String, String>, DocumentIssue>()

    fun run(): List<DocumentIssue> {
        for ((name, theme) in document.themes) checkTheme(name, theme)
        for ((name, palette) in document.palettes) {
            val place = Place("<root>/palettes/$name")
            color(place, "canvas", palette.canvas)
            color(place, "ink", palette.ink)
            color(place, "mutedInk", palette.mutedInk)
            color(place, "accent", palette.accent)
            color(place, "surface", palette.surface)
            color(place, "border", palette.border)
        }
        for (slide in document.slides) {
            val place = Place(slide.id)
            fill(place, "background", slide.background)
            transition(place, "transition", slide.transition)
            for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) checkNode(slide.id, node)
        }
        return issues.values.toList()
    }

    private fun checkTheme(name: String, theme: DeckThemeSpec) {
        val place = Place("<root>/themes/$name")
        if (!isLightThemePreset(theme.preset) && theme.preset.lowercase() !in DARK_PRESETS) {
            report(
                UNKNOWN_THEME_PRESET,
                place,
                "preset",
                theme.preset,
                "'${theme.preset}' is not a theme preset, so Studio draws the theme dark. " + if (document.themes.size == 1) {
                    "Choose Dark or Light next to Base in Deck Theme."
                } else {
                    // Deck Theme shows Base only for some decks with several themes.
                    "In the deck file, set preset to \"stageDark\" or \"keynoteLight\"."
                },
            )
        }
        val own = mapOf(name to colorsOf.getValue(name))
        for ((token, value) in theme.colors) color(place, "colors/$token", value, own)
        for ((role, style) in theme.typography) color(place, "typography/$role/color", style.color, own)
        transition(place, "motion/transition", theme.motion?.transition, own)
    }

    private fun checkNode(slideId: String, node: NodeSpec) {
        val address = "$slideId/${node.id}"
        checkContent(Place(address, node.id), node)
        for ((index, build) in node.builds.withIndex()) {
            val place = Place(address, node.id, build.beat)
            when (build) {
                is Build.Enter -> effectColors(place, index, build.effect, build.args)
                is Build.Exit -> effectColors(place, index, build.effect, build.args)
                is Build.Emphasis -> effectColors(place, index, build.effect, build.args)
                // A patch that does not decode is reported by the checks of the builds.
                is Build.Change ->
                    runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull()?.let { checkContent(place, it) }
                is Build.Playback, is Build.Sim -> Unit
            }
        }
    }

    /** The names [node] itself uses. Its children are checked on their own. */
    private fun checkContent(place: Place, node: NodeSpec) {
        node.text?.let { text(place, it) }
        node.code?.let { code ->
            val language = code.language
            if (!language.isNullOrBlank() && SyntaxLanguage.fromNameOrAlias(language) == null) {
                report(
                    UNKNOWN_CODE_LANGUAGE,
                    place,
                    "code/language",
                    language,
                    "'$language' is not a language that the code can be highlighted in, so it is highlighted as Kotlin.",
                )
            }
            surface(place, "code/surface", code.surface)
        }
        node.shape?.let {
            fill(place, "shape/fill", it.fill)
            stroke(place, "shape/stroke", it.stroke)
        }
        color(place, "image/tint", node.image?.tint)
        stroke(place, "connector/stroke", node.connector?.stroke)
        surface(place, "stack/surface", node.stack?.surface)
        surface(place, "row/surface", node.row?.surface)
        surface(place, "column/surface", node.column?.surface)
        fill(place, "loupe/lensFill", node.loupe?.lensFill)
        node.particles?.let { particles(place, it) }
        stroke(place, "zoom/border", node.zoom?.border)
        node.chart?.colors?.forEachIndexed { index, value -> color(place, "chart/colors/$index", value) }
        color(place, "mark/color", node.mark?.color)
        node.table?.let {
            token(place, "table/textColor", it.textColor)
            token(place, "table/headerFill", it.headerFill)
            token(place, "table/bandFill", it.bandFill)
            token(place, "table/lineColor", it.lineColor)
        }
        node.repeat?.colors?.let {
            token(place, "repeat/colors/from", it.from)
            token(place, "repeat/colors/to", it.to)
        }
    }

    private fun text(place: Place, text: TextPayload) {
        val style = text.style
        if (style != null) {
            val isBuiltIn = style.equals("body", ignoreCase = true) || typography.roleStyle(style) !== typography.body
            val unknownIn = if (isBuiltIn) emptySet() else themes.filterValues { style !in it.typography }.keys
            if (unknownIn.isNotEmpty()) {
                report(
                    UNKNOWN_TEXT_STYLE,
                    place,
                    "text/style",
                    style,
                    "'$style' is not a text style${inThemes(unknownIn)}, so the text is drawn as body text.",
                )
            }
        }
        color(place, "text/color", text.color)
        surface(place, "text/surface", text.surface)
        (text.value as? RichTextValue.Runs)?.runs?.forEachIndexed { index, run ->
            color(place, "text/value/$index/color", run.color)
            color(place, "text/value/$index/background", run.background)
        }
    }

    private fun particles(place: Place, particles: ParticlesPayload) {
        fun check(field: String, value: String?) = color(place, "particles/$field", value)
        for (emitter in particles.emitters) {
            emitter.colors.forEachIndexed { index, value -> check("emitters/${emitter.id}/colors/$index", value) }
        }
        particles.look.color?.forEachIndexed { index, stop -> check("look/color/$index", stop.color) }
        for (body in particles.physics?.bodies.orEmpty()) {
            val field = "physics/bodies/${body.id}"
            check("$field/fill", body.fill)
            val collision = body.onCollision ?: continue
            check("$field/onCollision/color", collision.color)
            collision.colors?.forEachIndexed { index, value -> check("$field/onCollision/colors/$index", value) }
            check("$field/onCollision/thenColor", collision.thenColor)
        }
    }

    private fun effectColors(place: Place, index: Int, effect: String, args: Map<String, JsonElement>) {
        for (spec in effects.find(effect)?.args.orEmpty()) {
            val value = (args[spec.name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val field = "builds/$index/args/${spec.name}"
            if (spec is ParamSpec.ColorParam) {
                token(place, field, value)
            } else if (effect == TextGlyphPresetDeclarations.AURORA_FILL && spec.name == TextGlyphPresetDeclarations.AURORA_COLORS) {
                for (entry in ColorListArg.parse(value)) if (entry is ColorListArg.Entry.Token) color(place, field, entry.token)
            }
        }
    }

    /** Only a fade through a colour draws the colour of a transition. */
    private fun transition(place: Place, field: String, transition: TransitionSpec?, resolvers: Map<String, (String) -> Any?> = colorsOf) {
        if (transition?.type == TransitionType.FadeThroughColor) color(place, "$field/color", transition.color, resolvers)
    }

    private fun surface(place: Place, field: String, surface: SurfaceSpec?) {
        fill(place, "$field/fill", surface?.fill)
        stroke(place, "$field/stroke", surface?.stroke)
    }

    private fun stroke(place: Place, field: String, stroke: StrokeSpec?) = color(place, "$field/color", stroke?.color)

    private fun fill(place: Place, field: String, fill: Fill?) {
        when (fill) {
            is Fill.Solid -> color(place, field, fill.color)
            is Fill.Gradient -> fill.gradient.stops.forEachIndexed { index, stop -> color(place, "$field/gradient/stops/$index", stop.color) }
            is Fill.Image -> color(place, "$field/image/tint", fill.image.tint)
            null -> Unit
        }
    }

    /** A colour whose own check already reports a value that cannot be a name (`TABLE_BAD_COLOR`, for example). */
    private fun token(place: Place, field: String, value: String?) {
        if (value != null && TOKEN.matches(value.trim())) color(place, field, value)
    }

    /** A blank value names nothing, so it is no unknown name. */
    private fun color(place: Place, field: String, value: String?, resolvers: Map<String, (String) -> Any?> = colorsOf) {
        if (value.isNullOrBlank()) return
        val unknownIn = resolvers.filterValues { it(value) == null }.keys
        if (unknownIn.isEmpty()) return
        report(
            UNKNOWN_COLOR,
            place,
            field,
            value,
            "'$value' is not a color${inThemes(unknownIn)}, so it is not drawn or a default color replaces it. " +
                "Use #RRGGBB, #AARRGGBB or a theme color such as accent or foreground.",
        )
    }

    /** Names the themes that miss something, when the deck has others that do not. */
    private fun inThemes(names: Set<String>): String =
        if (names.size == themes.size) "" else " in the theme ${names.joinToString(" and ") { "“$it”" }}"

    private fun report(code: String, place: Place, field: String, value: String, message: String) {
        val address = "${place.address}/$field"
        issues.getOrPut(address to value) {
            DocumentIssue(IssueSeverity.LintWarning, code, address, message, nodeId = place.nodeId, beat = place.beat)
        }
    }

    private companion object {
        /** In lower case. Every other name that is not a light preset is drawn dark as well, but only as a fallback. */
        val DARK_PRESETS = setOf("stagedark", "dark")

        val TOKEN = Regex("^@?[A-Za-z][A-Za-z0-9._-]*$")
    }
}
