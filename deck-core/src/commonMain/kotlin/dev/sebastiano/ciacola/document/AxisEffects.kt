package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Effects that drive a variable font axis (`axisWave`, `axisRise`, `weightPulse`). On a face
 * without that axis they draw nothing, so the effect picker offers them disabled there and lint
 * warns about builds that already use them.
 */
object AxisEffects {

    /** The secondary line a disabled axis effect shows in the effect picker. */
    const val UNAVAILABLE_REASON: String = "only for variable fonts"

    /** The axis every axis effect drives unless its `axis` argument names another one. */
    const val DEFAULT_AXIS: String = "wght"

    val IDS: Set<String> = setOf(
        MotionPresetDeclarations.AXIS_WAVE,
        MotionPresetDeclarations.AXIS_RISE,
        EmphasisPresetDeclarations.WEIGHT_PULSE,
    )

    /**
     * The axis tag [effectId] needs: its `axis` argument in [args] when that is a valid tag, else
     * [DEFAULT_AXIS]. `null` when the effect needs no axis.
     */
    fun requiredAxis(effectId: String?, args: Map<String, JsonElement>? = null): String? {
        if (effectId == null || effectId !in IDS) return null
        val raw = (args?.get("axis") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        return raw?.takeIf { FontAxes.isValidTag(it) } ?: DEFAULT_AXIS
    }

    /** The font family and italic flag each text face of [node] resolves to under [theme]: the node's own, then each run's. */
    fun textFaces(node: NodeSpec, theme: DeckThemeSpec?): List<Pair<String?, Boolean>> {
        val text = node.text ?: return emptyList()
        val role = text.style?.let { theme?.typography?.get(it) }
        val family = text.font ?: role?.font
        val italic = text.italic ?: role?.italic ?: false
        val runs = (text.value as? RichTextValue.Runs)?.runs.orEmpty()
        if (runs.isEmpty()) return listOf(family to italic)
        // Each run draws in its own face, or the node's where it sets none.
        return runs.mapTo(LinkedHashSet()) { (it.font ?: family) to (it.italic ?: italic) }.toList()
    }

    /**
     * Why [effectId] cannot play on [faces], or `null` when it can: every face must declare the
     * effect's axis in [catalog]. Effects that need no axis are always available.
     */
    fun unavailableReason(
        effectId: String,
        faces: List<Pair<String?, Boolean>>,
        catalog: FontAxisCatalog,
        args: Map<String, JsonElement>? = null,
    ): String? {
        val axis = requiredAxis(effectId, args) ?: return null
        if (faces.isEmpty()) return UNAVAILABLE_REASON
        val allHaveIt = faces.all { (family, italic) -> catalog.axesFor(family, italic).any { it.tag == axis } }
        return if (allHaveIt) null else UNAVAILABLE_REASON
    }
}
