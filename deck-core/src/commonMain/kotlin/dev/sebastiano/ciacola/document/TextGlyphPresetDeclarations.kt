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

    /** `auroraFill`'s colour list ([ColorListArg]): 2 or 3 theme tokens or hex colours. */
    const val AURORA_COLORS: String = "colors"
    const val AURORA_MIN_COLORS: Int = 2
    const val AURORA_MAX_COLORS: Int = 3

    /** Share of each pass that ramps the aurora in ([AURORA_FADE_IN]) and out ([AURORA_FADE_OUT]). */
    const val AURORA_FADE_IN: String = "fadeIn"
    const val AURORA_FADE_OUT: String = "fadeOut"

    /** Older single ramp for both ends; [AURORA_FADE_IN] and [AURORA_FADE_OUT] override it. */
    const val AURORA_LEGACY_FADE: String = "fade"
    const val AURORA_DEFAULT_FADE: Float = 0.15f

    /** With repeats or a loop, fade only at the very start and end instead of on every pass. */
    const val AURORA_SEAMLESS: String = "seamless"

    /** `outlineDraw`'s stroke colour where no theme accent is at hand. */
    val OUTLINE_FALLBACK_COLOR: Color = Color(0xFFFF9F0A)

    private val VERTICAL_DIRECTIONS: Set<String> = setOf("up", "down")

    val all: List<BuildEffectDeclaration> = listOf(
        BuildEffectDeclaration(
            id = OUTLINE_DRAW,
            tier = EffectTier.Layer,
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            args = listOf(
                // Unset means the theme accent; this default only shows where no theme is at hand.
                ParamSpec.ColorParam("strokeColor", label = "Stroke color", defaultValue = OUTLINE_FALLBACK_COLOR, themeToken = "accent"),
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
                // Edited with the colour list editor in Studio; the string stays the file format.
                ParamSpec.StringParam(AURORA_COLORS, label = "Colors (2 or 3, comma-separated)", defaultValue = AURORA_DEFAULT_COLORS),
                ParamSpec.FloatParam("speed", label = "Drift (cycles per animation)", defaultValue = 1f, range = 0f..20f, step = 0.25f),
                ParamSpec.FloatParam("scale", label = "Light size (share of the text)", defaultValue = 0.45f, range = 0.05f..3f, step = 0.05f),
                ParamSpec.FloatParam(AURORA_FADE_IN, label = "Fade in (share of a pass)", defaultValue = AURORA_DEFAULT_FADE, range = 0f..0.5f, step = 0.01f),
                ParamSpec.FloatParam(AURORA_FADE_OUT, label = "Fade out (share of a pass)", defaultValue = AURORA_DEFAULT_FADE, range = 0f..0.5f, step = 0.01f),
                ParamSpec.BooleanParam(AURORA_SEAMLESS, label = "Stay lit between repeats", defaultValue = false),
                ParamSpec.FloatParam(AURORA_LEGACY_FADE, label = "Fade in/out share", defaultValue = AURORA_DEFAULT_FADE, range = 0f..0.5f, step = 0.01f),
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
     *
     * On the whole text node, both presets are drawn by character ([PieceDelivery.glyphDrawUnit]).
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
                val entries = text.split(',').map(ColorListArg::parseEntry)
                val bad = entries.filterIsInstance<ColorListArg.Entry.Invalid>().map { it.text }
                if (entries.size !in AURORA_MIN_COLORS..AURORA_MAX_COLORS || bad.isNotEmpty()) {
                    issues += DocumentIssue(
                        severity = IssueSeverity.LintError,
                        code = "AURORA_FILL_COLORS_INVALID",
                        address = "$address/args/colors",
                        message = "'colors' needs 2 or 3 comma-separated hex colors or theme tokens" +
                            (if (bad.isNotEmpty()) "; not a color: ${bad.joinToString { "'$it'" }}" else "") + ".",
                    )
                }
            }
        }
        // On the whole text node, glyph painting is drawn by character (PieceDelivery.glyphDrawUnit).
    }

    /**
     * [args] of an `auroraFill` build as Studio shows them: a legacy `fade` fills in whichever of
     * `fadeIn` and `fadeOut` the build leaves out, as the renderer reads it.
     */
    fun auroraDisplayArgs(args: Map<String, JsonElement>): Map<String, JsonElement> {
        val legacy = args[AURORA_LEGACY_FADE] ?: return args
        val out = LinkedHashMap(args)
        out.remove(AURORA_LEGACY_FADE)
        if (AURORA_FADE_IN !in out) out[AURORA_FADE_IN] = legacy
        if (AURORA_FADE_OUT !in out) out[AURORA_FADE_OUT] = legacy
        return out
    }

    /**
     * [args] with [name] set to [value] (or removed for `null`). Editing `fadeIn` or `fadeOut` first
     * splits a legacy `fade` into both, so the other end keeps the ramp it showed.
     */
    fun withAuroraArg(args: Map<String, JsonElement>, name: String, value: JsonElement?): Map<String, JsonElement> {
        val base = if (name == AURORA_FADE_IN || name == AURORA_FADE_OUT) auroraDisplayArgs(args) else args
        val out = LinkedHashMap(base)
        if (value == null) out.remove(name) else out[name] = value
        return out
    }

}
