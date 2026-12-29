package dev.sebastiano.ciacola.effects.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import dev.sebastiano.ciacola.document.RepeatMotion
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Architectural tier of a Ciacola v2 build effect.
 */
enum class EffectTier {
    /** Evaluates purely to a [LayerState] (alpha, translation, scale, rotation, blur, colorMatrix, clip). */
    Layer,

    /** Evaluates to a [PathTrimState] applied by vector path geometry trimming. */
    Path,

    /** Evaluates on the node's rendered pixels via offscreen layer + SkSL `RuntimeShader`. */
    Content,

    /** Drives character-level text cadence/caret rendering inside `MagicText v2`. */
    Text,
}

/**
 * Direction/role of a build effect invocation.
 */
enum class EffectBuildKind {
    Enter,
    Exit,
    Emphasis,
}

/**
 * Node classes recognized by [BuildEffects.validate].
 */
enum class EffectNodeKind {
    Text,
    Shape,
    Path,
    Connector,
    Image,
    Video,
    Group,
    Code,
    Component,
}

/**
 * Eight-way cardinal and diagonal direction used by `fadeMove`, `moveIn`, `wipe`, `trace`,
 * `sparkle`, `shimmer`, and directional slide transitions.
 *
 * [unitVector] points in the direction of motion / reveal travel in screen coordinates
 * (`+x` right, `+y` down).
 */
enum class EffectDirection8(
    val canonicalName: String,
    val keynoteCode: Int,
    private val dx: Float,
    private val dy: Float,
) {
    LeftToRight("leftToRight", 11, 1f, 0f),
    RightToLeft("rightToLeft", 12, -1f, 0f),
    BottomToTop("bottomToTop", 13, 0f, -1f),
    TopToBottom("topToBottom", 14, 0f, 1f),
    BottomLeftToTopRight("bottomLeftToTopRight", 21, INV_SQRT2, -INV_SQRT2),
    TopLeftToBottomRight("topLeftToBottomRight", 22, INV_SQRT2, INV_SQRT2),
    BottomRightToTopLeft("bottomRightToTopLeft", 23, -INV_SQRT2, -INV_SQRT2),
    TopRightToBottomLeft("topRightToBottomLeft", 24, -INV_SQRT2, INV_SQRT2),
    ;

    fun unitVector(): Offset = Offset(dx, dy)

    /** Signs (`-1`, `0`, `+1`) along X and Y axes for full-stage-span translations. */
    fun axisSigns(): Offset = Offset(
        x = when {
            dx > 0f -> 1f
            dx < 0f -> -1f
            else -> 0f
        },
        y = when {
            dy > 0f -> 1f
            dy < 0f -> -1f
            else -> 0f
        },
    )

    companion object {
        fun fromKeynoteCode(code: Int): EffectDirection8? =
            entries.firstOrNull { it.keynoteCode == code }

        fun parse(raw: String): EffectDirection8? {
            val normalized = raw.trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
            return when (normalized) {
                "lefttoright", "right", "fromleft", "starttoend", "11" -> LeftToRight
                "righttoleft", "left", "fromright", "endtostart", "12" -> RightToLeft
                "bottomtotop", "up", "frombottom", "13" -> BottomToTop
                "toptobottom", "down", "fromtop", "14" -> TopToBottom
                "bottomlefttotopright", "frombottomleft", "upright", "21" -> BottomLeftToTopRight
                "toplefttobottomright", "fromtopleft", "downright", "22" -> TopLeftToBottomRight
                "bottomrighttotopleft", "frombottomright", "upleft", "23" -> BottomRightToTopLeft
                "toprighttobottomleft", "fromtopright", "downleft", "24" -> TopRightToBottomLeft
                else -> null
            }
        }
    }
}

private const val INV_SQRT2: Float = 0.70710677f

/**
 * Iris clip direction (`In`: grows/opens from center; `Out`: closes/contracts toward center).
 */
enum class IrisDirection {
    In,
    Out,
    ;

    companion object {
        fun parse(raw: String): IrisDirection? = when (
            raw.trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
        ) {
            "in", "open", "expand", "fromcenter" -> In
            "out", "close", "shrink", "tocenter" -> Out
            else -> null
        }
    }
}

/**
 * LineDraw path trimming direction.
 */
enum class LineDrawDirection {
    StartToEnd,
    EndToStart,
    FromCenter,
    Clockwise,
    CounterClockwise,
    ;

