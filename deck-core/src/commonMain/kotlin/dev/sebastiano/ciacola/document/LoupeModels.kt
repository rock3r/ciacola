package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Immutable
@Serializable
data class LoupePayload(
    val children: List<NodeSpec> = emptyList(),
    val target: String,
    val zoom: Double = 2.0,
    val diameter: Double? = null,
    val align: String? = null,
    val lensFill: Fill? = null,
    /** [LoupeModes.CALLOUT] (default, side lens with leaders) or [LoupeModes.GLASS] (in-place lens). */
    val mode: String? = null,
    /** Glass only: [LoupeShapes.CIRCLE] (default) or [LoupeShapes.ROUNDED_RECT]. */
    val shape: String? = null,
    /** Glass only: corner radius of a `roundedRect` lens, in slide units. */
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
) {
    val isGlass: Boolean get() = mode == LoupeModes.GLASS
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
