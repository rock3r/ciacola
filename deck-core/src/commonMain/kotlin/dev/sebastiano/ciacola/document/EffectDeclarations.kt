package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.roundToInt

/**
 * Shared typed parameter specification used by both Specimen declarations and Build
 * Effect argument declarations.
 */
@Immutable
sealed interface ParamSpec<T> {
    val name: String
    val label: String
    val defaultValue: T
    val group: String?

    @Immutable
    data class FloatParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: Float,
        val range: ClosedFloatingPointRange<Float>,
        val step: Float? = null,
        val isUniform: Boolean = false,
        /** The unit an editor shows after the value (`px`, `°`), or `null` for a plain number. */
        val unit: String? = null,
    ) : ParamSpec<Float> {
        override val group: String? get() = if (isUniform) "Uniforms" else null
    }

    @Immutable
    data class IntParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: Int,
        val range: IntRange,
        val step: Int = 1,
        /** The unit an editor shows after the value, or `null` for a plain number. */
        val unit: String? = null,
    ) : ParamSpec<Int> {
        override val group: String? get() = null
    }

    @Immutable
    data class BooleanParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: Boolean,
    ) : ParamSpec<Boolean> {
        override val group: String? get() = null
    }

    @Immutable
    data class ColorParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: Color,
        /** The theme color that the effect uses when this is not set. `null` when it uses [defaultValue]. */
        val themeToken: String? = null,
    ) : ParamSpec<Color> {
        override val group: String? get() = null
    }

    @Immutable
    data class ChoiceParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: String,
        val choices: List<String>,
    ) : ParamSpec<String> {
        override val group: String? get() = null
    }

    @Immutable
    data class StringParam(
        override val name: String,
        override val label: String = name,
        override val defaultValue: String,
    ) : ParamSpec<String> {
        override val group: String? get() = null
    }
}

enum class ParamDiagnosticKind {
    UndeclaredKey,
    WrongType,
    OutOfRange,
    InvalidChoice,
}

@Immutable
data class ParamDiagnostic(
    val key: String,
    val kind: ParamDiagnosticKind,
    val message: String,
) {
    val isWarningOnly: Boolean get() = kind == ParamDiagnosticKind.OutOfRange
}

@Immutable
data class ParamResolution<T>(
    val value: T,
    val diagnostic: ParamDiagnostic? = null,
)

/**
 * Validates, resolves, clamps, and interpolates typed parameters against [ParamSpec].
 */
object ParamResolver {

    @Suppress("UNCHECKED_CAST")
    fun <T> resolve(
        spec: ParamSpec<T>,
        raw: JsonElement?,
        colorResolver: (String) -> Color? = ::parseHexColorOrNull,
    ): ParamResolution<T> {
        if (raw == null) return ParamResolution(spec.defaultValue)
        return when (spec) {
            is ParamSpec.FloatParam -> resolveFloat(spec, raw) as ParamResolution<T>
            is ParamSpec.IntParam -> resolveInt(spec, raw) as ParamResolution<T>
            is ParamSpec.BooleanParam -> resolveBoolean(spec, raw) as ParamResolution<T>
            is ParamSpec.ColorParam -> resolveColor(spec, raw, colorResolver) as ParamResolution<T>
            is ParamSpec.ChoiceParam -> resolveChoice(spec, raw) as ParamResolution<T>
            is ParamSpec.StringParam -> resolveString(spec, raw) as ParamResolution<T>
        }
    }