    companion object {
        fun parse(raw: String): LineDrawDirection? = when (
            raw.trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")
        ) {
            "starttoend", "forward", "lefttoright" -> StartToEnd
            "endtostart", "reverse", "righttoleft" -> EndToStart
            "fromcenter", "center", "middleout" -> FromCenter
            "clockwise", "cw" -> Clockwise
            "counterclockwise", "ccw", "anticlockwise" -> CounterClockwise
            else -> null
        }
    }
}

/**
 * Arrowhead styling attached to trimmed [PathTrimState] tips.
 */
enum class ArrowHeadStyle {
    None,
    Open,
    Filled,
}

/**
 * Clip geometry carried by a [LayerState] or [SlideLayerComposition].
 */
@Immutable
/** Shapes of [EffectClip.Mask]. */
enum class MaskShape { Circle, Diamond, Plus, Bars, Split }

sealed interface EffectClip {
    /** The part of the clip that stays at the layer's resting place, outside the layer's own transform. */
    val restBounds: RestBounds? get() = null

    /** The parts of the clip that move with the layer. The content shows only where all of them show it. */
    val shapes: List<Shaped> get() = emptyList()

    /** A clip that shows only what both this clip and [other] show. Next to [None], it is the other clip itself. */
    infix fun and(other: EffectClip): EffectClip {
        if (this === None) return other
        if (other === None) return this
        val rest = restBounds?.let { own -> other.restBounds?.let(own::intersect) ?: own } ?: other.restBounds
        val allShapes = shapes + other.shapes
        return if (allShapes.isEmpty() && rest != null) rest else Combined(rest, allShapes)
    }

    data object None : EffectClip

    /** A clip with one outline inside the layer. */
    sealed interface Shaped : EffectClip {
        override val shapes: List<Shaped> get() = listOf(this)
    }

    /**
     * Two or more clips at the same time ([and]): a child that wipes in while its container wipes it in too.
     * The shapes stay apart, because each one is drawn as a clip of its own inside the others.
     */
    @Immutable
    data class Combined(
        override val restBounds: RestBounds?,
        override val shapes: List<Shaped>,
    ) : EffectClip

    /**
     * Linear 8-way half-plane clip.
     * - [revealFraction] `0f` = completely clipped away; `1f` = completely unclipped.
     * - When [isExit] is `false`, the visible region advances in [direction].
     * - When [isExit] is `true`, the hidden region advances in [direction] (wiping off forward).
     */
    @Immutable
    data class Wipe(
        val direction: EffectDirection8,
        val revealFraction: Float,
        val isExit: Boolean = false,
    ) : Shaped

    /**
     * Circular iris clip centered at normalized [center] (`0..1`, default `(0.5, 0.5)`).
     * - [radiusFraction] scales the radius relative to the farthest corner of the bounds (`0..1`).
     * - [keepInside] `true` keeps the interior of the circle; `false` keeps the exterior.
     */
    @Immutable
    data class Iris(
        val center: Offset = Offset(0.5f, 0.5f),
        val radiusFraction: Float,
        val keepInside: Boolean = true,
    ) : Shaped

    /**
     * Rectangular mask fixed at the layer's resting bounds (before the layer's own translation,
     * scale and rotation), grown by the given padding in px. Content that moves outside its rest
     * box disappears, as if emerging from behind the edge of its line.
     */
    /**
     * Shaped reveal mask over the layer's bounds; [fraction] `0f` hides everything, `1f` shows it all.
     * - [MaskShape.Circle], [MaskShape.Diamond] and [MaskShape.Plus] grow from normalized [center].
     * - [MaskShape.Bars] splits the bounds into [count] bars ([vertical] bars sweep along x), each
     *   revealed from its leading edge (its trailing edge when [reverse]).
     * - [MaskShape.Split] is a band around the centre line ([vertical] for a vertical seam).
     * - [keepInside] `false` inverts the mask, keeping what lies outside the shape.
     */
    @Immutable
    data class Mask(
        val shape: MaskShape,
        val fraction: Float,
        val center: Offset = Offset(0.5f, 0.5f),
        val vertical: Boolean = true,
        val reverse: Boolean = false,
        val count: Int = 8,
        val keepInside: Boolean = true,
    ) : Shaped

