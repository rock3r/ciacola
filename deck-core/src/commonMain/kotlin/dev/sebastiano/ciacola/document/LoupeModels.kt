package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Immutable
@Serializable
data class LoupePayload(
    val children: List<NodeSpec> = emptyList(),
    val target: String,
    /**
     * Magnification. Unset means [LoupeGlass.DEFAULT_ZOOM], except on a glass loupe with [lift],
     * where it follows the lift. Setting it overrides the lift for zoom only.
     */
    val zoom: Double? = null,
    val diameter: Double? = null,
    val align: String? = null,
    val lensFill: Fill? = null,
    /** [LoupeModes.CALLOUT] (default, side lens with leaders) or [LoupeModes.GLASS] (in-place lens). */
    val mode: String? = null,
    /** Glass only: [LoupeShapes.CIRCLE] (default) or [LoupeShapes.ROUNDED_RECT]. */
    val shape: String? = null,
    /** Glass only: corner radius of a `roundedRect` lens, in slide units. Default [LoupeGlass.DEFAULT_CORNER_RADIUS]. */
    val cornerRadius: Double? = null,
    /** Glass only: lens width (the diameter of a circle), in slide units. */
    val size: Double? = null,
    /** Glass only: width / height of a `roundedRect` lens. */
    val aspectRatio: Double? = null,
    /** Glass only: fixed zoom centre in slide coordinates. Defaults to the target's centre. */
    val anchor: Vec2? = null,
    /** Glass only: upper bound for the lens zoom; also the zoom lint checks bitmaps against. */
    val maxZoom: Double? = null,
    /** Glass only: [LoupeBitmapSampling.SMOOTH] (default) or [LoupeBitmapSampling.NEAREST]. */
    val bitmapSampling: String? = null,
    /** Glass only: 0 (flat, invisible glass) to 1 (resting lens). Default: the theme's. */
    val thickness: Double? = null,
    /** Glass only: index of refraction (>= 1) for edge bending and the rim. Default: the theme's. */
    val ior: Double? = null,
    /** Glass only: red/blue split at the rim, in slide units. Default: the theme's. */
    val dispersion: Double? = null,
    /**
     * Glass only: 0 (lying on the slide) to 1 (lifted to its [maxZoom]). While set, it drives both
     * the zoom and the lens width physically; an explicit [zoom] or [size] overrides that one
     * property, and clearing it (`null` in a `change`) hands it back to the lift.
     */
    val lift: Double? = null,
    /** Glass only: lens width on the slide before lift grows it. Default [LoupeGlass.DEFAULT_SIZE]. */
    val baseSize: Double? = null,
    /**
     * How far the lens is from the target's centre (0) to [anchor] (1). Below 1 only while an
     * animation adds or removes the [anchor]. The renderer sets it; it is not part of the document.
     */
    @Transient val anchorShare: Double = 1.0,
) {
    val isGlass: Boolean get() = mode == LoupeModes.GLASS

    /** The zoom this loupe renders at, resolving the default and the lift. */
    val resolvedZoom: Double
        get() = zoom ?: lift?.takeIf { isGlass }?.let { LoupeGlass.zoomForLift(it, resolvedMaxZoom) } ?: LoupeGlass.DEFAULT_ZOOM

    /** Glass zoom ceiling. */
    val resolvedMaxZoom: Double get() = maxZoom ?: LoupeGlass.DEFAULT_MAX_ZOOM

    /** Glass lens width in slide units, resolving the default and the lift. */
    val resolvedSize: Double
        get() = size ?: (baseSize ?: LoupeGlass.DEFAULT_SIZE).let { base ->
            lift?.takeIf { isGlass }?.let { LoupeGlass.sizeForLift(it, base) } ?: base
        }
}

/** Callout-loupe defaults. */
object LoupeCallout {
    /** Diameter of a lens that sets none, in slide units. */
    const val DEFAULT_DIAMETER: Double = 520.0
}

/**
 * Glass-loupe defaults and the lift model.
 *
 * Lift is treated as the lens-to-page distance `h` of a thin lens with focal length `f`, with
 * `0 ≤ h < f`. For an object inside the focal length, `1/d_o + 1/d_i = 1/f` and `m = −d_i/d_o`
 * give an upright virtual image magnified by `m = f / (f − h)`: 1 when the lens lies on the page,
 * growing faster and faster as it rises. `lift` maps `0..1` onto `h/f = 0..(1 − 1/maxZoom)`, so a
 * full lift lands exactly on `maxZoom` and the curve never diverges. The lens also looks bigger as
 * it comes towards the viewer: its width grows linearly by [LIFT_SIZE_GAIN] over the lift.
 */
object LoupeGlass {
    const val DEFAULT_ZOOM: Double = 2.0
    const val DEFAULT_MAX_ZOOM: Double = 8.0
    const val DEFAULT_SIZE: Double = 260.0

    /** Corner radius of a `roundedRect` lens that sets none, in slide units. */
    const val DEFAULT_CORNER_RADIUS: Double = 56.0
    const val LIFT_SIZE_GAIN: Double = 0.5

    /** Enter effect: the lens rises out of the slide like a bulge of liquid glass. */
    const val EMERGE: String = "emerge"

    /** Exit effect: the lens flattens and sinks back into the slide. */
    const val MELT: String = "melt"

    val GLASS_EFFECTS: Set<String> = setOf(EMERGE, MELT)

    fun zoomForLift(lift: Double, maxZoom: Double): Double {
        val ceiling = maxZoom.coerceAtLeast(1.0)
        val h = lift.coerceIn(0.0, 1.0) * (1.0 - 1.0 / ceiling)
        return 1.0 / (1.0 - h)
    }

    /** The lift that zooms to [zoom], from 0 to 1: the inverse of [zoomForLift]. */
    fun liftForZoom(zoom: Double, maxZoom: Double): Double {
        val ceiling = maxZoom.coerceAtLeast(1.0)
        if (ceiling == 1.0 || zoom <= 1.0) return 0.0
        return ((1.0 - 1.0 / zoom) / (1.0 - 1.0 / ceiling)).coerceAtMost(1.0)
    }

    fun sizeForLift(lift: Double, baseSize: Double): Double = baseSize * (1.0 + LIFT_SIZE_GAIN * lift.coerceIn(0.0, 1.0))
}

object LoupeModes {
    const val CALLOUT: String = "callout"
    const val GLASS: String = "glass"
    val ALL: Set<String> = setOf(CALLOUT, GLASS)
}

object LoupeShapes {
    const val CIRCLE: String = "circle"
    const val ROUNDED_RECT: String = "roundedRect"
    val ALL: Set<String> = setOf(CIRCLE, ROUNDED_RECT)
}

object LoupeBitmapSampling {
    const val SMOOTH: String = "smooth"
    const val NEAREST: String = "nearest"
    val ALL: Set<String> = setOf(SMOOTH, NEAREST)
}