    fun validateMap(
        specs: List<ParamSpec<*>>,
        values: Map<String, JsonElement>,
        colorResolver: (String) -> Color? = ::parseHexColorOrNull,
    ): List<ParamDiagnostic> {
        val byName = specs.associateBy { it.name }
        val diagnostics = mutableListOf<ParamDiagnostic>()
        for ((key, raw) in values) {
            val spec = byName[key]
            if (spec == null) {
                diagnostics += ParamDiagnostic(
                    key = key,
                    kind = ParamDiagnosticKind.UndeclaredKey,
                    message = "Parameter '$key' is not declared.",
                )
                continue
            }
            resolve(spec, raw, colorResolver).diagnostic?.let { diagnostics += it }
        }
        return diagnostics
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> interpolate(
        spec: ParamSpec<T>,
        from: T,
        to: T,
        progress: Float,
    ): T = when (spec) {
        is ParamSpec.FloatParam -> {
            val a = from as Float
            val b = to as Float
            val v = a + (b - a) * progress
            v.coerceIn(spec.range.start, spec.range.endInclusive) as T
        }
        is ParamSpec.IntParam -> {
            val a = from as Int
            val b = to as Int
            val v = (a + (b - a) * progress).roundToInt()
            v.coerceIn(spec.range.first, spec.range.last) as T
        }
        is ParamSpec.ColorParam -> {
            val a = from as Color
            val b = to as Color
            androidx.compose.ui.graphics.lerp(a, b, progress.coerceIn(0f, 1f)) as T
        }
        is ParamSpec.BooleanParam,
        is ParamSpec.ChoiceParam,
        is ParamSpec.StringParam,
        -> if (progress >= 0.5f) to else from
    }

    private fun resolveFloat(spec: ParamSpec.FloatParam, raw: JsonElement): ParamResolution<Float> {
        val prim = raw as? JsonPrimitive
        val num = prim?.takeIf { !it.isString }?.doubleOrNull
        if (num == null || !num.isFinite()) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected number for '${spec.name}', got $raw."),
            )
        }
        val f = num.toFloat()
        if (f < spec.range.start || f > spec.range.endInclusive) {
            return ParamResolution(
                value = f.coerceIn(spec.range.start, spec.range.endInclusive),
                diagnostic = ParamDiagnostic(
                    spec.name,
                    ParamDiagnosticKind.OutOfRange,
                    "Value $f for '${spec.name}' is outside ${spec.range.start}..${spec.range.endInclusive}; clamped.",
                ),
            )
        }
        return ParamResolution(f)
    }

    private fun resolveInt(spec: ParamSpec.IntParam, raw: JsonElement): ParamResolution<Int> {
        val prim = raw as? JsonPrimitive
        val num = prim?.takeIf { !it.isString }?.intOrNull
        if (num == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected integer for '${spec.name}', got $raw."),
            )
        }
        if (num !in spec.range) {
            return ParamResolution(
                value = num.coerceIn(spec.range.first, spec.range.last),
                diagnostic = ParamDiagnostic(
                    spec.name,
                    ParamDiagnosticKind.OutOfRange,
                    "Value $num for '${spec.name}' is outside ${spec.range.first}..${spec.range.last}; clamped.",
                ),
            )
        }
        return ParamResolution(num)
    }

    private fun resolveBoolean(spec: ParamSpec.BooleanParam, raw: JsonElement): ParamResolution<Boolean> {
        val prim = raw as? JsonPrimitive
        val bool = prim?.takeIf { !it.isString }?.booleanOrNull
        if (bool == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected boolean for '${spec.name}', got $raw."),
            )
        }
        return ParamResolution(bool)
    }

    private fun resolveColor(
        spec: ParamSpec.ColorParam,
        raw: JsonElement,
        colorResolver: (String) -> Color?,
    ): ParamResolution<Color> {
        val str = (raw as? JsonPrimitive)?.stringOrNullStrict()
        if (str == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected colour string for '${spec.name}', got $raw."),
            )
        }
        val parsed = colorResolver(str)
        if (parsed == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Invalid colour '$str' for '${spec.name}'."),
            )
        }
        return ParamResolution(parsed)
    }

    private fun resolveChoice(spec: ParamSpec.ChoiceParam, raw: JsonElement): ParamResolution<String> {
        val str = (raw as? JsonPrimitive)?.stringOrNullStrict()
        if (str == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected choice string for '${spec.name}', got $raw."),
            )
        }
        if (str !in spec.choices) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(
                    spec.name,
                    ParamDiagnosticKind.InvalidChoice,
                    "Choice '$str' is not offered for '${spec.name}' (allowed: ${spec.choices.joinToString(", ")}).",
                ),
            )
        }
        return ParamResolution(str)
    }

    private fun resolveString(spec: ParamSpec.StringParam, raw: JsonElement): ParamResolution<String> {
        val str = (raw as? JsonPrimitive)?.stringOrNullStrict()
        if (str == null) {
            return ParamResolution(
                value = spec.defaultValue,
                diagnostic = ParamDiagnostic(spec.name, ParamDiagnosticKind.WrongType, "Expected string for '${spec.name}', got $raw."),
            )
        }
        return ParamResolution(str)
    }

    /** Parses `#RRGGBB` or `#AARRGGBB` sRGB hex colour strings. */
    fun parseHexColorOrNull(raw: String): Color? {
        if (!raw.startsWith('#')) return null
        val hex = raw.substring(1)
        val argb: Long = when (hex.length) {
            6 -> (0xFF000000L or (hex.toLongOrNull(16) ?: return null))
            8 -> hex.toLongOrNull(16) ?: return null
            else -> return null
        }
        return Color(argb)
    }
}

