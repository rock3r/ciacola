package dev.sebastiano.ciacola.inspector.document

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.EditedBuildLinks
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.isLightThemePreset
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.resolveDeckCodeScheme
import dev.sebastiano.ciacola.inspector.design.parseHexColorOrNull
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorScheme
import dev.sebastiano.ciacola.theme.DeckCodePalette
import dev.sebastiano.ciacola.theme.DeckColors
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.math.roundToInt

/** Preset `sp` to document units: the stage renders the 1920x1080 document at this density. */
internal val SP_TO_DOCUMENT_UNITS = DocumentRenderConfig().baseDensity.toDouble()

/**
 * Standard semantic color keys editable in `DeckThemeSpec.colors`.
 */
val DOCUMENT_THEME_COLOR_KEYS: List<String> = listOf(
    "background",
    "surface",
    "elevatedSurface",
    "foreground",
    "muted",
    "subtle",
    "accent",
    "secondary",
    "positive",
    "warning",
    "danger",
    "border",
    "chipBackground",
    "onAccent",
)

/**
 * The slide palette spelling of a theme color key. A theme's `colors` may use either one, and the
 * stage's canvas and default ink read the palette spelling first.
 */
internal val THEME_COLOR_ALIASES: Map<String, String> = mapOf("background" to "canvas", "foreground" to "ink", "muted" to "mutedInk")

/**
 * Standard typography role names editable in `DeckThemeSpec.typography` and selectable via
 * `TextPayload.style`.
 */
val DOCUMENT_TYPOGRAPHY_ROLES: List<String> = listOf(
    "hero",
    "title",
    "heading",
    "subheading",
    "body",
    "bodyEmphasis",
    "callout",
    "eyebrow",
    "code",
    "codeEmphasis",
    "stamp",
    "cardTitle",
    "cardBody",
    "codeCompact",
    "caption",
)

@Immutable
data class ResolvedTypographyStyle(
    val font: String,
    val size: Double,
    val weight: Int,
    val italic: Boolean,
    val color: String?,
    val lineHeight: Double,
    val tracking: Double,
    val align: String,
)

/**
 * Snaps a stage coordinate or dimension to `0.5` stage units.
 */
fun snapHalfUnit(value: Double): Double = (value * 2.0).roundToInt() / 2.0

/**
 * Pure analytical helpers for resolving theme tokens, palettes, typography roles, node trees, and
 * inline edit ranges across Element Inspector, Theme Inspector, and DeckLint.
 */
object DocumentThemeResolver {

    fun resolveActiveThemeName(document: DeckDocument, requestedTheme: String? = null): String {
        if (requestedTheme != null && requestedTheme in document.themes) return requestedTheme
        val def = document.defaultTheme
        if (def != null && def in document.themes) return def
        return document.themes.keys.firstOrNull() ?: "stageDark"
    }

    fun resolveThemeSpec(document: DeckDocument, themeName: String? = null): DeckThemeSpec {
        val key = resolveActiveThemeName(document, themeName)
        return document.themes[key] ?: DeckThemeSpec(preset = if (key.contains("light", ignoreCase = true)) "keynoteLight" else "stageDark")
    }

    /**
     * [document] with the theme [themeName] written into `themes`, so an edit can change it. A deck
     * with no `themes` entry draws with an implicit theme; this makes that theme concrete, with the
     * same look, and makes it the default when the deck has none.
     */
    fun withConcreteTheme(document: DeckDocument, themeName: String): DeckDocument {
        if (themeName in document.themes) return document
        return document.copy(
            themes = LinkedHashMap(document.themes).apply { put(themeName, resolveThemeSpec(document, themeName)) },
            defaultTheme = document.defaultTheme ?: themeName,
        )
    }

    /**
     * The undo label [label] of an edit to the theme [themeName]. With more than one theme it starts with the
     * name, because Undo does not show a theme that is not on the stage. The end of a long label is cut.
     */
    fun themeEditLabel(document: DeckDocument, themeName: String, label: String): String =
        if ((document.themes.keys + themeName).size > 1) "“$themeName”: ${label.replaceFirstChar { it.lowercase() }}" else label

    fun baseColorsForPreset(preset: String): DeckColors =
        if (isLightThemePreset(preset)) DeckThemes.KeynoteLightColors else DeckThemes.StageDarkColors

    fun resolveCodeScheme(themeSpec: DeckThemeSpec): SyntaxColorScheme =
        resolveDeckCodeScheme(themeSpec, isLight = isLightThemePreset(themeSpec.preset))

