package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DefaultDeckFonts
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import kotlin.math.roundToInt

/** The variable axes of the fonts of a deck: of the [declarations] and, for the fonts that are loaded, of the [catalog]. */
data class DeckFontAxes(val declarations: List<DeckFontDeclaration>, val catalog: FontAxisCatalog = FontAxisCatalog.Empty) {

    /**
     * [FontChange.axisTags] of [family]. A default font that the deck does not declare has none: the edit that
     * writes its name declares its static faces.
     */
    fun tags(family: String?, italic: Boolean): Set<String>? =
        FontChange.axisTags(family, italic, declarations, catalog) ?: emptySet<String>().takeIf { isUndeclaredDefault(family) }

    private fun isUndeclaredDefault(family: String?): Boolean =
        family != null && (family == DefaultDeckFonts.SANS_NAME || family == DefaultDeckFonts.MONO_NAME) &&
            declarations.none { DeckFontFamilyChoices.sameFamily(it.family, family) }
}

/**
 * What a change of font does to the weight and the variable axes that were set for the old font.
 *
 * A `wght` axis wins over a `weight`, but only in a font that has the axis. So a `wght` that stays
 * behind in a font without it does nothing at first, and then wins over a newer weight when the
 * author picks a variable font again. Every edit that sets the font of a theme role goes through
 * [setRoleFont].
 */
object FontChange {
    /** A weight and the axes next to it, as a theme role or a text stores them. */
    data class WeightAndAxes(val weight: Int?, val axes: Map<String, Double>)

    /**
     * The axis tags of [family]'s face for [italic], or `null` when they are not known. [catalog] knows
     * the fonts that are loaded. For a family that is not, such as one that the same edit adds, the
     * [declarations] tell. They need no font file: Google Fonts and the built-in fonts list the axes of
     * a variable font in the name of its file.
     *
     * Without a [family], the text draws in the theme's default font, which takes no axes: empty.
     */
    fun axisTags(
        family: String?,
        italic: Boolean,
        declarations: List<DeckFontDeclaration>,
        catalog: FontAxisCatalog = FontAxisCatalog.Empty,
    ): Set<String>? {
        if (family == null) return emptySet()
        catalog.knownAxesFor(family, italic)?.let { axes -> return axes.mapTo(LinkedHashSet()) { it.tag } }
        val faces = declarations.filter { DeckFontFamilyChoices.sameFamily(it.family, family) }
        val face = faces.firstOrNull { it.italic == italic } ?: faces.firstOrNull() ?: return null
        return declaredTags(face)
    }

    /**
     * [weight] and [axes] after the font changes from one with the axes [from] to one with the axes
     * [to]; `null` stands for a font whose axes are not known.
     *
     * - An axis that the new font does not have goes away. A `wght` becomes the weight, so the text
     *   keeps its weight as far as the new font can draw it.
     * - An axis that the new font has too stays.
     * - A `wght` that the old font did not have was not drawn, so it never replaces a [weight].
     * - Nothing changes when the axes of the new font are not known.
     */
    fun carry(weight: Int?, axes: Map<String, Double>, from: Set<String>?, to: Set<String>?): WeightAndAxes {
        if (to == null || axes.isEmpty()) return WeightAndAxes(weight, axes)
        val wght = axes[FontAxes.WEIGHT]?.takeIf { it.isFinite() }
        val wasDrawn = from == null || FontAxes.WEIGHT in from
        val keepsWght = wasDrawn || weight == null
        return WeightAndAxes(
            weight = if (wght != null && wasDrawn && FontAxes.WEIGHT !in to) wght.roundToInt().coerceIn(1, 1000) else weight,
            axes = axes.filterKeys { tag -> tag in to && (tag != FontAxes.WEIGHT || keepsWght) },
        )
    }

