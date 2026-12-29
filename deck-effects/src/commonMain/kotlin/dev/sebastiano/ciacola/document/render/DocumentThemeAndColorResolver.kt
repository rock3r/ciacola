package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.ColorLiterals
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientType
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ThemeColorTokens
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.WipeShape
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.isLightThemePreset
import dev.sebastiano.ciacola.document.resolveDeckCodeScheme
import dev.sebastiano.ciacola.document.resolveTransitionDirection
import dev.sebastiano.ciacola.effects.loupeClipBoundary
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectDirection8
import dev.sebastiano.ciacola.effects.v2.IrisDirection
import dev.sebastiano.ciacola.effects.v2.KeynoteCurves
import dev.sebastiano.ciacola.effects.v2.MaskShape
import dev.sebastiano.ciacola.effects.v2.MotionPresets
import dev.sebastiano.ciacola.effects.v2.SlideTransitionV2
import dev.sebastiano.ciacola.theme.DeckCodePalette
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.theme.SlidePalette
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Resolves the active [DeckThemeSpec] from [document] using [themeName] or `document.defaultTheme`. */
fun resolveActiveThemeSpec(
    document: DeckDocument,
    themeName: String? = null,
): DeckThemeSpec? {
    val effectiveName = themeName ?: document.defaultTheme
    return effectiveName?.let { document.themes[it] } ?: document.themes.values.firstOrNull()
}

/**
 * Resolves the effective [TransitionSpec] for [slide], honoring `slide.transition`, then the
 * active theme's `motion.transition`, defaulting to [TransitionSpec] (`dissolve`).
 */
fun effectiveSlideTransition(
    slide: SlideSpec,
    activeThemeSpec: DeckThemeSpec?,
): TransitionSpec = slide.transition ?: activeThemeSpec?.motion?.transition ?: TransitionSpec()

/**
 * Resolves the active [DeckTheme] from a [DeckDocument] and [themeName] (preset + code scheme +
 * color overrides).
 */
fun resolveDeckTheme(
    document: DeckDocument,
    themeName: String? = null,
): DeckTheme {
    val spec = resolveActiveThemeSpec(document, themeName)
    val base = if (isLightThemePreset(spec?.preset)) {
        DeckThemes.keynoteLight()
    } else {
        DeckThemes.stageDark()
    }
    if (spec == null) return base

    val effectiveScheme = resolveDeckCodeScheme(spec, isLight = base.isLight)
    val schemePalette = DeckCodePalette.fromScheme(effectiveScheme)
    val baseWithScheme = if (schemePalette != base.colors.code) {
        base.copy(colors = base.colors.copy(code = schemePalette))
    } else {
        base
    }
    if (spec.colors.isEmpty()) return baseWithScheme

    val resolver = DocumentColorResolver(
        themeSpec = spec,
        baseTheme = baseWithScheme,
        slidePaletteSpec = null,
    )
    val c = baseWithScheme.colors
    val overriddenCode = c.code.copy(
        background = resolver.resolveToken("codeBackground") ?: resolver.resolveToken("code.background") ?: c.code.background,
        foreground = resolver.resolveToken("codeForeground") ?: resolver.resolveToken("code.foreground") ?: c.code.foreground,
        keyword = resolver.resolveToken("code.keyword") ?: c.code.keyword,
        string = resolver.resolveToken("code.string") ?: c.code.string,
        comment = resolver.resolveToken("code.comment") ?: c.code.comment,
        number = resolver.resolveToken("code.number") ?: c.code.number,
        type = resolver.resolveToken("code.type") ?: c.code.type,
        functionDeclaration = resolver.resolveToken("code.functionDeclaration") ?: c.code.functionDeclaration,
        functionCall = resolver.resolveToken("code.functionCall") ?: c.code.functionCall,
        property = resolver.resolveToken("code.property") ?: c.code.property,
        annotation = resolver.resolveToken("code.annotation") ?: c.code.annotation,
        punctuation = resolver.resolveToken("code.punctuation") ?: c.code.punctuation,
        invalid = resolver.resolveToken("code.invalid") ?: c.code.invalid,
        constant = resolver.resolveToken("code.constant") ?: c.code.constant,
        attribute = resolver.resolveToken("code.attribute") ?: c.code.attribute,
        tag = resolver.resolveToken("code.tag") ?: c.code.tag,
        operator = resolver.resolveToken("code.operator") ?: c.code.operator,
        preprocessor = resolver.resolveToken("code.preprocessor") ?: c.code.preprocessor,
    )
    val overridden = c.copy(
        background = resolver.resolveToken("canvas") ?: resolver.resolveToken("background") ?: c.background,
        surface = resolver.resolveToken("surface") ?: c.surface,
        elevatedSurface = resolver.resolveToken("elevatedSurface") ?: c.elevatedSurface,
        border = resolver.resolveToken("border") ?: c.border,
        chipBackground = resolver.resolveToken("chipBackground") ?: c.chipBackground,
        foreground = resolver.resolveToken("ink") ?: resolver.resolveToken("foreground") ?: c.foreground,
        muted = resolver.resolveToken("mutedInk") ?: resolver.resolveToken("muted") ?: c.muted,
        subtle = resolver.resolveToken("subtle") ?: c.subtle,
        accent = resolver.resolveToken("accent") ?: c.accent,
        secondary = resolver.resolveToken("secondary") ?: c.secondary,
        positive = resolver.resolveToken("positive") ?: c.positive,
        warning = resolver.resolveToken("warning") ?: c.warning,
        danger = resolver.resolveToken("danger") ?: c.danger,
        onAccent = resolver.resolveToken("onAccent") ?: c.onAccent,
        code = overriddenCode,
    )
    return baseWithScheme.copy(colors = overridden)
}