    fun resolveThemeColorMap(themeSpec: DeckThemeSpec): Map<String, Color> {
        val base = baseColorsForPreset(themeSpec.preset)
        val codePalette = DeckCodePalette.fromScheme(resolveCodeScheme(themeSpec))
        val out = linkedMapOf(
            "background" to base.background,
            "surface" to base.surface,
            "elevatedSurface" to base.elevatedSurface,
            "foreground" to base.foreground,
            "muted" to base.muted,
            "subtle" to base.subtle,
            "accent" to base.accent,
            "secondary" to base.secondary,
            "positive" to base.positive,
            "warning" to base.warning,
            "danger" to base.danger,
            "border" to base.border,
            "chipBackground" to base.chipBackground,
            "onAccent" to base.onAccent,
            "motionPathPreview" to base.motionPathPreview,
            "codeBackground" to codePalette.background,
            "codeForeground" to codePalette.foreground,
            "code.background" to codePalette.background,
            "code.foreground" to codePalette.foreground,
            "code.keyword" to codePalette.keyword,
            "code.string" to codePalette.string,
            "code.comment" to codePalette.comment,
            "code.number" to codePalette.number,
            "code.type" to codePalette.type,
            "code.functionDeclaration" to codePalette.functionDeclaration,
            "code.functionCall" to codePalette.functionCall,
            "code.function" to codePalette.functionCall,
            "code.property" to codePalette.property,
            "code.annotation" to codePalette.annotation,
            "code.punctuation" to codePalette.punctuation,
            "code.invalid" to codePalette.invalid,
            "code.constant" to codePalette.constant,
            "code.attribute" to codePalette.attribute,
            "code.tag" to codePalette.tag,
            "code.operator" to codePalette.operator,
            "code.preprocessor" to codePalette.preprocessor,
        )
        // The renderer's own rules: every literal syntax it reads, and tokens that name other tokens.
        val resolve = ThemeColorTokens.resolver(themeSpec)
        for (token in out.keys + themeSpec.colors.keys) resolve(token)?.let { out[token] = it }
        return out
    }

    /**
     * Resolves a color string (a literal such as `#RRGGBB`, a slide palette token such as `canvas` /
     * `ink` / `mutedInk` / `accent` / `surface` / `border`, or a theme color token) to the color the
     * stage draws.
     */
    fun resolveColor(
        raw: String?,
        slidePalette: SlidePaletteSpec?,
        themeSpec: DeckThemeSpec,
    ): Color? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        parseHexColorOrNull(trimmed)?.let { return it }