    /**
     * The own weight and axes of [text] after its font changes to [family], or to the font of its style with
     * `null`: its own ones as [carry] says, next to the `wght` of its [role].
     *
     * - When that `wght` gave the text its weight and the new font has no such axis, the text would drop to
     *   the role's `weight`. It gets the value as its own weight, unless the role's `weight` is the same.
     * - Back in the font of the style, an own weight that equals that `wght` goes away. The text shows the
     *   same weight, and it follows the style again.
     */
    fun carryText(text: TextPayload, family: String?, role: TextRoleBase, from: Set<String>?, to: Set<String>?): WeightAndAxes {
        val own = carry(text.weight, text.axes, from, to)
        val roleWeight = role.axisWeight?.takeIf { it.isFinite() }?.roundToInt()?.coerceIn(1, 1000)
        if (to == null || roleWeight == null || roleWeight == role.weight || FontAxes.WEIGHT in own.axes) return own
        val wasDrawn = from == null || FontAxes.WEIGHT in from
        return when {
            own.weight == null && wasDrawn && FontAxes.WEIGHT !in to -> own.copy(weight = roleWeight)
            own.weight == roleWeight && family == null && FontAxes.WEIGHT in to -> own.copy(weight = null)
            else -> own
        }
    }

    /**
     * [typography] with the font of [role] set to [family], or cleared with `null`, and its weight and
     * axes changed as [carry] says. When [role] is `code`, the axes of `codeCompact` change too if it
     * uses the font of `code`. [declarations] are the fonts of the deck after the edit.
     */
    fun setRoleFont(
        typography: Map<String, TextStyleOverride>,
        role: String,
        family: String?,
        declarations: List<DeckFontDeclaration>,
        catalog: FontAxisCatalog = FontAxisCatalog.Empty,
    ): Map<String, TextStyleOverride> {
        val next = LinkedHashMap(typography)
        next[typography.styleKey(role)] = (typography.forStyle(role) ?: TextStyleOverride()).copy(font = family)
        val compactFollows = role == CODE && typography.forStyle(CODE_COMPACT)?.let { it.font == null } == true
        for (name in if (compactFollows) listOf(role, CODE_COMPACT) else listOf(role)) {
            val key = next.styleKey(name)
            val style = next.getValue(key)
            fun tags(styles: Map<String, TextStyleOverride>) =
                axisTags(fontOf(styles, name), style.italic ?: false, declarations, catalog)
            val carried = carry(style.weight, style.axes, from = tags(typography), to = tags(next))
            next[key] = style.copy(weight = carried.weight, axes = carried.axes)
        }
        return next
    }

    /** The role of code, and the one of compact code, which uses the font of [CODE] until it sets its own. */
    const val CODE: String = "code"
    const val CODE_COMPACT: String = "codeCompact"

    private fun fontOf(styles: Map<String, TextStyleOverride>, role: String): String? =
        styles.forStyle(role)?.font ?: if (role == CODE_COMPACT) styles.forStyle(CODE)?.font else null

    private fun declaredTags(face: DeckFontDeclaration): Set<String>? {
        val src = face.src
        // A system font can differ from one computer to the next.
        if (face.system || src.isNullOrBlank()) return null
        val listed = AXES_IN_BRACKETS.find(src)?.let { it.groupValues[1].split(',') }
            ?: AXES_AFTER_NAME.find(src)?.let { it.groupValues[1].split('_') }
        return when {
            listed != null -> listed.toSet().takeIf { tags -> tags.all(FontAxes::isValidTag) }
            // Without a list of axes, only the declaration of a static face says that there are none.
            face.variable || face.weight == null -> null
            else -> emptySet()
        }
    }

    /** `Bitter[wght].ttf`, the names of the Google Fonts repository. */
    private val AXES_IN_BRACKETS = Regex("""\[([^\[\]/]+)\]\.\w+$""")

    /** `Fredoka-VariableFont_wdth_wght.ttf`, the names of the Google Fonts downloads. */
    private val AXES_AFTER_NAME = Regex("""VariableFont_(\w+)\.\w+$""")
}