/**
 * Single-step color & token resolver implementing `node -> slide palette -> active theme`.
 */
@Immutable
data class DocumentColorResolver(
    val themeSpec: DeckThemeSpec?,
    val baseTheme: DeckTheme,
    val slidePaletteSpec: SlidePaletteSpec? = null,
    /** Platform font resolver (see [rememberDocumentFontResolverHandle]) used for variable font axis defaults. */
    val fontResolverHandle: Any? = null,
) {
    /**
     * The coordinate [text] renders axis [tag] at when its own `axes` leave the tag out, as the
     * text renderer resolves it: `wght` from the text's own weight, then the theme role's axes, then
     * `wght` from the role's weight, then the font's default. `null` when none of these is known.
     */
    fun implicitAxisCoordinate(text: TextPayload, tag: String): Double? {
        val role = themeSpec?.typography?.forStyle(text.style)
        if (tag == FontAxes.WEIGHT) text.weight?.let { return it.toDouble() }
        role?.axes?.get(tag)?.let { return it }
        if (tag == FontAxes.WEIGHT) {
            val weight = role?.weight ?: baseTheme.typography.roleStyle(text.style).fontWeight?.weight
            if (weight != null) return weight.toDouble()
        }
        val family = text.font ?: role?.font
        return documentFontAxisDefaults(fontResolverHandle, family, text.italic ?: role?.italic ?: false)[tag]
    }

    /** Resolves a literal color (`#RGB`, `#RRGGBB`, `#AARRGGBB`, `rgba(...)`) or semantic token. */
    fun resolve(spec: String?, fallback: Color = Color.Unspecified): Color {
        if (spec.isNullOrBlank()) return fallback
        val trimmed = spec.trim()
        parseLiteralColor(trimmed)?.let { return it }
        resolveToken(trimmed)?.let { return it }
        return fallback
    }

    /** Resolves [spec], returning `null` if unknown or blank. */
    fun resolveOrNull(spec: String?): Color? {
        val c = resolve(spec, fallback = Color.Unspecified)
        return if (c == Color.Unspecified) null else c
    }

    /** Resolves a semantic palette/theme color token (with single-hop indirection). */
    fun resolveToken(token: String, depth: Int = 0): Color? {
        if (depth > 3) return null
        val key = ThemeColorTokens.key(token)

        // 1. Slide palette override
        val paletteRaw: String? = when (key) {
            "canvas", "background" -> slidePaletteSpec?.canvas
            "ink", "foreground" -> slidePaletteSpec?.ink
            "mutedInk", "muted" -> slidePaletteSpec?.mutedInk
            "accent" -> slidePaletteSpec?.accent
            "surface" -> slidePaletteSpec?.surface
            "border" -> slidePaletteSpec?.border
            else -> null
        }
        if (paletteRaw != null) {
            // A palette value that names nothing, or only itself through other tokens, leaves the theme's colour.
            (parseLiteralColor(paletteRaw) ?: resolveToken(paletteRaw, depth + 1))?.let { return it }
        }

        // 2. Document theme color map override
        val themeCandidates: List<String> = when (key) {
            "codeBackground", "code.background" -> listOf("codeBackground", "code.background")
            "codeForeground", "code.foreground" -> listOf("codeForeground", "code.foreground")
            "code.functionCall", "code.function" -> listOf("code.functionCall", "code.function")
            "background" -> listOf("background", "canvas")
            "canvas" -> listOf("canvas", "background")
            "foreground" -> listOf("foreground", "ink")
            "ink" -> listOf("ink", "foreground")
            "muted" -> listOf("muted", "mutedInk")
            "mutedInk" -> listOf("mutedInk", "muted")
            else -> listOf(key)
        }
        for (candidateKey in themeCandidates) {
            val themeRaw = themeSpec?.colors?.get(candidateKey) ?: continue
            val resolved = parseLiteralColor(themeRaw) ?: resolveToken(themeRaw, depth + 1)
            if (resolved != null) return resolved
        }

        // 3. Base Kotlin theme preset
        val c = baseTheme.colors
        return when (key) {
            "canvas", "background" -> c.background
            "ink", "foreground" -> c.foreground
            "mutedInk", "muted" -> c.muted
            "subtle" -> c.subtle
            "accent" -> c.accent
            "secondary" -> c.secondary
            "positive" -> c.positive
            "warning" -> c.warning
            "danger" -> c.danger
            "surface" -> c.surface
            "elevatedSurface" -> c.elevatedSurface
            "border" -> c.border
            "chipBackground" -> c.chipBackground
            "onAccent" -> c.onAccent
            "codeBackground", "code.background" -> c.code.background
            "codeForeground", "code.foreground" -> c.code.foreground
            "code.keyword" -> c.code.keyword
            "code.string" -> c.code.string
            "code.comment" -> c.code.comment
            "code.number" -> c.code.number
            "code.type" -> c.code.type
            "code.functionDeclaration" -> c.code.functionDeclaration
            "code.functionCall", "code.function" -> c.code.functionCall
            "code.property" -> c.code.property
            "code.annotation" -> c.code.annotation
            "code.punctuation" -> c.code.punctuation
            "code.invalid" -> c.code.invalid
            "code.constant" -> c.code.constant
            "code.attribute" -> c.code.attribute
            "code.tag" -> c.code.tag
            "code.operator" -> c.code.operator
            "code.preprocessor" -> c.code.preprocessor
            "transparent" -> Color.Transparent
            "black" -> Color.Black
            "white" -> Color.White
            else -> null
        }
    }
}