    @Immutable
    data class RestBounds(
        val padLeft: Float,
        val padTop: Float,
        val padRight: Float,
        val padBottom: Float,
    ) : EffectClip {
        override val restBounds: RestBounds get() = this

        /** The part of the two masks that both show. They lie around the same resting box. */
        fun intersect(other: RestBounds): RestBounds = RestBounds(
            padLeft = minOf(padLeft, other.padLeft),
            padTop = minOf(padTop, other.padTop),
            padRight = minOf(padRight, other.padRight),
            padBottom = minOf(padBottom, other.padBottom),
        )
    }
}

/**
 * Complete GPU layer state produced by Layer-tier effects and slide transitions.
 *
 * [colorMatrix], when non-null, is a standard 20-element 4×5 RGBA color matrix (row-major).
 */
@Immutable
data class LayerState(
    val alpha: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val transformOrigin: TransformOrigin = TransformOrigin.Center,
    val rotationZ: Float = 0f,
    val blurRadiusPx: Float = 0f,
    val colorMatrix: FloatArray? = null,
    val clip: EffectClip = EffectClip.None,
    /**
     * Variable font axis offsets keyed by OpenType tag (e.g. `wght`), in axis units, added to the
     * piece's resting coordinates. Only text renderers that draw pieces apply them; other layers
     * ignore them.
     */
    val axisOffsets: Map<String, Float> = emptyMap(),
    /**
     * Substitute glyphs drawn in place of some of the piece's characters. Only text renderers that
     * draw pieces apply it; other layers ignore it.
     */
    val scramble: GlyphScramble? = null,
    /** 3D rotation and depth drawn with perspective, or `null` for a flat layer. */
    val perspective: Perspective3D? = null,
    /** Flowing ripple displacing the layer's pixels, or `null` for none. */
    val distortion: LiquidDistortion? = null,
    /**
     * Flat-layer 3D turn in degrees around the x and y axes through [transformOrigin], drawn with
     * the platform camera [cameraDistance] away, in graphics layer units of 72 px (`0` keeps the
     * default). Used by slide layers
     * (`flip`, `cube`) and whole-node layers; text pieces use [perspective] instead.
     */
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val cameraDistance: Float = 0f,
    /**
     * Animation of the node's `repeat` copies from a repeater preset (`depthStack`, `letterField`),
     * or `null`. Only the node repeater draws it; other layers ignore it.
     */
    val repeat: RepeatMotion? = null,
    /**
     * How a text piece paints its glyphs (an outline trace or an aurora fill), or `null` for its
     * normal paint. Only text renderers that draw pieces apply it; other layers ignore it.
     */
    val glyphPaint: GlyphPaint? = null,
) {
    val isIdentity: Boolean
        get() = alpha == 1f &&
            translationX == 0f &&
            translationY == 0f &&
            scaleX == 1f &&
            scaleY == 1f &&
            rotationZ == 0f &&
            blurRadiusPx == 0f &&
            colorMatrix == null &&
            clip == EffectClip.None &&
            axisOffsets.isEmpty() &&
            scramble == null &&
            perspective == null &&
            distortion == null &&
            rotationX == 0f &&
            rotationY == 0f &&
            repeat == null &&
            glyphPaint == null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayerState) return false
        return alpha == other.alpha &&
            translationX == other.translationX &&
            translationY == other.translationY &&
            scaleX == other.scaleX &&
            scaleY == other.scaleY &&
            transformOrigin == other.transformOrigin &&
            rotationZ == other.rotationZ &&
            blurRadiusPx == other.blurRadiusPx &&
            (colorMatrix contentEquals other.colorMatrix) &&
            clip == other.clip &&
            axisOffsets == other.axisOffsets &&
            scramble == other.scramble &&
            perspective == other.perspective &&
            distortion == other.distortion &&
            rotationX == other.rotationX &&
            rotationY == other.rotationY &&
            cameraDistance == other.cameraDistance &&
            repeat == other.repeat &&
            glyphPaint == other.glyphPaint
    }

    override fun hashCode(): Int {
        var result = alpha.hashCode()
        result = 31 * result + translationX.hashCode()
        result = 31 * result + translationY.hashCode()
        result = 31 * result + scaleX.hashCode()
        result = 31 * result + scaleY.hashCode()
        result = 31 * result + transformOrigin.hashCode()
        result = 31 * result + rotationZ.hashCode()
        result = 31 * result + blurRadiusPx.hashCode()
        result = 31 * result + (colorMatrix?.contentHashCode() ?: 0)
        result = 31 * result + clip.hashCode()
        result = 31 * result + axisOffsets.hashCode()
        result = 31 * result + (scramble?.hashCode() ?: 0)
        result = 31 * result + (perspective?.hashCode() ?: 0)
        result = 31 * result + (distortion?.hashCode() ?: 0)
        result = 31 * result + rotationX.hashCode()
        result = 31 * result + rotationY.hashCode()
        result = 31 * result + cameraDistance.hashCode()
        result = 31 * result + (repeat?.hashCode() ?: 0)
        result = 31 * result + (glyphPaint?.hashCode() ?: 0)
        return result
    }

    companion object {
        val Identity: LayerState = LayerState()
        val Hidden: LayerState = LayerState(alpha = 0f)
    }
}

