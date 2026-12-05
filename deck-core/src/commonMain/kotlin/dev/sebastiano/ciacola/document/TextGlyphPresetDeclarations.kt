package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Motion presets that paint text glyphs rather than move them: `outlineDraw` traces each glyph's
 * outline before the fill fades in, `auroraFill` shows drifting colour light through the glyphs,
 * and `hairlineBuild` is the masked line reveal of `rise` tuned for titles.
 *
 * They are part of [MotionPresetDeclarations.all], so every registry and inspector that lists the
 * motion presets lists them too. They paint glyphs, so they need text piece delivery (`paragraph`,
 * `word` or `character`); see [lint].
 */
object TextGlyphPresetDeclarations {
    const val OUTLINE_DRAW: String = "outlineDraw"
    const val AURORA_FILL: String = "auroraFill"
    const val HAIRLINE_BUILD: String = "hairlineBuild"

    /** Theme tokens `auroraFill` uses when the build names no `colors`. */
    const val AURORA_DEFAULT_COLORS: String = "accent, secondary"

    /** `outlineDraw`'s stroke colour where no theme accent is at hand. */
    val OUTLINE_FALLBACK_COLOR: Color = Color(0xFFFF9F0A)

    private val VERTICAL_DIRECTIONS: Set<String> = setOf("up", "down")
    private val COLOR_TOKEN: Regex = Regex("^[A-Za-z][A-Za-z0-9._-]*$")

    val all: List<BuildEffectDeclaration> = listOf(
        BuildEffectDeclaration(
            id = OUTLINE_DRAW,
            tier = EffectTier.Layer,
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            args = listOf(
                // Unset means the theme accent; this default only shows where no theme is at hand.
                ParamSpec.ColorParam("strokeColor", label = "Stroke colour", defaultValue = OUTLINE_FALLBACK_COLOR),
                ParamSpec.FloatParam("strokeWidth", label = "Stroke width (em)", defaultValue = 0.025f, range = 0.002f..0.3f, step = 0.005f),
                ParamSpec.FloatParam("trace", label = "Trace share", defaultValue = 0.7f, range = 0.05f..1f, step = 0.05f),
                ParamSpec.FloatParam("fillAt", label = "Fill starts at", defaultValue = 0.55f, range = 0f..1f, step = 0.05f),
            ),
            defaultDurationMs = 1400,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = AURORA_FILL,
            tier = EffectTier.Layer,
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.StringParam("colors", label = "Colours (2 or 3, comma-separated)", defaultValue = AURORA_DEFAULT_COLORS),
                ParamSpec.FloatParam("speed", label = "Drift (cycles per build)", defaultValue = 1f, range = 0f..20f, step = 0.25f),
                ParamSpec.FloatParam("scale", label = "Light size (share of the text)", defaultValue = 0.45f, range = 0.05f..3f, step = 0.05f),
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.15f, range = 0f..0.5f, step = 0.01f),
            ),
            defaultDurationMs = 6000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = HAIRLINE_BUILD,
            tier = EffectTier.Layer,
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            supportedDirections = VERTICAL_DIRECTIONS,
            args = listOf(
                ParamSpec.FloatParam("distance", label = "Distance (em)", defaultValue = 1f, range = 0f..5f, step = 0.05f),
                ParamSpec.FloatParam("revealPadding", label = "Mask padding (em)", defaultValue = 0.08f, range = 0f..2f, step = 0.01f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade-in share", defaultValue = 0f, range = 0f..1f, step = 0.05f),
            ),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
    )

    val ids: Set<String> = all.mapTo(linkedSetOf()) { it.id }

    /**
     * Lint for the glyph presets beyond the generic argument checks:
     * - `AURORA_FILL_COLORS_INVALID` (error): `colors` must list 2 or 3 hex colours or theme tokens.
     * - `TEXT_GLYPH_EFFECT_WHOLE_NODE` (warning): `outlineDraw` and `auroraFill` paint glyphs, so on a
     *   text node with `by: whole` or `child` they cannot draw (`outlineDraw` then only fades in).
     */
    fun lint(
        effectId: String,
        args: Map<String, JsonElement>,
        by: DeliveryBy,
        node: NodeSpec,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (effectId !in ids) return
        if (effectId == AURORA_FILL) {
            val raw = args["colors"]
            val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (raw != null && text != null) {
                val entries = text.split(',').map { it.trim() }
                val bad = entries.filter { !isColorArg(it) }
                if (entries.size !in 2..3 || bad.isNotEmpty()) {
                    issues += DocumentIssue(
                        severity = IssueSeverity.LintError,
                        code = "AURORA_FILL_COLORS_INVALID",
                        address = "$address/args/colors",
                        message = "'colors' needs 2 or 3 comma-separated hex colours or theme tokens" +
                            (if (bad.isNotEmpty()) "; not a colour: ${bad.joinToString { "'$it'" }}" else "") + ".",
                    )
                }
            }
        }
        val paintsGlyphs = effectId == OUTLINE_DRAW || effectId == AURORA_FILL
        if (paintsGlyphs && node.text != null && (by == DeliveryBy.Whole || by == DeliveryBy.Child)) {
            issues += DocumentIssue(
                severity = IssueSeverity.LintWarning,
                code = "TEXT_GLYPH_EFFECT_WHOLE_NODE",
                address = "$address/by",
                message = "'$effectId' paints the glyphs of each text piece; use 'by: paragraph', 'word' or 'character'" +
                    (if (effectId == OUTLINE_DRAW) " (on the whole node it only fades in)." else " (on the whole node it draws nothing)."),
            )
        }
    }

    private fun isColorArg(raw: String): Boolean =
        raw.isNotEmpty() && (ParamResolver.parseHexColorOrNull(raw) != null || COLOR_TOKEN.matches(raw))
}
