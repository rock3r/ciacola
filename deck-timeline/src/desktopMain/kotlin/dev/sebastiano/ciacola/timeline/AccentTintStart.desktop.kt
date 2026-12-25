package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.document.effectiveStroke
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * The arguments that a new tint starts with. Color Pulse and Color Sweep tint towards the accent when
 * they have no color, which shows nothing on an element that already has the accent, such as a new shape.
 */
internal object AccentTintStart {
    private val TINTS = setOf(MotionPresetDeclarations.COLOR_PULSE, EmphasisPresetDeclarations.COLOR_SWEEP)

    /** The first arguments of a [decl] build on [node], which is as it stands when the build plays. */
    fun argsFor(decl: BuildEffectDeclaration, node: NodeSpec): Map<String, JsonElement> =
        if (decl.id in TINTS && isAllAccent(node)) mapOf("color" to JsonPrimitive("foreground")) else emptyMap()

    private fun isAllAccent(node: NodeSpec): Boolean {
        node.shape?.let { shape ->
            // A line keeps the fill of the shape it was before, but only its stroke shows.
            val fill = shape.fill.takeIf { shape.geometry != ShapeGeometry.Line } ?: return isAccent(shape.effectiveStroke?.color)
            return isAccent((fill as? Fill.Solid)?.color)
        }
        node.text?.let { text ->
            val runs = (text.value as? RichTextValue.Runs)?.runs.orEmpty()
            return isAccent(text.color) && runs.all { it.color == null || isAccent(it.color) }
        }
        return isAccent(node.connector?.effectiveStroke?.color)
    }

    private fun isAccent(color: String?): Boolean = color != null && ThemeColorTokens.key(color) == "accent"
}