/** How a text piece paints its glyphs instead of its normal fill (see [LayerState.glyphPaint]). */
sealed interface GlyphPaint {
    /**
     * `outlineDraw`: each glyph contour is stroked from its start for [dashPx] px (the whole
     * contour when infinite) in [strokeColor] [strokeWidthPx] wide, over the normal fill drawn at
     * [fillAlpha].
     */
    @Immutable
    data class Outline(
        val dashPx: Float,
        val strokeWidthPx: Float,
        val strokeColor: Color,
        val fillAlpha: Float,
    ) : GlyphPaint

    /**
     * `auroraFill`: the glyphs show soft radial lights in [colors] drifting [phase] cycles, each
     * [radiusPx] across, mixed [mix] of the way over the normal fill. ([boxWidth], [boxHeight]) is
     * the whole text box, so the pieces of one text share a single field.
     */
    @Immutable
    data class Aurora(
        val colors: List<Color>,
        val phase: Float,
        val radiusPx: Float,
        val mix: Float,
        val boxWidth: Float,
        val boxHeight: Float,
    ) : GlyphPaint
}

/**
 * Liquid ripple over a layer: each pixel is pushed by up to [amountPx] along a smooth field of
 * overlapping sine waves [wavelengthPx] long. [phase] (in cycles) moves the field so the ripple
 * flows over time, and [seed] picks a different field.
 */
@Immutable
data class LiquidDistortion(
    val amountPx: Float,
    val wavelengthPx: Float,
    val phase: Float,
    val seed: Int,
    /** A second ripple over the result of this one: that of the container, when a container and its child both ripple. */
    val outer: LiquidDistortion? = null,
)

/**
 * 3D placement of a layer drawn with perspective. Angles are in degrees, lengths in px.
 *
 * The layer first tilts by [rotationX] (positive tips its top edge away from the viewer), then
 * turns by [rotationY] (positive swings its right edge away), both around a centre [depth] px
 * behind its pivot: 0 flips it in place, a positive depth rolls it around a drum. It then moves
 * [translationZ] px towards the viewer. A camera [distance] px in front of the layer's resting
 * plane looks at the point ([originX], [originY]) px from the pivot, so the pieces of one text
 * share a vanishing point.
 */
