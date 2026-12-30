package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color

/**
 * Metadata for the motion presets: typographic build effects built on per-piece motion channels
 * (see [MotionChannelSpec]).
 *
 * Every visual default is a declared argument, and any channel can be overridden further through a
 * build's `channels` map. Lengths are in em. The build-level `curve` remaps each piece's progress
 * before the channels apply their own curves, so presets default to a linear build curve.
 */
object MotionPresetDeclarations {
    const val RISE: String = "rise"
    const val FOCUS_PULL: String = "focusPull"
    const val WAVE: String = "wave"
    const val TRACKING_BREATHE: String = "trackingBreathe"
    const val AXIS_WAVE: String = "axisWave"
    const val AXIS_RISE: String = "axisRise"
    const val SCRAMBLE: String = "scramble"
    const val FONT_CYCLE: String = "fontCycle"
    const val DRUM: String = "drum"
    const val FLIP: String = "flip"
    const val LIQUID: String = "liquid"
    const val PULSE: String = "pulse"
    const val SPIN: String = "spin"
    const val SHAKE: String = "shake"
    const val COLOR_PULSE: String = "colorPulse"

    /** Repeater preset: turns or sways the direction of a `repeat` line (a solid 2D extrusion). */
    const val DEPTH_STACK: String = "depthStack"

    /** Repeater preset: reveals a `repeat` field from the centre out, or runs a wave through it. */
    const val LETTER_FIELD: String = "letterField"

    /** Presets that animate the node's `repeat` copies rather than per-piece channels. */
    val REPEATER_PRESETS: Set<String> = setOf(DEPTH_STACK, LETTER_FIELD)

    /** `letterField` wave modes: `ripple` spreads from the centre, `wave` crosses the field left to right. */
    val LETTER_FIELD_MODES: List<String> = listOf("ripple", "wave")

    /** Default `colorPulse` tint when the build gives none and no theme accent is at hand. */
    const val COLOR_PULSE_FALLBACK_HEX: String = "#FF9F0A"

    val WAVE_SHAPES: List<String> = listOf("sine", "triangle", "square", "saw", "noise")

    /** Named substitute-glyph sets for [SCRAMBLE]; a non-empty `characters` arg replaces them. */
    val SCRAMBLE_CHARSETS: Map<String, String> = linkedMapOf(
        "glyphs" to "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789#%&*+=<>/?!$@|:;()[]{}",
        "letters" to "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz",
        "upper" to "ABCDEFGHIJKLMNOPQRSTUVWXYZ",
        "lower" to "abcdefghijklmnopqrstuvwxyz",
        "digits" to "0123456789",
        "binary" to "01",
        "hex" to "0123456789ABCDEF",
        "symbols" to "!<>-_/[]{}=+*^?#%&@$~|",
    )

    private val RISE_DIRECTIONS: Set<String> = setOf("up", "down", "left", "right")
    private val DRUM_DIRECTIONS: Set<String> = setOf("up", "down")
    val SHAKE_AXES: List<String> = listOf("horizontal", "vertical")

