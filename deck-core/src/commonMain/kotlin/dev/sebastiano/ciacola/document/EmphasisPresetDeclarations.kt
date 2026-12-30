package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color

/**
 * The text emphasis pack: small emphasis effects that reuse the per-piece motion channels
 * ([MotionChannelSpec]) and, for `sheen`, the Content-tier shimmer shader. None of them needs a new
 * renderer, and every one starts and ends on the text's rest pose.
 *
 * The channel presets are part of [MotionPresetDeclarations.all]. `sheen` is a Content-tier effect,
 * so it is listed on its own in [SHEEN_DECLARATION].
 *
 * Most of them take a `stagger`: the share of the build that the start of the effect travels across
 * the pieces, first piece to last. It works on whole text too, because a whole text node is drawn in
 * the pieces of [WHOLE_TEXT_UNITS] for these effects ([PieceDelivery.glyphDrawUnit]).
 */
object EmphasisPresetDeclarations {
    const val BOUNCE: String = "bounce"
    const val WORD_POP: String = "wordPop"
    const val SWING: String = "swing"
    const val BLUR_FOCUS: String = "blurFocus"
    const val WEIGHT_PULSE: String = "weightPulse"
    const val COLOR_SWEEP: String = "colorSweep"
    const val RAINBOW: String = "rainbow"

    /** Content-tier emphasis: the `shimmer` shader's light band, played over text at rest. */
    const val SHEEN: String = "sheen"

    /** `colorSweep` colour where the build names none and no theme accent is at hand. */
    val COLOR_SWEEP_FALLBACK: Color = Color(0xFFFF9F0A)

    /** Highest `stagger`: past it the last piece would get almost no time to play. */
    const val MAX_STAGGER: Float = 0.9f

    private val DIRECTIONS_8WAY: Set<String> = setOf(
        "left", "right", "up", "down",
        "upLeft", "upRight", "downLeft", "downRight",
    )

    private fun stagger(defaultValue: Float) =
        ParamSpec.FloatParam("stagger", label = "Stagger (share of the animation)", defaultValue = defaultValue, range = 0f..MAX_STAGGER, step = 0.05f)

    val presets: List<BuildEffectDeclaration> = listOf(
        BuildEffectDeclaration(
            id = BOUNCE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("height", label = "Hop height (em)", defaultValue = 0.3f, range = 0f..3f, step = 0.01f),
                ParamSpec.IntParam("hops", label = "Hops", defaultValue = 1, range = 1..4),
                stagger(0.5f),
            ),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = WORD_POP,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("amount", label = "Swell", defaultValue = 0.18f, range = 0f..2f, step = 0.01f),
                stagger(0.6f),
            ),
            defaultDurationMs = 1000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = SWING,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("angle", label = "Tilt (deg)", defaultValue = 10f, range = 0f..90f, step = 0.5f),
                ParamSpec.IntParam("swings", label = "Swings", defaultValue = 2, range = 1..6),
                stagger(0.4f),
            ),
            defaultDurationMs = 1100,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = BLUR_FOCUS,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("radius", label = "Blur radius (em)", defaultValue = 0.06f, range = 0f..1f, step = 0.01f),
                ParamSpec.FloatParam("dim", label = "Opacity while blurred", defaultValue = 0.8f, range = 0f..1f, step = 0.05f),
                stagger(0f),
            ),
            defaultDurationMs = 800,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = WEIGHT_PULSE,
            tier = EffectTier.Layer,
            // Drives a variable font axis: nothing to animate on other nodes.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.StringParam("axis", label = "Axis tag", defaultValue = "wght"),
                ParamSpec.FloatParam("amount", label = "Swell (axis units)", defaultValue = 250f, range = -1000f..1000f, step = 1f),
                stagger(0.5f),
            ),
            defaultDurationMs = 1000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = COLOR_SWEEP,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                // Unset means the theme accent; this default only shows where no theme is at hand.
                ParamSpec.ColorParam("color", label = "Color", defaultValue = COLOR_SWEEP_FALLBACK, themeToken = "accent"),
                ParamSpec.FloatParam("strength", label = "Strength", defaultValue = 1f, range = 0f..1f, step = 0.05f),
                stagger(0.6f),
            ),
            defaultDurationMs = 1000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = RAINBOW,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("strength", label = "Strength", defaultValue = 0.85f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("spread", label = "Hues across the text", defaultValue = 1f, range = 0f..4f, step = 0.05f),
                ParamSpec.FloatParam("speed", label = "Hue turns per animation", defaultValue = 1f, range = 0f..10f, step = 0.25f),
            ),
            defaultDurationMs = 1600,
            defaultCurve = Curve.Linear,
        ),
    )

    /** `sheen`: one light band crosses the content and leaves it as it was. */
    val SHEEN_DECLARATION: BuildEffectDeclaration = BuildEffectDeclaration(
        id = SHEEN,
        tier = EffectTier.Content,
        supportedDirections = DIRECTIONS_8WAY,
        isEmphasis = true,
        args = listOf(
            ParamSpec.ColorParam("highlightColor", label = "Light color", defaultValue = Color.White),
            ParamSpec.FloatParam("intensity", label = "Intensity", defaultValue = 1.15f, range = 0f..3f, step = 0.05f),
        ),
        defaultDurationMs = 1200,
    )

    val ids: Set<String> = presets.mapTo(linkedSetOf()) { it.id }

    /**
     * The pieces a whole text node is drawn in for these effects, so a letter hop or a colour sweep
     * still moves letter by letter (`wordPop` word by word) when the build is `by: whole`.
     */
    val WHOLE_TEXT_UNITS: Map<String, DeliveryBy> = mapOf(
        BOUNCE to DeliveryBy.Character,
        WORD_POP to DeliveryBy.Word,
        SWING to DeliveryBy.Character,
        WEIGHT_PULSE to DeliveryBy.Character,
        COLOR_SWEEP to DeliveryBy.Character,
        RAINBOW to DeliveryBy.Character,
    )
}