@Immutable
data class Perspective3D(
    val rotationX: Float = 0f,
    val rotationY: Float = 0f,
    val translationZ: Float = 0f,
    val depth: Float = 0f,
    val distance: Float,
    val originX: Float = 0f,
    val originY: Float = 0f,
    /**
     * A second placement around this one, with the same pivot: that of the container, when a container
     * and its child both turn. It turns the flat picture that this one gives.
     */
    val outer: Perspective3D? = null,
) {
    /**
     * How squarely the layer faces the viewer, given its in-plane translation: 1 facing it, 0
     * edge-on, negative when its back shows. It is the smaller of two cosines: the angle between
     * the normal and the direction to the actual camera, so a piece off to one side of the
     * vanishing point hides before its projection mirrors, and the angle between the normal and
     * the screen's normal, so a piece turned 90° is hidden wherever it sits.
     */
    fun facing(translationX: Float, translationY: Float): Float {
        val p = placement(translationX, translationY)
        val vx = originX - p.tx
        val vy = originY - p.ty
        val vz = p.d - p.tz
        val length = sqrt(vx * vx + vy * vy + vz * vz)
        if (length <= 0.0) return 0f
        return minOf((p.r02 * vx + p.r12 * vy + p.r22 * vz) / length, p.r22).toFloat()
    }

    /**
     * Row-major 3×3 homography mapping a point of the layer, relative to its pivot (after any
     * in-plane rotation and scale), to the screen relative to the pivot's resting position, with
     * the layer also moved by ([translationX], [translationY]) px in its plane.
     */
    fun homography(translationX: Float, translationY: Float): FloatArray {
        val p = placement(translationX, translationY)
        val d = p.d
        val ox = originX.toDouble()
        val oy = originY.toDouble()
        val own = floatArrayOf(
            (p.r00 - ox * p.r20 / d).toFloat(),
            (p.r01 - ox * p.r21 / d).toFloat(),
            (p.tx - ox * p.tz / d).toFloat(),
            (p.r10 - oy * p.r20 / d).toFloat(),
            (p.r11 - oy * p.r21 / d).toFloat(),
            (p.ty - oy * p.tz / d).toFloat(),
            (-p.r20 / d).toFloat(),
            (-p.r21 / d).toFloat(),
            (1.0 - p.tz / d).toFloat(),
        )
        val around = outer?.homography(0f, 0f) ?: return own
        return FloatArray(9) { i ->
            val row = i / 3 * 3
            val column = i % 3
            around[row] * own[column] + around[row + 1] * own[column + 3] + around[row + 2] * own[column + 6]
        }
    }

    /** Rotation R = Ry · Rx (y down the screen, z towards the viewer) and the pivot's 3D position. */
    private class Placement(
        val r00: Double, val r01: Double, val r02: Double,
        val r10: Double, val r11: Double, val r12: Double,
        val r20: Double, val r21: Double, val r22: Double,
        val tx: Double, val ty: Double, val tz: Double, val d: Double,
    )

    private fun placement(translationX: Float, translationY: Float): Placement {
        val sa = sin(rotationX * DEG)
        val ca = cos(rotationX * DEG)
        val sb = sin(rotationY * DEG)
        val cb = cos(rotationY * DEG)
        val r02 = sb * ca
        val r12 = -sa
        val r22 = cb * ca
        val d = distance.toDouble().coerceAtLeast(1.0)
        val r = depth.toDouble()
        // Rotating around a centre `depth` behind the pivot also moves the pivot: R·(0,0,r) − (0,0,r).
        return Placement(
            r00 = cb, r01 = sb * sa, r02 = r02,
            r10 = 0.0, r11 = ca, r12 = r12,
            r20 = -sb, r21 = cb * sa, r22 = r22,
            tx = translationX + r02 * r,
            ty = translationY + r12 * r,
            // Keep the pivot in front of the camera however far the layer is pushed towards it.
            tz = (translationZ + r22 * r - r).coerceAtMost(0.9 * d),
            d = d,
        )
    }

    private companion object {
        const val DEG: Double = PI / 180.0
    }
}

/**
 * Substitute glyphs and fonts for a piece mid-scramble.
 *
 * [fraction] (`0..1`) is the share of the piece's scrambling characters (everything but whitespace)
 * that show a substitute glyph; characters lock in from the start of the piece, so the trailing ones
 * scramble longest. Substitutes come from [characters], picked deterministically from [seed], the
 * swap [step] and the character's index, so a frame always renders the same glyphs. Scrambled
 * glyphs are drawn at [dim] times the piece's opacity.
 *
 * [fontFraction] does the same with font families: that trailing share of characters is drawn in a
 * family picked from [fonts] (deck font family names) instead of the piece's own.
 */
@Immutable
data class GlyphScramble(
    val fraction: Float,
    val step: Int,
    val seed: Int,
    val characters: String,
    val dim: Float = 1f,
    val fontFraction: Float = 0f,
    val fonts: List<String> = emptyList(),
) {
    /** How many of [candidates] scrambling characters show a substitute glyph: the trailing ones. */
    fun scrambledCount(candidates: Int): Int = trailingCount(if (characters.isEmpty()) 0f else fraction, candidates)

    /** How many of [candidates] characters are drawn in a substitute font: the trailing ones. */
    fun fontSwappedCount(candidates: Int): Int = trailingCount(if (fonts.isEmpty()) 0f else fontFraction, candidates)

    /** Index into [fonts] of the family for the character at [charIndex] at this [step]. */
    fun fontIndex(charIndex: Int): Int = substituteIndex(charIndex + FONT_SALT, fonts.size)

    private fun trailingCount(share: Float, candidates: Int): Int {
        if (candidates <= 0 || !(share > 0f)) return 0
        return ceil(share.coerceAtMost(1f) * candidates - 1e-4f).toInt().coerceIn(1, candidates)
    }

    private companion object {
        const val FONT_SALT: Int = 0x5F3759DF
    }

    /**
     * Index (`0 until count`) of the substitute for the character at [charIndex] at this [step];
     * [count] defaults to the size of [characters] and may be smaller when a font lacks some.
     */
    fun substituteIndex(charIndex: Int, count: Int = characters.length): Int {
        if (count <= 0) return 0
        var x = seed.toLong() * -0x61c8864680b583ebL xor
            step.toLong() * -0x40a7b892e31b1a47L xor
            charIndex.toLong() * 0x2545f4914f6cdd1dL
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        x = x xor (x ushr 31)
        return ((x ushr 1) % count).toInt()
    }
}

