package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.text.Text

private val PlaceholderFill = Color(0x3322222A)
private val PlaceholderBorder = Color(0x88FF9F1C)
private val PlaceholderInk = Color(0xFFFF9F1C)
private val PlaceholderPadding = 8.dp

/**
 * How the missing-image placeholder fits a frame (slide units): the text size, and whether the image
 * icon and the "Missing image" label fit above the file name at a readable size. The file name always
 * shows, on one line, and is cut with an ellipsis when it is too long.
 */
internal data class MissingImagePlaceholderLayout(val fontSize: Dp, val showIcon: Boolean, val showLabel: Boolean) {
    companion object {
        /** Heights, in text heights, of the icon, label and file name together; of the label and name; of the name. */
        private const val FULL_LINES = 5.4f
        private const val TWO_LINES = 3.0f
        private const val ONE_LINE = 1.4f
        private const val CHARS_ACROSS = 12f
        /** The smallest text, in slide units, worth showing the icon or the label for. */
        private val MinFullFontSize = 16.dp
        private val MinTwoLineFontSize = 12.dp
        private val MaxFontSize = 32.dp
        private val MinFontSize = 6.dp

        fun of(width: Dp, height: Dp): MissingImagePlaceholderLayout {
            val innerWidth = (width - PlaceholderPadding * 2).coerceAtLeast(0.dp)
            val innerHeight = (height - PlaceholderPadding * 2).coerceAtLeast(0.dp)
            fun sizeFor(lines: Float): Dp = minOf(innerHeight / lines, innerWidth / CHARS_ACROSS, MaxFontSize)
            val full = sizeFor(FULL_LINES)
            if (full >= MinFullFontSize) return MissingImagePlaceholderLayout(full, showIcon = true, showLabel = true)
            val two = sizeFor(TWO_LINES)
            if (two >= MinTwoLineFontSize) return MissingImagePlaceholderLayout(two, showIcon = false, showLabel = true)
            return MissingImagePlaceholderLayout(sizeFor(ONE_LINE).coerceAtLeast(MinFontSize), showIcon = false, showLabel = false)
        }
    }
}

/**
 * What an image element shows when its file cannot be loaded: an image icon, "Missing image" and the
 * file name, sized to the element's frame so that all of it stays inside the frame at any size.
 */
@Composable
internal fun MissingImagePlaceholder(src: String, modifier: Modifier = Modifier) {
    val fileName = src.substringAfterLast('/').ifEmpty { src }
    BoxWithConstraints(
        modifier = modifier
            .background(PlaceholderFill, RoundedCornerShape(6.dp))
            .border(1.dp, PlaceholderBorder, RoundedCornerShape(6.dp))
            .semantics { contentDescription = "Missing image: $src" }
            .testTag("ciacola-missing-image-placeholder"),
        contentAlignment = Alignment.Center,
    ) {
        val layout = MissingImagePlaceholderLayout.of(
            width = if (constraints.hasBoundedWidth) maxWidth else 200.dp,
            height = if (constraints.hasBoundedHeight) maxHeight else 150.dp,
        )
        val fontSize = with(LocalDensity.current) { layout.fontSize.toSp() }
        Column(
            modifier = Modifier.padding(PlaceholderPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(layout.fontSize * 0.3f),
        ) {
            if (layout.showIcon) MissingImageIcon(Modifier.size(layout.fontSize * 1.6f))
            if (layout.showLabel) {
                Text(
                    text = "Missing image",
                    color = PlaceholderInk,
                    fontSize = fontSize,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = fileName,
                color = PlaceholderInk,
                fontSize = fontSize,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A picture outline with a hill and a sun, crossed out. */
@Composable
private fun MissingImageIcon(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = (size.minDimension / 12f).coerceAtLeast(1f)
        val inset = stroke / 2f
        drawRoundRect(
            color = PlaceholderInk,
            topLeft = Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(stroke * 1.5f),
            style = Stroke(width = stroke),
        )
        drawCircle(PlaceholderInk, radius = size.minDimension * 0.09f, center = Offset(size.width * 0.68f, size.height * 0.32f))
        val hill = Path().apply {
            moveTo(size.width * 0.14f, size.height * 0.8f)
            lineTo(size.width * 0.4f, size.height * 0.48f)
            lineTo(size.width * 0.58f, size.height * 0.68f)
            lineTo(size.width * 0.7f, size.height * 0.56f)
            lineTo(size.width * 0.86f, size.height * 0.8f)
        }
        drawPath(hill, PlaceholderInk, style = Stroke(width = stroke, join = StrokeJoin.Round))
        drawLine(PlaceholderInk, Offset(size.width * 0.12f, size.height * 0.12f), Offset(size.width * 0.88f, size.height * 0.88f), strokeWidth = stroke)
    }
}
