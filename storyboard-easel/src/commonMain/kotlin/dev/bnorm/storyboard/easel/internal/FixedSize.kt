package dev.bnorm.storyboard.easel.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

/**
 * Lays out [content] at [size] pixels and scales it to fit the space it gets, on whole pixels: a side
 * that would end inside a pixel is rounded up, or that pixel would show what is behind the content. The
 * content then goes past the other side by a fraction of a pixel, half of it at each end.
 */
@Composable
internal fun FixedSize(
    size: IntSize,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val measurePolicy = remember(size) { FixedSizeMeasurePolicy(size) }
    Layout(
        modifier = modifier,
        content = { Box { content() } },
        measurePolicy = measurePolicy,
    )
}

internal class FixedSizeMeasurePolicy(private val size: IntSize) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        // TODO we need a code path for width and/or height being infinite?
        val constantWidth = size.width
        val constantHeight = size.height
        val maxWidth = constraints.maxWidth
        val maxHeight = constraints.maxHeight

        val layoutWidth: Int
        val layoutHeight: Int
        // Compared as whole numbers, so that the rounded side never exceeds the space.
        if (maxWidth.toLong() * constantHeight < maxHeight.toLong() * constantWidth) {
            layoutWidth = maxWidth
            layoutHeight = ceil(maxWidth.toDouble() * constantHeight / constantWidth).toInt()
        } else {
            layoutWidth = ceil(maxHeight.toDouble() * constantWidth / constantHeight).toInt()
            layoutHeight = maxHeight
        }
        val scale = maxOf(layoutWidth.toFloat() / constantWidth, layoutHeight.toFloat() / constantHeight)

        val fixedConstraints = Constraints.fixed(size.width, size.height)
        val placeable = measurables[0].measure(fixedConstraints)
        return layout(layoutWidth, layoutHeight) {
            placeable.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = scale
                scaleY = scale
                translationX = (layoutWidth - constantWidth * scale) / 2
                translationY = (layoutHeight - constantHeight * scale) / 2
            }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int {
        val constantWidth = size.width
        val constantHeight = size.height
        return height * constantWidth / constantHeight
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int {
        val constantWidth = size.width
        val constantHeight = size.height
        return width * constantHeight / constantWidth
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(
        measurables: List<IntrinsicMeasurable>,
        height: Int,
    ): Int {
        return 0
    }

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(
        measurables: List<IntrinsicMeasurable>,
        width: Int,
    ): Int {
        return 0
    }
}
