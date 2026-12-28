package dev.sebastiano.ciacola.capture

import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.document.StageSize
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MAX_WIDTH = 1280
private const val MAX_HEIGHT = 720

/**
 * The size of a picture or video of a deck with this [stage] when none is given: the shape of the stage, inside
 * 1280x720, with even sides because the video encoder needs them.
 *
 * The largest even size often leaves an empty line at an edge (9:16 would be 405 pixels wide). A size up to a tenth
 * smaller is used when it matches the stage better.
 */
internal fun defaultPictureSize(stage: StageSize): IntSize {
    val largestHeight = minOf(MAX_HEIGHT.toDouble(), MAX_WIDTH.toDouble() * stage.height / stage.width)
    val tallest = even(largestHeight.toInt() / 2)
    return (tallest downTo even((largestHeight * 0.45).toInt()) step 2)
        .map { height -> IntSize(even((height.toDouble() * stage.width / stage.height / 2).roundToInt()).coerceAtMost(MAX_WIDTH), height) }
        .minBy { abs(it.width.toLong() * stage.height - it.height.toLong() * stage.width).toDouble() / it.height }
}

private fun even(half: Int): Int = half.coerceAtLeast(1) * 2