/** Resolves a [SlidePalette] for [slide] if it declares a named palette. */
fun resolveSlidePalette(
    slide: SlideSpec,
    document: DeckDocument,
    colorResolver: DocumentColorResolver,
): SlidePalette? {
    val spec = slide.palette?.let { document.palettes[it] } ?: return null
    val base = colorResolver.baseTheme.colors
    // By token, as fills and text read them, so a slot whose value leads back to itself gets one colour everywhere.
    return SlidePalette(
        canvas = colorResolver.resolve("canvas", base.background),
        ink = spec.ink?.let { colorResolver.resolve("ink", base.foreground) },
        mutedInk = spec.mutedInk?.let { colorResolver.resolve("mutedInk", base.muted) },
        accent = spec.accent?.let { colorResolver.resolve("accent", base.accent) },
    )
}

/**
 * Returns the provably solid background [Color] of [slide], or `null` when the slide background is
 * a gradient or image.
 */
fun resolveEffectiveSolidBackground(
    slide: SlideSpec,
    colorResolver: DocumentColorResolver,
): Color? = when (val bg = slide.background) {
    null -> colorResolver.resolve("canvas", colorResolver.baseTheme.colors.background)
    is Fill.Solid -> colorResolver.resolveOrNull(bg.color) ?: colorResolver.baseTheme.colors.background
    is Fill.Gradient, is Fill.Image -> null
}

/** Parses `#RGB`, `#ARGB`, `#RRGGBB`, `#AARRGGBB`, `rgb(...)`, or `rgba(...)` color literals. */
fun parseLiteralColor(raw: String): Color? = ColorLiterals.parse(raw)

/**
 * Converts a document [Curve] into a v2 [CurveV2]. A deck with an unknown preset name still loads, with a
 * lint error, so that name plays as linear here too, as it does in `CurveEvaluator`.
 */