/**
 * Effect execution tier.
 */
enum class EffectTier {
    Layer,
    Path,
    Content,
    Text,
}

/**
 * Static metadata declaration for a registered build or emphasis effect.
 *
 * Used by validation and the pure planner without invoking Compose or rendering.
 */
@Immutable
data class BuildEffectDeclaration(
    val id: String,
    val tier: EffectTier,
    val supportedNodeKinds: Set<NodeKind> = NodeKind.entries.toSet(),
    /** Draws each text piece (`paragraph`/`word`/`character`); see [PieceDelivery] for the full rule. */
    val supportsPieceDelivery: Boolean = false,
    val supportedDirections: Set<String> = emptySet(),
    val args: List<ParamSpec<*>> = emptyList(),
    /** Defaults of number arguments that differ in an exit build, by name. [argsFor] applies them. */
    val exitDefaults: Map<String, Float> = emptyMap(),
    val defaultDurationMs: Int = 500,
    /**
     * Explicit default curve for this effect, or `null` when the effect owns its own built-in
     * Keynote curve(s) (e.g. `fadeMove`'s dual position/alpha curves, `moveIn`, `pop`, `zoomBig`)
     * that must not be overridden unless a curve is authored on the build or phase.
     */
    val defaultCurve: Curve? = null,
    val isEmphasis: Boolean = false,
    /** Names of the [args] that only an emphasis build plays. An enter or exit build ignores them. */
    val emphasisArgs: Set<String> = emptySet(),
    val pieceStartMs: ((index: Int, count: Int, stagger: Stagger?, args: Map<String, JsonElement>) -> Int)? = null,
) {
    /** [args] with the defaults that an exit build uses when [isExit] is set. */
    fun argsFor(isExit: Boolean): List<ParamSpec<*>> =
        if (!isExit || exitDefaults.isEmpty()) {
            args
        } else {
            args.map { spec -> exitDefaults[spec.name]?.let { (spec as? ParamSpec.FloatParam)?.copy(defaultValue = it) } ?: spec }
        }
}

/**
 * True when this effect can carry a whole Magic Move unmatched object in or out
 * (`unmatchedExit` / `unmatchedEnter`): a layer effect that plays on enter and exit builds.
 * Emphasis-only effects (`jiggle`, `pulse`, ...) leave an object as it is on those builds, and
 * `keyboard` needs text, so both keep the fade.
 */
val BuildEffectDeclaration.carriesUnmatchedObjects: Boolean
    get() = tier == EffectTier.Layer && !isEmphasis && id != "keyboard"

/**
 * Registry of build and emphasis effect metadata declarations.
 */