    private val movementPresets: List<BuildEffectDeclaration> = listOf(
        BuildEffectDeclaration(
            id = RISE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            supportedDirections = RISE_DIRECTIONS,
            args = listOf(
                ParamSpec.FloatParam("distance", label = "Distance (em)", defaultValue = 0.9f, range = 0f..5f, step = 0.05f),
                ParamSpec.BooleanParam("reveal", label = "Mask to line", defaultValue = true),
                ParamSpec.FloatParam("revealPadding", label = "Mask padding (em)", defaultValue = 0.12f, range = 0f..2f, step = 0.01f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade-in share", defaultValue = 0.35f, range = 0f..1f, step = 0.05f),
            ),
            defaultDurationMs = 750,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = FOCUS_PULL,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            args = listOf(
                ParamSpec.FloatParam("radius", label = "Blur radius (em)", defaultValue = 0.3f, range = 0f..3f, step = 0.01f),
                ParamSpec.FloatParam("restOpacity", label = "Out-of-focus opacity", defaultValue = 0.45f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("fromScale", label = "Start scale", defaultValue = 1.06f, range = 0.2f..3f, step = 0.01f),
                ParamSpec.FloatParam("focusFrom", label = "Focus start (0..1 of width)", defaultValue = 0f, range = -0.5f..1.5f, step = 0.01f),
                ParamSpec.FloatParam("focusTo", label = "Focus end (0..1 of width)", defaultValue = 1f, range = -0.5f..1.5f, step = 0.01f),
                ParamSpec.FloatParam("focusWidth", label = "Depth of field (em)", defaultValue = 1.2f, range = 0.05f..20f, step = 0.05f),
                ParamSpec.BooleanParam("settle", label = "Settle sharp at the end", defaultValue = true),
            ),
            emphasisArgs = setOf("restOpacity", "focusFrom", "focusTo", "focusWidth", "settle"),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = WAVE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("amplitude", label = "Lift (em)", defaultValue = 0.18f, range = -3f..3f, step = 0.01f),
                ParamSpec.FloatParam("rotation", label = "Tilt (deg)", defaultValue = 0f, range = -90f..90f, step = 0.5f),
                ParamSpec.FloatParam("scale", label = "Swell", defaultValue = 0f, range = -1f..2f, step = 0.01f),
                ParamSpec.FloatParam("cycles", label = "Cycles", defaultValue = 2f, range = 0f..50f, step = 0.25f),
                ParamSpec.FloatParam("phasePerPiece", label = "Phase per piece", defaultValue = 0.08f, range = -1f..1f, step = 0.01f),
                ParamSpec.ChoiceParam("shape", label = "Shape", defaultValue = "sine", choices = WAVE_SHAPES),
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.15f, range = 0f..0.5f, step = 0.01f),
            ),
            defaultDurationMs = 2000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = TRACKING_BREATHE,
            tier = EffectTier.Layer,
            // Drives text glyphs only (tracking, font axes, glyph or font swaps): nothing to animate elsewhere.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("amplitude", label = "Tracking (em per glyph)", defaultValue = 0.12f, range = -1f..2f, step = 0.01f),
                ParamSpec.FloatParam("cycles", label = "Breaths", defaultValue = 1f, range = 0f..50f, step = 0.25f),
                ParamSpec.FloatParam("phasePerLine", label = "Phase per line", defaultValue = 0.15f, range = -1f..1f, step = 0.01f),
                ParamSpec.ChoiceParam("shape", label = "Shape", defaultValue = "sine", choices = WAVE_SHAPES),
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.12f, range = 0f..0.5f, step = 0.01f),
            ),
            defaultDurationMs = 3000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = AXIS_WAVE,
            tier = EffectTier.Layer,
            // Drives text glyphs only (tracking, font axes, glyph or font swaps): nothing to animate elsewhere.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.StringParam("axis", label = "Axis tag", defaultValue = "wght"),
                ParamSpec.FloatParam("amplitude", label = "Swing (axis units)", defaultValue = 200f, range = -2000f..2000f, step = 1f),
                ParamSpec.FloatParam("offset", label = "Bias (axis units)", defaultValue = 0f, range = -2000f..2000f, step = 1f),
                ParamSpec.FloatParam("cycles", label = "Cycles", defaultValue = 2f, range = 0f..50f, step = 0.25f),
                ParamSpec.FloatParam("phasePerPiece", label = "Phase per piece", defaultValue = 0.08f, range = -1f..1f, step = 0.01f),
                ParamSpec.FloatParam("phasePerLine", label = "Phase per line", defaultValue = 0f, range = -1f..1f, step = 0.01f),
                ParamSpec.ChoiceParam("shape", label = "Shape", defaultValue = "sine", choices = WAVE_SHAPES),
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.15f, range = 0f..0.5f, step = 0.01f),
            ),
            defaultDurationMs = 2400,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = AXIS_RISE,
            tier = EffectTier.Layer,
            // Drives text glyphs only (tracking, font axes, glyph or font swaps): nothing to animate elsewhere.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            supportedDirections = RISE_DIRECTIONS,
            args = listOf(
                ParamSpec.StringParam("axis", label = "Axis tag", defaultValue = "wght"),
                ParamSpec.FloatParam("axisFrom", label = "Axis offset at the start (axis units)", defaultValue = -300f, range = -2000f..2000f, step = 1f),
                ParamSpec.FloatParam("distance", label = "Distance (em)", defaultValue = 0.5f, range = 0f..5f, step = 0.05f),
                ParamSpec.BooleanParam("reveal", label = "Mask to line", defaultValue = true),
                ParamSpec.FloatParam("revealPadding", label = "Mask padding (em)", defaultValue = 0.12f, range = 0f..2f, step = 0.01f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade-in share", defaultValue = 0.35f, range = 0f..1f, step = 0.05f),
            ),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = SCRAMBLE,
            tier = EffectTier.Layer,
            // Drives text glyphs only (tracking, font axes, glyph or font swaps): nothing to animate elsewhere.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            args = listOf(
                ParamSpec.ChoiceParam("charset", label = "Substitute glyphs", defaultValue = "glyphs", choices = SCRAMBLE_CHARSETS.keys.toList()),
                ParamSpec.StringParam("characters", label = "Custom glyphs (overrides charset)", defaultValue = ""),
                ParamSpec.FloatParam("swaps", label = "Glyph swaps per piece", defaultValue = 14f, range = 1f..200f, step = 1f),
                ParamSpec.FloatParam("dim", label = "Scrambled glyph opacity", defaultValue = 0.55f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("lockAt", label = "Locked by (share of piece)", defaultValue = 0.85f, range = 0.05f..1f, step = 0.05f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade share", defaultValue = 0.1f, range = 0f..1f, step = 0.05f),
                ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = 0..9999),
            ),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = FONT_CYCLE,
            tier = EffectTier.Layer,
            // Drives text glyphs only (tracking, font axes, glyph or font swaps): nothing to animate elsewhere.
            supportedNodeKinds = setOf(NodeKind.Text),
            supportsPieceDelivery = true,
            args = listOf(
                ParamSpec.StringParam("fonts", label = "Font families", defaultValue = ""),
                ParamSpec.FloatParam("swaps", label = "Font swaps per piece", defaultValue = 8f, range = 1f..200f, step = 1f),
                ParamSpec.FloatParam("lockAt", label = "Locked by (share of piece)", defaultValue = 0.85f, range = 0.05f..1f, step = 0.05f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade share", defaultValue = 0.1f, range = 0f..1f, step = 0.05f),
                ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = 0..9999),
            ),
            defaultDurationMs = 1200,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = DRUM,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            supportedDirections = DRUM_DIRECTIONS,
            args = listOf(
                ParamSpec.FloatParam("angle", label = "Roll angle (deg)", defaultValue = 90f, range = 0f..360f, step = 1f),
                ParamSpec.FloatParam("radius", label = "Drum radius (em)", defaultValue = 0.6f, range = 0f..20f, step = 0.05f),
                ParamSpec.FloatParam("perspective", label = "Camera distance (em)", defaultValue = 6f, range = 1f..100f, step = 0.5f),
                ParamSpec.FloatParam("turns", label = "Emphasis turns (whole)", defaultValue = 1f, range = 0f..20f, step = 1f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade share", defaultValue = 0.2f, range = 0f..1f, step = 0.05f),
            ),
            emphasisArgs = setOf("turns"),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = FLIP,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            supportedDirections = RISE_DIRECTIONS,
            args = listOf(
                ParamSpec.FloatParam("angle", label = "Flip angle (deg)", defaultValue = 90f, range = 0f..360f, step = 1f),
                ParamSpec.FloatParam("perspective", label = "Camera distance (em)", defaultValue = 6f, range = 1f..100f, step = 0.5f),
                ParamSpec.FloatParam("turns", label = "Emphasis turns (whole)", defaultValue = 1f, range = 0f..20f, step = 1f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade share", defaultValue = 0.2f, range = 0f..1f, step = 0.05f),
            ),
            emphasisArgs = setOf("turns"),
            defaultDurationMs = 800,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = LIQUID,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            args = listOf(
                ParamSpec.FloatParam("amount", label = "Distortion (em)", defaultValue = 0.2f, range = 0f..2f, step = 0.01f),
                ParamSpec.FloatParam("scale", label = "Ripple size (em)", defaultValue = 0.9f, range = 0.05f..20f, step = 0.05f),
                ParamSpec.FloatParam("flow", label = "Flow (cycles per animation)", defaultValue = 1.5f, range = -20f..20f, step = 0.25f),
                ParamSpec.FloatParam("fadeWindow", label = "Fade share", defaultValue = 0.4f, range = 0f..1f, step = 0.05f),
                ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = 0..9999),
            ),
            defaultDurationMs = 1200,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = PULSE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("amount", label = "Swell", defaultValue = 0.15f, range = -0.9f..3f, step = 0.01f),
                ParamSpec.FloatParam("cycles", label = "Pulses", defaultValue = 1f, range = 0f..50f, step = 0.25f),
                ParamSpec.FloatParam("phasePerPiece", label = "Phase per piece", defaultValue = 0f, range = -1f..1f, step = 0.01f),
            ),
            defaultDurationMs = 600,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = SPIN,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("turns", label = "Turns (whole)", defaultValue = 1f, range = 0f..20f, step = 1f),
                ParamSpec.BooleanParam("clockwise", label = "Clockwise", defaultValue = true),
            ),
            defaultDurationMs = 900,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = SHAKE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("amplitude", label = "Amplitude (em)", defaultValue = 0.08f, range = 0f..2f, step = 0.01f),
                ParamSpec.FloatParam("cycles", label = "Shakes", defaultValue = 5f, range = 0f..50f, step = 0.25f),
                ParamSpec.ChoiceParam("axis", label = "Axis", defaultValue = "horizontal", choices = SHAKE_AXES),
                ParamSpec.ChoiceParam("shape", label = "Shape", defaultValue = "sine", choices = WAVE_SHAPES),
                ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = 0..9999),
                ParamSpec.FloatParam("phasePerPiece", label = "Phase per piece", defaultValue = 0f, range = -1f..1f, step = 0.01f),
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.1f, range = 0f..0.5f, step = 0.01f),
            ),
            defaultDurationMs = 600,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = COLOR_PULSE,
            tier = EffectTier.Layer,
            supportsPieceDelivery = true,
            isEmphasis = true,
            args = listOf(
                // Unset means the theme accent; this default only shows where no theme is at hand.
                ParamSpec.ColorParam("color", label = "Tint color", defaultValue = Color(0xFFFF9F0A), themeToken = "accent"),
                ParamSpec.FloatParam("strength", label = "Strength", defaultValue = 1f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("cycles", label = "Pulses", defaultValue = 1f, range = 0f..50f, step = 0.25f),
            ),
            defaultDurationMs = 800,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = DEPTH_STACK,
            tier = EffectTier.Layer,
            isEmphasis = true,
            args = listOf(
                ParamSpec.FloatParam("turns", label = "Turns (whole)", defaultValue = 1f, range = 0f..20f, step = 1f),
                ParamSpec.FloatParam("swing", label = "Sway instead (deg)", defaultValue = 0f, range = 0f..180f, step = 1f),
                // Whole or half sways only: they are the counts that end at rest (the runtime rounds to them).
                ParamSpec.FloatParam("cycles", label = "Sways", defaultValue = 1f, range = 0.5f..50f, step = 0.5f),
                // Used only when the node has no `repeat` of its own.
                ParamSpec.IntParam("count", label = "Copies (no repeat)", defaultValue = 30, range = 1..RepeatDefaults.COPY_BUDGET),
                ParamSpec.FloatParam("distance", label = "Step (no repeat)", defaultValue = 3f, range = 0f..100f, step = 0.5f),
                ParamSpec.FloatParam("angle", label = "Direction (no repeat, deg)", defaultValue = 45f, range = -180f..180f, step = 1f),
                ParamSpec.ColorParam("nearColor", label = "Near color (no repeat)", defaultValue = Color(0xFFFF9F0A), themeToken = "accent"),
                ParamSpec.ColorParam("farColor", label = "Far color (no repeat)", defaultValue = Color(0xFF1A1426)),
            ),
            defaultDurationMs = 4000,
            defaultCurve = Curve.Linear,
        ),
        BuildEffectDeclaration(
            id = LETTER_FIELD,
            tier = EffectTier.Layer,
            args = listOf(
                ParamSpec.ChoiceParam("mode", label = "Wave", defaultValue = "ripple", choices = LETTER_FIELD_MODES),
                ParamSpec.FloatParam("lift", label = "Lift (em)", defaultValue = 0.25f, range = -3f..3f, step = 0.01f),
                ParamSpec.FloatParam("swell", label = "Swell", defaultValue = 0.15f, range = -1f..2f, step = 0.01f),
                ParamSpec.FloatParam("tilt", label = "Tilt (deg)", defaultValue = 8f, range = -90f..90f, step = 0.5f),
                ParamSpec.FloatParam("dim", label = "Dim at trough", defaultValue = 0.5f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("cycles", label = "Cycles", defaultValue = 1f, range = 0f..50f, step = 0.25f),
                ParamSpec.FloatParam("phasePerCopy", label = "Phase per cell", defaultValue = 0.12f, range = -1f..1f, step = 0.01f),
                // Above 0, so the wave always fades out and the build ends at rest.
                ParamSpec.FloatParam("fade", label = "Fade in/out share", defaultValue = 0.15f, range = 0.02f..0.5f, step = 0.01f),
                ParamSpec.FloatParam("spread", label = "Entrance spread", defaultValue = 0.7f, range = 0f..1f, step = 0.05f),
                // Used only when the node has no `repeat` of its own.
                ParamSpec.IntParam("columns", label = "Columns (no repeat)", defaultValue = 9, range = 1..60),
                ParamSpec.IntParam("rows", label = "Rows (no repeat)", defaultValue = 7, range = 1..60),
                ParamSpec.FloatParam("farOpacity", label = "Far opacity (no repeat)", defaultValue = 0.2f, range = 0f..1f, step = 0.05f),
                ParamSpec.FloatParam("farScale", label = "Far scale (no repeat)", defaultValue = 0.7f, range = 0.05f..4f, step = 0.05f),
            ),
            emphasisArgs = setOf("mode", "lift", "swell", "tilt", "dim", "cycles", "phasePerCopy", "fade"),
            defaultDurationMs = 2400,
            defaultCurve = Curve.Linear,
        ),
    )

    /**
     * Every motion preset, including the glyph painting presets of [TextGlyphPresetDeclarations] and
     * the emphasis pack of [EmphasisPresetDeclarations].
     */
    val all: List<BuildEffectDeclaration> = movementPresets + TextGlyphPresetDeclarations.all + EmphasisPresetDeclarations.presets

    val ids: Set<String> = all.mapTo(linkedSetOf()) { it.id }
}