fun Curve.toCurveV2(): CurveV2 = when (this) {
    is Curve.Preset -> if (KeynoteCurves.byName(name) != null) CurveV2.Preset(name) else CurveV2.Linear
    is Curve.Bezier -> CurveV2.Bezier(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
    is Curve.Spring -> CurveV2.Spring(damping = damping.toFloat(), stiffness = stiffness.toFloat())
}

/** Converts a document [TransitionSpec] into a v2 [SlideTransitionV2]. */
fun TransitionSpec.toSlideTransitionV2(
    colorResolver: DocumentColorResolver,
    themeMotion: ThemeMotionDefaults? = null,
    /**
     * For `zoom`: the via node's thumbnail rect on the hub, in stage coordinates. `null` or empty
     * with a `via` dissolves; `null` without one zooms through the middle of the stage.
     */
    zoomRect: androidx.compose.ui.geometry.Rect? = null,
): SlideTransitionV2 {
    val effectiveCurve = (curve ?: themeMotion?.curve)?.toCurveV2()
    return when (type) {
        TransitionType.None -> SlideTransitionV2.None
        TransitionType.Dissolve -> SlideTransitionV2.Dissolve(
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.Push -> SlideTransitionV2.Push(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.RightToLeft,
            curve = effectiveCurve ?: CurveV2.Preset("push"),
        )
        TransitionType.Slide -> SlideTransitionV2.Slide(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.RightToLeft,
            curve = effectiveCurve ?: CurveV2.Preset("slide"),
        )
        TransitionType.Reveal -> SlideTransitionV2.Reveal(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.RightToLeft,
            curve = effectiveCurve ?: CurveV2.Preset("reveal"),
        )
        TransitionType.Wipe -> SlideTransitionV2.Wipe(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.LeftToRight,
            curve = effectiveCurve ?: CurveV2.EaseInOut,
            shape = when (shape) {
                null, WipeShape.Edge -> null
                WipeShape.Circle -> MaskShape.Circle
                WipeShape.Diamond -> MaskShape.Diamond
                WipeShape.Plus -> MaskShape.Plus
                WipeShape.Bars -> MaskShape.Bars
            },
            center = center?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: Offset(0.5f, 0.5f),
            count = (count ?: 8).coerceIn(2, 40),
        )
        // A `via` that names no usable thumbnail, or one with an empty frame, dissolves (lint
        // ZOOM_VIA_UNKNOWN). Without any `via`, the zoom flies through a centred rect instead (an
        // empty SlideTransitionV2.Zoom.rect), so a plain zoom still reads as a zoom.
        TransitionType.Zoom -> if (via != null && (zoomRect == null || zoomRect.width <= 0f || zoomRect.height <= 0f)) {
            SlideTransitionV2.Dissolve(curve = effectiveCurve ?: CurveV2.EaseInOut)
        } else {
            SlideTransitionV2.Zoom(
                rect = zoomRect ?: androidx.compose.ui.geometry.Rect.Zero,
                outward = direction?.trim().equals("out", ignoreCase = true),
                curve = effectiveCurve ?: CurveV2.EaseInOut,
            )
        }
        TransitionType.Flip -> SlideTransitionV2.Flip(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.RightToLeft,
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.Cube -> SlideTransitionV2.Cube(
            direction = direction?.let { EffectDirection8.parse(it) } ?: EffectDirection8.RightToLeft,
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.Scale -> SlideTransitionV2.Scale(
            outward = direction?.trim().equals("out", ignoreCase = true),
            center = center?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: Offset(0.5f, 0.5f),
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.Split -> {
            // The name that Studio shows for this direction, whatever its spelling in the document.
            val name = resolveTransitionDirection(type, direction)?.first.orEmpty()
            SlideTransitionV2.Split(
                vertical = !name.startsWith("horizontal"),
                outward = !name.endsWith("In"),
                curve = effectiveCurve ?: CurveV2.EaseInOut,
            )
        }
        TransitionType.Iris -> SlideTransitionV2.Iris(
            direction = direction?.let { IrisDirection.parse(it) } ?: IrisDirection.In,
            center = center?.let { Offset(it.x.toFloat(), it.y.toFloat()) } ?: Offset(0.5f, 0.5f),
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.FadeThroughColor -> SlideTransitionV2.FadeThroughColor(
            color = colorResolver.resolve(color, Color.Black),
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
        TransitionType.MagicMove -> SlideTransitionV2.MagicMove(
            curve = effectiveCurve ?: CurveV2.EaseInOut,
        )
    }
}

/**
 * Converts JSON `args` + optional `direction` from a document build into [EffectArgs] suitable for
 * `BuildEffects.evaluateLayer` / `evaluatePath` / `applyContentEffect`.
 */
fun buildEffectArgs(
    rawArgs: Map<String, JsonElement>,
    direction: String?,
    colorResolver: DocumentColorResolver,
    channels: Map<String, MotionChannelSpec> = emptyMap(),
): EffectArgs {
    if (rawArgs.isEmpty() && direction == null && channels.isEmpty()) return EffectArgs.Empty
    val out = LinkedHashMap<String, Any>(rawArgs.size + 3)
    if (direction != null) {
        out["direction"] = direction
    }
    if (channels.isNotEmpty()) {
        out[MotionPresets.CHANNELS_ARG] = channels
    }
    for ((key, value) in rawArgs) {
        val converted: Any? = when (value) {
            is JsonPrimitive -> when {
                value.isString -> {
                    val str = value.content
                    if (key.contains("color", ignoreCase = true) || key == "caretColor") {
                        colorResolver.resolveOrNull(str) ?: str
                    } else {
                        str
                    }
                }
                value.booleanOrNull != null -> value.booleanOrNull
                value.intOrNull != null -> value.intOrNull
                value.longOrNull != null -> value.longOrNull
                value.floatOrNull != null -> value.floatOrNull
                value.doubleOrNull != null -> value.doubleOrNull
                else -> value.contentOrNull
            }
            is JsonObject -> {
                val x = value["x"]?.let { (it as? JsonPrimitive)?.floatOrNull }
                val y = value["y"]?.let { (it as? JsonPrimitive)?.floatOrNull }
                if (x != null && y != null) {
                    Offset(x, y)
                } else {
                    value.toString()
                }
            }
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.floatOrNull }
        }
        if (converted != null) {
            out[key] = converted
            // Document schema allows `caret: true/false` on `keyboard`; LayerEffects reads `showCaret`.
            if (key == "caret" && converted is Boolean) {
                out["showCaret"] = converted
            }
            // Document schema declares `amplitude` (deg) on `jiggle`; LayerEffects reads `maxAngleDeg`.
            if (key == "amplitude" && converted is Number && "maxAngleDeg" !in out) {
                out["maxAngleDeg"] = converted.toFloat()
            }
        }
    }
    // Document schema allows `centerX` / `centerY` on `iris`; LayerEffects reads `center: Offset`.
    if ("center" !in out && ("centerX" in out || "centerY" in out)) {
        val cx = (out["centerX"] as? Number)?.toFloat() ?: 0.5f
        val cy = (out["centerY"] as? Number)?.toFloat() ?: 0.5f
        out["center"] = Offset(cx, cy)
    }
    return EffectArgs(out)
}

/**
 * `colorPulse` without a `color` arg tints towards the slide's accent, and a `depthStack` without
 * `nearColor` ramps its default copies towards it. The glyph presets take their theme colours from
 * [withThemeGlyphColors].
 */
internal fun EffectArgs.withThemeTint(effectId: String, colorResolver: DocumentColorResolver): EffectArgs {
    if (effectId in TextGlyphPresetDeclarations.ids) return withThemeGlyphColors(effectId, colorResolver)
    val key = when (effectId) {
        MotionPresetDeclarations.COLOR_PULSE -> "color"
        EmphasisPresetDeclarations.COLOR_SWEEP -> "color"
        MotionPresetDeclarations.DEPTH_STACK -> "nearColor"
        else -> return this
    }
    if (values[key] is Color) return this
    val accent = colorResolver.resolveOrNull("accent") ?: return this
    return EffectArgs(values + (key to accent))
}

/** The angle of a linear gradient that sets none: from top to bottom. */
internal const val DEFAULT_GRADIENT_ANGLE: Double = 180.0

/** Converts a [GradientSpec] into a Compose [Brush] sized to [size]. */
fun GradientSpec.toComposeBrush(
    size: Size,
    colorResolver: DocumentColorResolver,
): Brush {
    val colorStops = stops.sortedBy { it.at }.map { stop ->
        stop.at.toFloat().coerceIn(0f, 1f) to colorResolver.resolve(stop.color, Color.Transparent)
    }.toTypedArray()

    if (colorStops.isEmpty()) {
        return Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
    }

    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    return when (type) {
        GradientType.Linear -> {
            // CSS/Keynote linear gradient angle: 0° = bottom-to-top, 90° = left-to-right, 180° = top-to-bottom.
            val angleDeg = angle ?: DEFAULT_GRADIENT_ANGLE
            val rad = angleDeg * PI / 180.0
            val dx = sin(rad).toFloat()
            val dy = -cos(rad).toFloat()
            val halfSpan = (abs(w * dx) + abs(h * dy)) / 2f
            val cx = w / 2f
            val cy = h / 2f
            Brush.linearGradient(
                colorStops = colorStops,
                start = Offset(cx - dx * halfSpan, cy - dy * halfSpan),
                end = Offset(cx + dx * halfSpan, cy + dy * halfSpan),
            )
        }
        GradientType.Radial -> {
            val cx = ((center?.x ?: 0.5).toFloat()) * w
            val cy = ((center?.y ?: 0.5).toFloat()) * h
            val rad = radius
            val r = if (rad != null) {
                (rad.toFloat() * maxOf(w, h)).coerceAtLeast(1f)
            } else {
                (hypot(w.toDouble(), h.toDouble()).toFloat() / 2f).coerceAtLeast(1f)
            }
            Brush.radialGradient(
                colorStops = colorStops,
                center = Offset(cx, cy),
                radius = r,
            )
        }
    }
}

/** Parses a stroke cap string (`butt`, `round`, `square`), defaulting to [StrokeCap.Round]. */
fun parseStrokeCap(cap: String?): StrokeCap = when (cap?.lowercase()) {
    "butt" -> StrokeCap.Butt
    "square" -> StrokeCap.Square
    else -> StrokeCap.Round
}

/** The longest dash or gap in stage units. Skia refuses a dash list whose total length is not finite. */
private const val MAX_DASH_LENGTH = 1_000_000f

/**
 * Builds a [PathEffect.dashPathEffect], preserving crisp circular dots (`>= 0.01f`) under [StrokeCap.Round].
 *
 * Skia takes only an even number of lengths (dash, gap, dash, gap) and Skiko throws on any other list. As
 * in SVG, an odd list is therefore used twice: `[12, 6, 2]` draws as `[12, 6, 2, 12, 6, 2]`.
 */
fun buildDashPathEffect(dash: List<Double>?, cap: StrokeCap, phase: Float = 0f): PathEffect? =
    dash?.takeIf { it.isNotEmpty() }?.let { d ->
        val intervals = FloatArray(if (d.size % 2 == 0) d.size else d.size * 2) { i ->
            val minLen = if (i % 2 == 0 && cap == StrokeCap.Round) 0.01f else 0.5f
            d[i % d.size].toFloat().coerceIn(minLen, MAX_DASH_LENGTH)
        }
        PathEffect.dashPathEffect(intervals, phase)
    }

/** Parses a stroke join string (`miter`, `round`, `bevel`). */
fun parseStrokeJoin(join: String?): StrokeJoin = when (join?.lowercase()) {
    "miter" -> StrokeJoin.Miter
    "bevel" -> StrokeJoin.Bevel
    else -> StrokeJoin.Round
}

/** Converts a [StrokeSpec] into a Compose [Stroke] in stage pixel coordinates. */
fun StrokeSpec.toComposeStroke(density: Density): Stroke {
    val pxWidth = width.toFloat().coerceAtLeast(0f)
    val resolvedCap = parseStrokeCap(cap)
    val pathEffect = buildDashPathEffect(dash, resolvedCap)
    return Stroke(
        width = pxWidth,
        cap = resolvedCap,
        join = parseStrokeJoin(join),
        pathEffect = pathEffect,
    )
}

/**
 * Draws a [Fill] (solid or gradient) over the full [DrawScope] rect with optional corner radius.
 * Note: [Fill.Image] is rendered via [DocumentFillBackgroundBox].
 */
fun DrawScope.drawDocumentFill(
    fill: Fill,
    colorResolver: DocumentColorResolver,
    cornerRadiusPx: Float = 0f,
    alpha: Float = 1f,
) {
    when (fill) {
        is Fill.Solid -> {
            val c = colorResolver.resolve(fill.color, Color.Transparent)
            if (c.alpha <= 0f) return
            if (cornerRadiusPx > 0f) {
                drawRoundRect(
                    color = c,
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    alpha = alpha,
                )
            } else {
                drawRect(color = c, alpha = alpha)
            }
        }
        is Fill.Gradient -> {
            val brush = fill.gradient.toComposeBrush(size, colorResolver)
            drawDithered(brush, alpha) { canvas, paint ->
                if (cornerRadiusPx > 0f) {
                    canvas.drawRoundRect(0f, 0f, size.width, size.height, cornerRadiusPx, cornerRadiusPx, paint)
                } else {
                    canvas.drawRect(0f, 0f, size.width, size.height, paint)
                }
            }
        }
        is Fill.Image -> Unit
    }
}

/** Renders a slide or container background [Fill] (solid, linear/radial gradient, or image). */
@Composable
fun DocumentFillBackgroundBox(
    fill: Fill?,
    fallbackColor: Color,
    colorResolver: DocumentColorResolver,
    deckId: String,
    assetsRootDir: String?,
    modifier: Modifier = Modifier,
) {
    when (fill) {
        null -> Box(modifier = modifier.fillMaxSize().background(fallbackColor))
        is Fill.Solid -> {
            val c = colorResolver.resolve(fill.color, fallbackColor)
            Box(modifier = modifier.fillMaxSize().background(c))
        }
        is Fill.Gradient -> {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawDocumentFill(fill, colorResolver)
                    },
            )
        }
        is Fill.Image -> {
            Box(modifier = modifier.fillMaxSize().background(fallbackColor)) {
                DocumentImageFillView(
                    deckId = deckId,
                    src = fill.image.src,
                    fit = fill.image.fit ?: "cover",
                    tint = fill.image.tint?.let { colorResolver.resolveOrNull(it) },
                    assetsRootDir = assetsRootDir,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * Applies a [SurfaceSpec] (clip, fill, border stroke) as a [Modifier] for solid/gradient fills.
 * Image fills on surfaces are drawn inside [DocumentSurfaceBox].
 */
fun Modifier.applyDocumentSurfaceChrome(
    surface: SurfaceSpec?,
    colorResolver: DocumentColorResolver,
    density: Density,
    clipToShape: Boolean = true,
): Modifier {
    if (surface == null) return this
    return applyDocumentSurfaceChrome(
        surface = surface,
        colorResolver = colorResolver,
        density = density,
        clipToShapeProvider = if (clipToShape) null else ({ false }),
        eagerClipToShape = clipToShape,
    )
}

/**
 * Deferred [applyDocumentSurfaceChrome] evaluating [clipToShapeProvider] inside `graphicsLayer`
 * so changing clip state (e.g. during text morphs) never forces recomposition.
 */
fun Modifier.applyDocumentSurfaceChrome(
    surface: SurfaceSpec?,
    colorResolver: DocumentColorResolver,
    density: Density,
    clipToShapeProvider: (() -> Boolean)?,
    eagerClipToShape: Boolean = true,
): Modifier {
    if (surface == null) return this
    // A negative radius counts as 0: drawing a border with a negative corner throws.
    val radiusDp = (surface.cornerRadius ?: 0.0).coerceAtLeast(0.0).toStageDp(density)
    val shape: Shape = RoundedCornerShape(radiusDp)
    val fill = surface.fill
    val stroke = surface.stroke

    var mod = this
    if (fill != null && fill !is Fill.Image) {
        val radiusPx = (surface.cornerRadius ?: 0.0).toFloat().coerceAtLeast(0f)
        mod = mod.drawBehind {
            drawDocumentFill(fill, colorResolver, cornerRadiusPx = radiusPx)
        }
    }
    if (stroke != null && stroke.width > 0.0) {
        val strokeColor = colorResolver.resolve(stroke.color, Color.Transparent)
        if (strokeColor.alpha > 0f) {
            if (stroke.dash.isNullOrEmpty()) {
                mod = mod.border(
                    width = stroke.width.toStageDp(density),
                    color = strokeColor,
                    shape = shape,
                )
            } else {
                val radiusPx = (surface.cornerRadius ?: 0.0).toFloat().coerceAtLeast(0f)
                val composeStroke = stroke.toComposeStroke(density)
                mod = mod.drawBehind {
                    drawRoundRect(
                        color = strokeColor,
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = composeStroke,
                    )
                }
            }
        }
    }
    if (radiusDp > 0.dp) {
        if (clipToShapeProvider != null) {
            mod = mod.loupeClipBoundary(shape).graphicsLayer {
                if (clipToShapeProvider()) {
                    this.shape = shape
                    this.clip = true
                } else {
                    this.clip = false
                }
            }
        } else if (eagerClipToShape) {
            mod = mod.loupeClipBoundary(shape).clip(shape)
        }
    }
    return mod
}

internal fun parseDocumentContentScale(fit: String?): ContentScale = when (fit?.lowercase()) {
    "cover" -> ContentScale.Crop
    "fill" -> ContentScale.FillBounds
    "fitwidth" -> ContentScale.FillWidth
    "fitheight" -> ContentScale.FillHeight
    "none" -> ContentScale.None
    else -> ContentScale.Fit
}

/**
 * Applies deferred padding inside layout phase without reading animated [PaddingSpec] values in composition.
 */
internal fun Modifier.deferredPadding(
    density: Density,
    padProvider: () -> PaddingSpec?,
): Modifier = layout { measurable, constraints ->
    val pad = padProvider()
    if (pad == null) {
        val p = measurable.measure(constraints)
        layout(p.width, p.height) { p.place(0, 0) }
    } else {
        val l = with(density) { pad.left.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val t = with(density) { pad.top.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val r = with(density) { pad.right.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val b = with(density) { pad.bottom.toStageDp(density).roundToPx() }.coerceAtLeast(0)
        val inner = constraints.offset(-(l + r), -(t + b))
        val p = measurable.measure(inner)
        val outW = (p.width + l + r).coerceIn(constraints.minWidth, constraints.maxWidth)
        val outH = (p.height + t + b).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(outW, outH) { p.place(l, t) }
    }
}

/** Draws the outline of [surface]: a solid stroke inside the edge like `border`, a dashed one centred on it. */
private fun DrawScope.drawSurfaceStroke(surface: SurfaceSpec, colorResolver: DocumentColorResolver, density: Density, alpha: Float) {
    val stroke = surface.stroke ?: return
    if (stroke.width <= 0.0) return
    val strokeColor = colorResolver.resolve(stroke.color, Color.Transparent)
    if (strokeColor.alpha <= 0f) return
    val radiusPx = surface.drawnCornerRadius(size)
    val composeStroke = stroke.toComposeStroke(density)
    val strokeW = composeStroke.width
    val half = strokeW * 0.5f
    // As in the static chrome. Otherwise a node jumps by half a stroke when a beat change switches it
    // from the static chrome to the deferred one.
    if (stroke.dash.isNullOrEmpty() && size.width > strokeW && size.height > strokeW) {
        val innerR = (radiusPx - half).coerceAtLeast(0f)
        drawRoundRect(
            color = strokeColor,
            topLeft = Offset(half, half),
            size = Size(size.width - strokeW, size.height - strokeW),
            cornerRadius = CornerRadius(innerR, innerR),
            alpha = alpha,
            style = composeStroke,
        )
    } else {
        drawRoundRect(color = strokeColor, cornerRadius = CornerRadius(radiusPx, radiusPx), alpha = alpha, style = composeStroke)
    }
}

/**
 * Fully deferred [applyDocumentSurfaceChrome] reading [surfaceProvider] inside `drawBehind` and
 * `graphicsLayer` so animated surface fills (solid, gradient, and image), strokes, and corner
 * radii never recompose. [surfaceAlphaProvider] fades what the surface paints, not the content or its clip.
 */
fun Modifier.applyDocumentSurfaceChrome(
    surfaceProvider: () -> SurfaceSpec?,
    fallbackSurface: SurfaceSpec?,
    colorResolver: DocumentColorResolver,
    density: Density,
    clipToShapeProvider: () -> Boolean = { true },
    deckId: String? = null,
    assetsRootDir: String? = null,
    surfaceAlphaProvider: (() -> Float)? = null,
): Modifier {
    val initialRadiusDp = (fallbackSurface?.cornerRadius ?: 0.0).coerceAtLeast(0.0).toStageDp(density)
    val initialShape: Shape = RoundedCornerShape(initialRadiusDp)
    val imageClipPath = Path()
    val imagePainter = deckId?.let { DocumentImageHolder(it, assetsRootDir, ::loadDocumentImagePainter) }
    return this
        .drawBehind {
            val s = surfaceProvider() ?: return@drawBehind
            val surfaceAlpha = surfaceAlphaProvider?.invoke() ?: 1f
            if (surfaceAlpha <= 0f) return@drawBehind
            val radiusPx = s.drawnCornerRadius(size)
            // At rest the image is a child of the surface, so it covers the inner half of a dashed stroke. The same here.
            val dashed = !s.stroke?.dash.isNullOrEmpty()
            val dashesUnderFill = s.fill is Fill.Image
            if (dashed && dashesUnderFill) drawSurfaceStroke(s, colorResolver, density, surfaceAlpha)
            when (val fill = s.fill) {
                is Fill.Image -> if (imagePainter != null) {
                    val painter = imagePainter.resolve(fill.image.src)
                    if (painter != null) {
                        val contentScale = parseDocumentContentScale(fill.image.fit ?: "cover")
                        val tintColor = fill.image.tint?.let { colorResolver.resolveOrNull(it) }
                        val colorFilter = tintColor?.let { ColorFilter.tint(it) }
                        val srcSize = painter.intrinsicSize
                        val dstSize = if (srcSize.width.isFinite() && srcSize.height.isFinite() && srcSize.width > 0f && srcSize.height > 0f) {
                            val sf = contentScale.computeScaleFactor(srcSize, size)
                            Size(srcSize.width * sf.scaleX, srcSize.height * sf.scaleY)
                        } else {
                            size
                        }
                        val dx = (size.width - dstSize.width) * 0.5f
                        val dy = (size.height - dstSize.height) * 0.5f
                        val drawBody: DrawScope.() -> Unit = {
                            translate(dx, dy) {
                                with(painter) {
                                    draw(dstSize, alpha = surfaceAlpha, colorFilter = colorFilter)
                                }
                            }
                        }
                        if (radiusPx > 0f) {
                            imageClipPath.reset()
                            imageClipPath.addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radiusPx, radiusPx)))
                            clipPath(imageClipPath) { drawBody() }
                        } else {
                            clipRect { drawBody() }
                        }
                    }
                }
                null -> Unit
                else -> drawDocumentFill(fill, colorResolver, cornerRadiusPx = radiusPx, alpha = surfaceAlpha)
            }
            if (dashed && !dashesUnderFill) drawSurfaceStroke(s, colorResolver, density, surfaceAlpha)
        }
        .drawWithContent {
            drawContent()
            // Over the content, as `border` in the static chrome draws it. A dashed stroke is behind it in both.
            val s = surfaceProvider()
            if (s != null && s.stroke?.dash.isNullOrEmpty()) {
                val surfaceAlpha = surfaceAlphaProvider?.invoke() ?: 1f
                if (surfaceAlpha > 0f) drawSurfaceStroke(s, colorResolver, density, surfaceAlpha)
            }
        }
        .let { m ->
            if (initialRadiusDp > 0.dp) m.loupeClipBoundary(initialShape) else m
        }
        .graphicsLayer {
            val s = surfaceProvider()
            val radiusPx = s?.drawnCornerRadius(size) ?: 0f
            if (radiusPx > 0f && clipToShapeProvider()) {
                this.shape = RoundedCornerShape(radiusPx)
                this.clip = true
            } else {
                this.clip = false
            }
        }
}
