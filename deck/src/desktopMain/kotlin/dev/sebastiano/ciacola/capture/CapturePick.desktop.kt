package dev.sebastiano.ciacola.capture

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.render.StagePickElement
import dev.sebastiano.ciacola.document.render.StagePickResult
import kotlinx.serialization.Serializable

/** A point on the stage, in the units of an element's `frame`: a deck of 1920x1080 has its middle at 960,540. */
@Serializable
data class PickPoint(val x: Double, val y: Double) {
    internal fun toOffset(): Offset = Offset(x.toFloat(), y.toFloat())

    /** Why this point cannot be picked on [stage], or `null`. */
    internal fun problem(stage: StageSize): String? =
        if (x >= 0.0 && x < stage.width && y >= 0.0 && y < stage.height) {
            null
        } else {
            "The point ${number(x)},${number(y)} is outside the stage (${stage.width}x${stage.height})"
        }

    private fun number(value: Double): String = value.toString().removeSuffix(".0")
}

/** What a frame shows at one point. */
@Serializable
data class CapturePick(
    /** The point, in stage units. */
    val x: Double,
    val y: Double,
    /** Colour of the pixel at the point in the rendered frame, as `#RRGGBB`. */
    val color: String,
    /** How opaque the colour of a `fadeThroughColor` transition is over the slides. `null` without one. */
    val veilOpacity: Double? = null,
    /** The elements at the point, topmost first. Empty when only the background is there. */
    val elements: List<StagePickElement>,
    /** What [elements] leaves out. `null` when there is nothing to say. */
    val note: String? = null,
)

/** Parses `x,y`, for example `960,540`. */
internal fun parsePickPoint(raw: String): PickPoint {
    val parts = raw.split(',').map { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
    val x = parts.getOrNull(0)
    val y = parts.getOrNull(1)
    require(parts.size == 2 && x != null && y != null) {
        "Invalid --pick value '$raw' (expected x,y in stage units, for example 960,540)"
    }
    return PickPoint(x, y)
}

/** [result] at [point], with the colour read from the frame's [rgba] bytes. */
internal fun capturePick(point: PickPoint, result: StagePickResult, rgba: ByteArray, width: Int, height: Int): CapturePick {
    val column = result.pixel.x.toInt().coerceIn(0, width - 1)
    val row = result.pixel.y.toInt().coerceIn(0, height - 1)
    val at = (row * width + column) * 4
    return CapturePick(
        x = point.x,
        y = point.y,
        color = "#" + (0..2).joinToString("") { "%02X".format(rgba[at + it].toInt() and 0xFF) },
        veilOpacity = result.veilOpacity,
        elements = result.elements,
        note = if (result.underLoupe) "A loupe is at this point. What it magnifies is not checked." else null,
    )
}