/**
 * Trim parameters produced by Path-tier `lineDraw` effects.
 */
@Immutable
data class PathTrimState(
    val startFraction: Float,
    val endFraction: Float,
    val direction: LineDrawDirection = LineDrawDirection.StartToEnd,
    val includeEndpoints: Boolean = true,
    val alpha: Float = 1f,
    val headScale: Float = 1f,
) {
    val visibleFraction: Float
        get() = (endFraction - startFraction).coerceIn(0f, 1f)

    companion object {
        val Full: PathTrimState = PathTrimState(startFraction = 0f, endFraction = 1f)
        val Empty: PathTrimState = PathTrimState(startFraction = 0f, endFraction = 0f, alpha = 0f, headScale = 0f)
    }
}

/**
 * Spatial and runtime context supplied when evaluating a build effect.
 *
 * When [stageOffset] is non-null, [nodeBounds] is translated by [stageOffset] to place it in
 * stage coordinates (`0..stageSize.width`, `0..stageSize.height`). When [stageOffset] is null,
 * stage-clearing effects conservatively guarantee full [stageSize] clearance.
 *
 * [emPx] is the font size in px of a text node that plays as one layer, or 0 when the node is not
 * text or its frame height stands for its line. A piece's own [PieceContext.emPx] wins over it.
 */
@Immutable
data class EffectEvalContext(
    val nodeBounds: Rect = Rect(0f, 0f, 320f, 120f),
    val stageSize: Size = Size(1920f, 1080f),
    val density: Float = 1f,
    val reducedMotion: Boolean = false,
    val stageOffset: Offset? = null,
    /** Piece-level placement for per-piece effects (motion presets); defaults describe a whole node. */
    val piece: PieceContext = PieceContext.Whole,
    val emPx: Float = 0f,
    /** For effects that clear the stage: set when a container around the element is scaled or turned. */
    val stageTravel: StageTravel? = null,
)

/**
 * Where a piece sits inside its text, for effects that vary per piece (tracking, travelling waves,
 * focus sweeps).
 *
 * [emPx] is the piece's font size in px (0 when unknown; evaluators then fall back to
 * `16 * density`). [textBounds] is the whole text's box in the same coordinate space as
 * `EffectEvalContext.nodeBounds`. [trackingRunPx] is how far the piece moves for each em of tracking in
 * a line with several font sizes, see `MotionPresets.trackingRunsInLine`. [pivotShiftPx] is how far below
 * the middle of its box the piece turns.
 */
@Immutable
data class PieceContext(
    val index: Int = 0,
    val count: Int = 1,
    val line: Int = 0,
    val indexInLine: Int = 0,
    val lineLength: Int = 1,
    val emPx: Float = 0f,
    val textBounds: Rect? = null,
    val trackingRunPx: Float? = null,
    val pivotShiftPx: Float = 0f,
) {
    companion object {
        val Whole: PieceContext = PieceContext()
    }
}

/**
 * Typed argument bag passed to build effects from declarations or compiled timelines.
 */
