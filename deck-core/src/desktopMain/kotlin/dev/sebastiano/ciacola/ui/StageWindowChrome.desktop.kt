package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * How many window pixels one pixel of a stage overlay covers.
 *
 * Storyboard draws the slide at its own format size and scales the result to fit the window
 * (`FixedSize`), so a stage overlay that is composed inside the slide is scaled with it. Studio
 * chrome on the stage (selection handles, the text toolbar, motion path points) must keep the
 * window's size instead. [StageWindowChrome] measures this factor and undoes it.
 */
@Stable
class StageChromeScale {
    /** Window pixels per overlay pixel. `1` until [StageWindowChrome] has been placed. */
    var windowPxPerOverlayPx: Float by mutableFloatStateOf(1f)
        internal set
}

/**
 * Lays out [content] at the window's density and scale, over a stage overlay that is scaled with
 * the slide.
 *
 * Inside [content], one pixel is one window pixel and [LocalDensity] is the host window's density
 * ([LocalHostWindowDensity]), so a `24.dp` button is 24 dp on the screen at every stage size. The
 * content box covers the overlay, from its top-left corner. A point at `p` overlay pixels is at
 * `p * scale.windowPxPerOverlayPx` in the content. Jewel popups and tooltips that the content opens
 * get the window's density too.
 *
 * Without a host window density (headless tests, or a host that is not a Studio window), the content
 * is composed as it was before, at the overlay's own density and scale, and the factor stays `1`.
 */
@Composable
fun StageWindowChrome(
    scale: StageChromeScale,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val hostDensity = LocalHostWindowDensity.current
    if (hostDensity == null) {
        Box(modifier.fillMaxSize(), content = content)
        return
    }
    Box(modifier.fillMaxSize().windowScaleChrome(scale)) {
        CompositionLocalProvider(LocalDensity provides hostDensity) { content() }
    }
}

/**
 * Measures how much the window scales this box, and lays out its content at window pixels: the
 * content is measured at the window size of the box and drawn with the inverse scale. The factor
 * is read when the box is placed and stored in [scale]; a change lays the box out again and
 * recomposes the readers of [scale] on the next frame.
 */
fun Modifier.windowScaleChrome(scale: StageChromeScale): Modifier = this then WindowScaleChromeElement(scale)

private class WindowScaleChromeElement(private val scale: StageChromeScale) : ModifierNodeElement<WindowScaleChromeNode>() {
    override fun create(): WindowScaleChromeNode = WindowScaleChromeNode(scale)

    override fun update(node: WindowScaleChromeNode) {
        node.scale = scale
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "windowScaleChrome"
    }

    override fun equals(other: Any?): Boolean = other is WindowScaleChromeElement && other.scale === scale

    override fun hashCode(): Int = System.identityHashCode(scale)
}

private class WindowScaleChromeNode(var scale: StageChromeScale) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val factor = scale.windowPxPerOverlayPx
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
        val placeable = measurable.measure(
            Constraints.fixed((width * factor).roundToInt().coerceAtLeast(0), (height * factor).roundToInt().coerceAtLeast(0)),
        )
        return layout(width, height) {
            coordinates?.let { windowScaleOf(it) }?.let { measured ->
                if (abs(measured - factor) > SCALE_EPSILON) scale.windowPxPerOverlayPx = measured
            }
            placeable.placeWithLayer(0, 0) {
                scaleX = 1f / factor
                scaleY = 1f / factor
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }
}

/** Window pixels per local pixel of [coordinates], along its x axis; `null` while it has no width. */
internal fun windowScaleOf(coordinates: LayoutCoordinates): Float? {
    if (!coordinates.isAttached) return null
    val width = coordinates.size.width.toFloat()
    if (width <= 0f) return null
    val origin = coordinates.localToWindow(Offset.Zero)
    val end = coordinates.localToWindow(Offset(width, 0f))
    val measured = hypot(end.x - origin.x, end.y - origin.y) / width
    return measured.takeIf { it.isFinite() && it > 0f }
}

private const val SCALE_EPSILON = 1e-4f