class BuildEffectRegistry(
    declarations: List<BuildEffectDeclaration>,
) {
    private val byId: Map<String, BuildEffectDeclaration> = declarations.associateBy { it.id }

    fun find(id: String): BuildEffectDeclaration? = byId[id]
    val all: List<BuildEffectDeclaration> get() = byId.values.toList()

    operator fun plus(other: BuildEffectRegistry): BuildEffectRegistry =
        BuildEffectRegistry((byId + other.byId).values.toList())

    companion object {
        private val DIRECTIONS_8WAY: Set<String> = setOf(
            "left", "right", "up", "down",
            "upLeft", "upRight", "downLeft", "downRight",
        )
        private val DIRECTIONS_IRIS: Set<String> = setOf("in", "out")
        private val DIRECTIONS_LINE_DRAW: Set<String> = setOf(
            "startToEnd", "endToStart", "fromCenter", "clockwise", "counterClockwise",
        )

        /** Seeded deterministic keyboard per-keystroke offset. */
        internal fun keyboardPieceStartMs(
            index: Int,
            count: Int,
            stagger: Stagger?,
            args: Map<String, JsonElement>,
        ): Int {
            if (index <= 0 || count <= 1) return 0
            val charsPerSec = (args["charsPerSec"] as? JsonPrimitive)
                ?.takeIf { !it.isString }?.doubleOrNull?.coerceIn(1.0, 120.0) ?: 22.0
            val seed = (args["seed"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: 1
            val baseStepMs = stagger?.ms?.takeIf { it > 0 }?.toDouble() ?: (1000.0 / charsPerSec)
            var elapsed = 0.0
            for (k in 1..index) {
                // Deterministic splitmix-style hash in [-0.25, +0.25] of baseStepMs.
                var x = (seed.toLong() * 0x9E3779B97F4A7C15UL.toLong()) xor (k.toLong() * 0xBF58476D1CE4E5B9UL.toLong())
                x = (x xor (x ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
                x = (x xor (x ushr 27)) * 0x94D049BB133111EBUL.toLong()
                x = x xor (x ushr 31)
                val unit = ((x ushr 40).toDouble() / (1L shl 24).toDouble()) // [0, 1)
                val jitter = (unit - 0.5) * 0.5 // [-0.25, +0.25)
                elapsed += (baseStepMs * (1.0 + jitter)).coerceAtLeast(1.0)
            }
            return elapsed.roundToInt()
        }

        /** Complete Keynote-style build and emphasis effect declaration catalog. */
        val Standard: BuildEffectRegistry = BuildEffectRegistry(
            listOf(
                BuildEffectDeclaration(
                    id = "appear",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    defaultDurationMs = 0,
                ),
                BuildEffectDeclaration(
                    id = "dissolve",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    defaultDurationMs = 500,
                ),
                BuildEffectDeclaration(
                    id = "fadeMove",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    supportedDirections = DIRECTIONS_8WAY,
                    args = listOf(
                        ParamSpec.FloatParam("distance", label = "Distance", defaultValue = 96f, range = 0f..1920f, unit = "px"),
                    ),
                    defaultDurationMs = 600,
                ),
                BuildEffectDeclaration(
                    id = "moveIn",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    supportedDirections = DIRECTIONS_8WAY,
                    args = listOf(
                        ParamSpec.BooleanParam("bounce", label = "Bounce", defaultValue = false),
                    ),
                    defaultDurationMs = 650,
                ),
                BuildEffectDeclaration(
                    id = "wipe",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    supportedDirections = DIRECTIONS_8WAY,
                    defaultDurationMs = 600,
                ),
                BuildEffectDeclaration(
                    id = "iris",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    supportedDirections = DIRECTIONS_IRIS,
                    args = listOf(
                        ParamSpec.FloatParam("centerX", label = "Center X", defaultValue = 0.5f, range = 0f..1f),
                        ParamSpec.FloatParam("centerY", label = "Center Y", defaultValue = 0.5f, range = 0f..1f),
                    ),
                    defaultDurationMs = 600,
                ),
                BuildEffectDeclaration(
                    id = "zoom",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    args = listOf(
                        ParamSpec.FloatParam("fromScale", label = "Start scale", defaultValue = 0.01f, range = 0.01f..20f),
                        ParamSpec.FloatParam("toScale", label = "End scale", defaultValue = 1f, range = 0.01f..20f),
                        ParamSpec.FloatParam("scaleDelay", label = "Scale delay", defaultValue = 0f, range = 0f..0.85f, step = 0.01f),
                        ParamSpec.ChoiceParam("axis", label = "Axis", defaultValue = "both", choices = listOf("both", "x", "y")),
                        ParamSpec.FloatParam("originX", label = "Origin X", defaultValue = 0.5f, range = 0f..1f, step = 0.01f),
                        ParamSpec.FloatParam("originY", label = "Origin Y", defaultValue = 0.5f, range = 0f..1f, step = 0.01f),
                        ParamSpec.FloatParam("fadeWindow", label = "Fade window", defaultValue = 1f, range = 0.01f..1f, step = 0.01f),
                    ),
                    exitDefaults = mapOf("fromScale" to 1f, "toScale" to 0.01f),
                    defaultDurationMs = 500,
                ),
                BuildEffectDeclaration(
                    id = "pop",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    args = listOf(
                        ParamSpec.FloatParam("initialScale", label = "Start scale", defaultValue = 0.25f, range = 0.01f..0.99f, step = 0.01f),
                        ParamSpec.FloatParam("overshootScale", label = "Overshoot", defaultValue = 1.12f, range = 1f..2.5f, step = 0.01f),
                    ),
                    defaultDurationMs = 450,
                ),
                BuildEffectDeclaration(
                    id = "blur",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    args = listOf(
                        ParamSpec.FloatParam("radius", label = "Blur radius", defaultValue = 64f, range = 0f..200f, unit = "px"),
                    ),
                    defaultDurationMs = 500,
                ),
                BuildEffectDeclaration(
                    id = "fromDarkness",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    defaultDurationMs = 700,
                ),
                BuildEffectDeclaration(
                    id = "keyboard",
                    tier = EffectTier.Text,
                    supportedNodeKinds = setOf(NodeKind.Text),
                    supportsPieceDelivery = true,
                    args = listOf(
                        ParamSpec.IntParam("seed", label = "Seed", defaultValue = 1, range = Int.MIN_VALUE..Int.MAX_VALUE),
                        ParamSpec.BooleanParam("caret", label = "Caret", defaultValue = true),
                        ParamSpec.FloatParam("charsPerSec", label = "Typing speed", defaultValue = 22f, range = 1f..120f, unit = "/s"),
                    ),
                    defaultDurationMs = 50,
                    pieceStartMs = ::keyboardPieceStartMs,
                ),
                BuildEffectDeclaration(
                    id = "lineDraw",
                    tier = EffectTier.Path,
                    supportedNodeKinds = setOf(NodeKind.Shape, NodeKind.Connector),
                    supportedDirections = DIRECTIONS_LINE_DRAW,
                    args = listOf(
                        ParamSpec.BooleanParam("includeEndpoints", label = "Include endpoints", defaultValue = true),
                    ),
                    defaultDurationMs = 800,
                ),
                // A mark's pen: `draw` reveals it along the reading direction, line by line, at one
                // pen speed; `erase` un-draws it the same way. Only marks have a pen.
                BuildEffectDeclaration(
                    id = MarkStyles.DRAW_EFFECT,
                    tier = EffectTier.Path,
                    supportedNodeKinds = setOf(NodeKind.Mark),
                    supportedDirections = MarkStyles.DIRECTIONS,
                    defaultDurationMs = 600,
                    defaultCurve = Curve.Linear,
                ),
                BuildEffectDeclaration(
                    id = MarkStyles.ERASE_EFFECT,
                    tier = EffectTier.Path,
                    supportedNodeKinds = setOf(NodeKind.Mark),
                    supportedDirections = MarkStyles.DIRECTIONS,
                    defaultDurationMs = 500,
                    defaultCurve = Curve.Linear,
                ),
                BuildEffectDeclaration(
                    id = "trace",
                    tier = EffectTier.Content,
                    supportedDirections = DIRECTIONS_8WAY,
                    defaultDurationMs = 1000,
                ),
                BuildEffectDeclaration(
                    id = "sparkle",
                    tier = EffectTier.Content,
                    supportedDirections = DIRECTIONS_8WAY,
                    defaultDurationMs = 900,
                ),
                BuildEffectDeclaration(
                    id = "shimmer",
                    tier = EffectTier.Content,
                    defaultDurationMs = 900,
                ),
                // Glass loupes only (lint flags them on a callout loupe): the lens itself rises out
                // of, or sinks back into, the slide.
                BuildEffectDeclaration(
                    id = LoupeGlass.EMERGE,
                    tier = EffectTier.Content,
                    supportedNodeKinds = setOf(NodeKind.Loupe),
                    defaultDurationMs = 900,
                ),
                BuildEffectDeclaration(
                    id = LoupeGlass.MELT,
                    tier = EffectTier.Content,
                    supportedNodeKinds = setOf(NodeKind.Loupe),
                    defaultDurationMs = 800,
                ),
                BuildEffectDeclaration(
                    id = "jiggle",
                    tier = EffectTier.Layer,
                    supportsPieceDelivery = true,
                    isEmphasis = true,
                    args = listOf(
                        ParamSpec.FloatParam("amplitude", label = "Amplitude", defaultValue = 4.5f, range = 0f..90f, unit = "°"),
                        ParamSpec.IntParam("cycles", label = "Cycles", defaultValue = 4, range = 1..20),
                    ),
                    defaultDurationMs = 500,
                ),
            ) + MotionPresetDeclarations.all + EmphasisPresetDeclarations.SHEEN_DECLARATION,
        )
    }
}
