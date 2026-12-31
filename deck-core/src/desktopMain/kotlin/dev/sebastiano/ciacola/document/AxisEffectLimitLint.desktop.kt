package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Finds `weightPulse` builds that have no room to move: the effect adds its `amount` to the axis value of
 * the text, and the renderer keeps the result within the range of the font. Text that is already at the
 * end of the range that the effect moves to, for example bold text in a font that ends at bold, stays as
 * it is.
 *
 * The other axis effects are not checked: `axisWave` swings both ways, and `axisRise` also lifts the text.
 */
internal object AxisEffectLimitLint {

    const val CODE: String = "AXIS_EFFECT_AT_FONT_LIMIT"

    /** The end of the range of an axis at which all of a text already is. */
    enum class Limit { Maximum, Minimum }

    /**
     * The [Limit] that stops [effect] on the text of [node] in one of [themes], or `null` when a part of the
     * text can move. [node] is the node as the build finds it, and every face of it has the axis.
     */
    fun limitOf(
        effect: String,
        args: Map<String, JsonElement>,
        node: NodeSpec,
        themes: List<DeckThemeSpec?>,
        resolver: DeckFontResolver,
    ): Limit? {
        if (effect != EmphasisPresetDeclarations.WEIGHT_PULSE) return null
        val text = node.text ?: return null
        val axis = AxisEffects.requiredAxis(effect, args) ?: return null
        val amount = (args["amount"] as? JsonPrimitive)?.doubleOrNull ?: DEFAULT_AMOUNT
        val limit = when {
            amount > 0.0 -> Limit.Maximum
            amount < 0.0 -> Limit.Minimum
            // The author turned the effect off.
            else -> return null
        }
        return limit.takeIf { themes.any { theme -> restsAt(limit, axis, text, theme, resolver) } }
    }

    private fun restsAt(limit: Limit, axis: String, text: TextPayload, theme: DeckThemeSpec?, resolver: DeckFontResolver): Boolean {
        val role = theme?.typography?.forStyle(text.style)
        val nodeAxes = FontAxes.merge(role?.axes.orEmpty(), text.axes, text.weight)
        val nodeFamily = text.font ?: role?.font
        val nodeItalic = text.italic ?: role?.italic ?: false
        val askedWeight = text.weight ?: role?.weight ?: DeckThemes.defaultRoleWeight(text.style) ?: REGULAR_WEIGHT
        // As when it is drawn, a run without a weight takes the one that the font of the text draws.
        val nodeWeight = nodeFamily?.let { resolver.drawnWeight(it, askedWeight, nodeAxes, nodeItalic) } ?: askedWeight
        // Text without runs is one run that sets nothing.
        val runs = (text.value as? RichTextValue.Runs)?.runs?.filter { it.text.isNotBlank() } ?: listOf(TextRun(text = text.value.plainText))
        return runs.isNotEmpty() && runs.all { run ->
            val family = run.font ?: nodeFamily ?: return false
            val italic = run.italic ?: nodeItalic
            val range = resolver.variationAxes(family, italic).firstOrNull { it.tag == axis } ?: return false
            val axes = FontAxes.merge(nodeAxes, run.axes, run.weight)
            val rest = if (axis == FontAxes.WEIGHT) {
                resolver.drawnWeight(family, run.weight ?: nodeWeight, axes, italic).toDouble()
            } else {
                axes[axis] ?: range.defaultValue.toDouble()
            }
            when (limit) {
                Limit.Maximum -> rest >= range.maxValue
                Limit.Minimum -> rest <= range.minValue
            }
        }
    }

    private const val REGULAR_WEIGHT = 400

    /** The renderer's `amount` where the build sets none. */
    private val DEFAULT_AMOUNT: Double = EmphasisPresetDeclarations.presets
        .first { it.id == EmphasisPresetDeclarations.WEIGHT_PULSE }.args
        .filterIsInstance<ParamSpec.FloatParam>().first { it.name == "amount" }
        .defaultValue.toDouble()
}