@Immutable
data class EffectArgs(
    val values: Map<String, Any?> = emptyMap(),
) {
    fun float(name: String, default: Float): Float = when (val v = values[name]) {
        is Float -> v
        is Double -> v.toFloat()
        is Int -> v.toFloat()
        is Long -> v.toFloat()
        is Number -> v.toFloat()
        is String -> v.toFloatOrNull() ?: default
        else -> default
    }

    fun int(name: String, default: Int): Int = when (val v = values[name]) {
        is Int -> v
        is Long -> v.toInt()
        is Float -> v.toInt()
        is Double -> v.toInt()
        is Number -> v.toInt()
        is String -> v.toIntOrNull() ?: default
        else -> default
    }

    fun long(name: String, default: Long): Long = when (val v = values[name]) {
        is Long -> v
        is Int -> v.toLong()
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: default
        else -> default
    }

    fun boolean(name: String, default: Boolean): Boolean = when (val v = values[name]) {
        is Boolean -> v
        is String -> v.toBooleanStrictOrNull() ?: default
        else -> default
    }

    fun string(name: String, default: String): String = when (val v = values[name]) {
        is String -> v
        null -> default
        else -> v.toString()
    }

    fun color(name: String, default: Color): Color = when (val v = values[name]) {
        is Color -> v
        is Int -> Color(v)
        is Long -> Color(v.toULong())
        else -> default
    }

    fun direction8(name: String, default: EffectDirection8): EffectDirection8 = when (val v = values[name]) {
        is EffectDirection8 -> v
        is Int -> EffectDirection8.fromKeynoteCode(v) ?: default
        is String -> EffectDirection8.parse(v) ?: default
        else -> default
    }

    fun irisDirection(name: String, default: IrisDirection): IrisDirection = when (val v = values[name]) {
        is IrisDirection -> v
        is String -> IrisDirection.parse(v) ?: default
        else -> default
    }

    fun lineDrawDirection(name: String, default: LineDrawDirection): LineDrawDirection = when (val v = values[name]) {
        is LineDrawDirection -> v
        is String -> LineDrawDirection.parse(v) ?: default
        else -> default
    }

    fun offset(name: String, default: Offset): Offset = when (val v = values[name]) {
        is Offset -> v
        else -> default
    }

    fun curve(name: String): CurveV2? = when (val v = values[name]) {
        is CurveV2 -> v
        is String -> KeynoteCurves.byName(v)?.let { CurveV2.Preset(v) }
        else -> null
    }

    companion object {
        val Empty: EffectArgs = EffectArgs()

        fun of(vararg pairs: Pair<String, Any?>): EffectArgs =
            if (pairs.isEmpty()) Empty else EffectArgs(linkedMapOf(*pairs))
    }
}

enum class EffectParamType {
    Float,
    Int,
    Long,
    Boolean,
    String,
    Color,
    Direction8,
    IrisDirection,
    LineDrawDirection,
    Offset,
    Curve,

    /** Motion preset channel overrides (`Map<String, MotionChannelSpec>`). */
    Channels,
}

@Immutable
data class EffectParamSpec(
    val name: String,
    val type: EffectParamType,
    val minValue: Float? = null,
    val maxValue: Float? = null,
)

@Immutable
data class EffectDeclaration(
    val id: String,
    val tier: EffectTier,
    val supportedKinds: Set<EffectBuildKind>,
    val supportedNodeKinds: Set<EffectNodeKind> = EffectNodeKind.entries.toSet(),
    val params: List<EffectParamSpec> = emptyList(),
    val unsupportedNodeFallbackId: String? = null,
)

enum class EffectValidationSeverity {
    Warning,
    Error,
}

@Immutable
data class EffectValidationIssue(
    val severity: EffectValidationSeverity,
    val code: String,
    val message: String,
    val fallbackEffectId: String? = null,
)

/**
 * Target category in Ciacola for a Keynote `(keynoteType, keynoteName)` record.
 */
enum class KeynoteTargetCategory {
    /** Mapped to a registered build effect in [BuildEffects]. */
    BuildEffect,

    /** Mapped to an explicit track property (`x`/`y`/`motionPath`, `opacity`, `rotation`, `scale`). */
    ActionTrackProperty,

    /** Mapped to a [SlideTransitionV2] slide transition. */
    SlideTransition,

    /** Mapped to video media playback control (`movie-start`, `renderMovie`). */
    MediaPlayback,
}

/**
 * Delivery granularity implied by a Keynote build effect name (e.g. `apple:fade and move character`).
 */
enum class KeynoteDeliveryMode {
    Object,
    Character,
    Slide,
    Media,
}

/**
 * Exact 1-to-1 mapping entry for each of the 52 Keynote `(type, name)` effect combinations.
 */
@Immutable
data class KeynoteEffectMapping(
    val keynoteType: String,
    val keynoteName: String,
    val category: KeynoteTargetCategory,
    val targetId: String,
    val tier: EffectTier?,
    val buildKind: EffectBuildKind?,
    val deliveryMode: KeynoteDeliveryMode,
    val defaultCurvePreset: String? = null,
    val defaultArgs: EffectArgs = EffectArgs.Empty,
)