        return ThemeColorTokens.resolver(themeSpec, slidePalette)(trimmed)
            ?: resolveThemeColorMap(themeSpec)[ThemeColorTokens.key(trimmed)]
    }

    fun resolveSlideCanvasColor(slide: SlideSpec, document: DeckDocument, themeSpec: DeckThemeSpec): Color {
        val palette = slide.palette?.let { document.palettes[it] }
        val fromPalette = palette?.canvas?.let { resolveColor("canvas", palette, themeSpec) }
        if (fromPalette != null) return fromPalette
        // jewel-exception: the default slide canvas of a deck theme, which is slide content
        return resolveThemeColorMap(themeSpec)["background"] ?: Color(0xFF0B0D12)
    }

    fun resolveDefaultInkColor(slide: SlideSpec, document: DeckDocument, themeSpec: DeckThemeSpec): Color {
        val palette = slide.palette?.let { document.palettes[it] }
        val fromPalette = palette?.ink?.let { resolveColor("ink", palette, themeSpec) }
        if (fromPalette != null) return fromPalette
        // jewel-exception: the default slide ink of a deck theme, which is slide content
        return resolveThemeColorMap(themeSpec)["foreground"] ?: Color(0xFFF4F1EA)
    }

    /**
     * The role whose font and variable axes [role] uses until it sets its own, or `null`. The stage
     * draws compact code this way. The size, weight, italic, line height and tracking of compact
     * code come from its own role only.
     */
    fun inheritedFontRole(role: String): String? = if (role == "codeCompact") "code" else null

    /** The variable axes that [role] draws with in [themeSpec]: its own, over those of its [inheritedFontRole]. */
    fun resolveTypographyAxes(role: String, themeSpec: DeckThemeSpec): Map<String, Double> {
        val own = themeSpec.typography.forStyle(role)
        val inherited = inheritedFontRole(role)?.let { themeSpec.typography.forStyle(it) }
        return FontAxes.merge(inherited?.axes.orEmpty(), own?.axes.orEmpty(), own?.weight)
    }

    /** The style of [role] in [themeSpec], with every size in document units. The font can come from its [inheritedFontRole]. */
    fun resolveTypographyRole(role: String, themeSpec: DeckThemeSpec): ResolvedTypographyStyle =
        resolveStyle(role, inheritedFontRole(role)?.let { themeSpec.typography.forStyle(it)?.font }, themeSpec)

    /**
     * The style that the stage draws a text with, from its `style` and before the values of the
     * text itself. Every size is in document units.
     *
     * A text without a style is not a `body` text: it has the preset's body style, and nothing that the
     * theme sets for `body`. A name that the preset does not know also gives the preset's body style, with
     * the values that the theme sets for that same name. A `codeCompact` text does not take the font of
     * `code`; only a compact code card does (see [inheritedFontRole]).
     */
    fun resolveTextStyle(style: String?, themeSpec: DeckThemeSpec): ResolvedTypographyStyle =
        resolveStyle(style, inheritedFont = null, themeSpec)

    private fun resolveStyle(name: String?, inheritedFont: String?, themeSpec: DeckThemeSpec): ResolvedTypographyStyle {
        val typography = DeckThemes.buildTypography()
        val preset = typography.roleStyle(name)
        val override: TextStyleOverride? = themeSpec.typography.forStyle(name)
        val defaultSize = preset.fontSize.value.toDouble().takeIf { it > 0.0 } ?: 30.0
        val defaultLineHeight = preset.lineHeight.value.toDouble().takeIf { it > 0.0 } ?: (defaultSize * 1.3)
        val defaultWeight = preset.fontWeight?.weight ?: 400
        val defaultTracking = if (preset.letterSpacing.isSp) preset.letterSpacing.value.toDouble() else 0.0
        val defaultFont = if (preset.fontFamily == typography.monoFontFamily) DefaultDeckFonts.MONO_NAME else DefaultDeckFonts.SANS_NAME

        return ResolvedTypographyStyle(
            font = override?.font ?: inheritedFont ?: defaultFont,
            size = override?.size ?: (defaultSize * SP_TO_DOCUMENT_UNITS),
            weight = override?.weight ?: defaultWeight,
            italic = override?.italic ?: false,
            color = override?.color,
            lineHeight = override?.lineHeight ?: (defaultLineHeight * SP_TO_DOCUMENT_UNITS),
            tracking = override?.tracking ?: (defaultTracking * SP_TO_DOCUMENT_UNITS),
            align = override?.align ?: "start",
        )
    }

    fun findNode(nodes: List<NodeSpec>, nodeId: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == nodeId) return n
            findNode(n.children, nodeId)?.let { return it }
        }
        return null
    }

    fun flattenNodes(nodes: List<NodeSpec>): List<NodeSpec> {
        val out = mutableListOf<NodeSpec>()
        fun visit(list: List<NodeSpec>) {
            for (n in list) {
                out += n
                if (n.children.isNotEmpty()) visit(n.children)
            }
        }
        visit(nodes)
        return out
    }

    fun updateSlide(
        document: DeckDocument,
        slideId: String,
        transform: (SlideSpec) -> SlideSpec,
    ): DeckDocument {
        val idx = document.slides.indexOfFirst { it.id == slideId }
        if (idx < 0) return document
        val next = document.slides.toMutableList()
        next[idx] = transform(next[idx])
        return document.copy(slides = next)
    }

    /**
     * [document] with the element [nodeId] of [slideId] edited by [transform], which writes values. It can add
     * a change to a build step or take an empty one away. The other elements still wait for the same builds,
     * and no hand-set start is left without its build: see [EditedBuildLinks].
     */
    fun updateNodeInSlide(
        document: DeckDocument,
        slideId: String,
        nodeId: String,
        transform: (NodeSpec) -> NodeSpec,
    ): DeckDocument {
        val edited = updateSlide(document, slideId) { slide ->
            slide.copy(nodes = slide.nodes.map { rewriteNode(it, nodeId, transform) })
        }
        return EditedBuildLinks.follow(document, edited, slideId, nodeId)
    }

    private fun rewriteNode(node: NodeSpec, targetId: String, transform: (NodeSpec) -> NodeSpec): NodeSpec {
        val updatedChildren = when {
            node.stack != null -> node.copy(stack = node.stack!!.copy(children = node.stack!!.children.map { rewriteNode(it, targetId, transform) }))
            node.row != null -> node.copy(row = node.row!!.copy(children = node.row!!.children.map { rewriteNode(it, targetId, transform) }))
            node.column != null -> node.copy(column = node.column!!.copy(children = node.column!!.children.map { rewriteNode(it, targetId, transform) }))
            node.loupe != null -> node.copy(loupe = node.loupe!!.copy(children = node.loupe!!.children.map { rewriteNode(it, targetId, transform) }))
            else -> node
        }
        return if (updatedChildren.id == targetId) transform(updatedChildren) else updatedChildren
    }

    /**
     * Computes a minimal single-range UTF-16 [TextRangeEdit] transforming [oldText] into [newText],
     * or `null` if the two strings are identical.
     */
    fun computeTextRangeEdit(oldText: String, newText: String): TextRangeEdit? {
        if (oldText == newText) return null
        val minLen = minOf(oldText.length, newText.length)
        var prefix = 0
        while (prefix < minLen && oldText[prefix] == newText[prefix]) {
            prefix++
        }
        var suffix = 0
        val maxSuffix = minLen - prefix
        while (suffix < maxSuffix && oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) {
            suffix++
        }
        val removedLength = oldText.length - prefix - suffix
        val insertedText = newText.substring(prefix, newText.length - suffix)
        return TextRangeEdit(
            start = prefix,
            removedLength = removedLength,
            insertedText = insertedText,
        )
    }
}
