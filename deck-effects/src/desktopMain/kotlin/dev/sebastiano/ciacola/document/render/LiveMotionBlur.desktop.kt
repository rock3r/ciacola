package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode

/** How many times a motion blur drew an element or a slide, for tests. */
internal val motionBlursDrawn = AtomicLong()

internal actual fun Modifier.liveMotionBlur(source: MotionSmearSource): Modifier = this then LiveMotionBlurElement(source)

private data class LiveMotionBlurElement(val source: MotionSmearSource) : ModifierNodeElement<LiveMotionBlurNode>() {
    override fun create() = LiveMotionBlurNode(source)

    override fun update(node: LiveMotionBlurNode) = node.updateSource(source)

    override fun InspectorInfo.inspectableProperties() {
        name = "liveMotionBlur"
    }
}

private class LiveMotionBlurNode(private var source: MotionSmearSource) : Modifier.Node(), DrawModifierNode, LayoutAwareModifierNode {
    private var measuredSize by mutableStateOf(Size.Zero)

    /** Content that is not blurred is drawn again only when its blur begins, not on every frame. */
    private var smear: State<MotionSmear?> = smearState()
    private var filter: MotionBlurFilter? = null

    private fun smearState() = derivedStateOf(structuralEqualityPolicy()) { source.smearOf(measuredSize) }

    fun updateSource(source: MotionSmearSource) {
        this.source = source
        smear = smearState()
        invalidateDraw()
    }

    override fun onRemeasured(size: IntSize) {
        measuredSize = size.toSize()
    }

    override fun onDetach() {
        filter?.close()
        filter = null
    }

    override fun ContentDrawScope.draw() {
        val now = if (source.readsPlaces) source.smearOf(size) else smear.value
        if (now == null) {
            drawContent()
            return
        }
        val blur = filter ?: MotionBlurFilter.create()?.also { filter = it }
        if (blur == null) {
            drawContent()
            return
        }
        val scale = outputScale()
        val paint = blur.paintFor(now, scale)
        val canvas = drawContext.canvas.nativeCanvas
        val restoreTo = canvas.save()
        try {
            now.bounds?.let { canvas.clipRect(it.reachedBy(now)) }
            // The filter works in units of the canvas. Without this, they are stage pixels, and the
            // element would get softer on a screen that shows the stage larger.
            canvas.scale(1f / scale, 1f / scale)
            canvas.saveLayer(null, paint)
            canvas.scale(scale, scale)
            drawContent()
        } finally {
            canvas.restoreToCount(restoreTo)
        }
        motionBlursDrawn.incrementAndGet()
    }

    /** How many output pixels one pixel of this layout takes. */
    private fun outputScale(): Float {
        val coordinates = requireLayoutCoordinates()
        if (!coordinates.isAttached) return 1f
        // A long line keeps the rounding of the positions out of the result.
        val origin = coordinates.localToRoot(Offset.Zero)
        val alongX = (coordinates.localToRoot(Offset(SCALE_PROBE_PX, 0f)) - origin).getDistance() / SCALE_PROBE_PX
        val alongY = (coordinates.localToRoot(Offset(0f, SCALE_PROBE_PX)) - origin).getDistance() / SCALE_PROBE_PX
        val scale = max(alongX, alongY)
        return if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else 1f
    }

    private fun Rect.reachedBy(smear: MotionSmear): SkiaRect {
        val x = abs(smear.dx) / 2
        val y = abs(smear.dy) / 2
        return SkiaRect.makeLTRB(floor(left - x), floor(top - y), ceil(right + x), ceil(bottom + y))
    }

    private companion object {
        const val SCALE_PROBE_PX = 1024f
        const val MIN_SCALE = 0.05f
        const val MAX_SCALE = 256f
    }
}

/**
 * The blur itself: nine samples on a line, more weight in the middle. The weights add up to 1, so a solid
 * area keeps its colour and its opacity.
 *
 * One shader builder and one paint stay with the node. A new blur makes three image filters, and the same
 * blur again makes none.
 */
private class MotionBlurFilter(private val builder: RuntimeShaderBuilder) : AutoCloseable {
    private val paint = Paint()
    private var wayX = Float.NaN
    private var wayY = Float.NaN
    private var slide: Rect? = null

    /** The paint for [smear] on a canvas with [scale] pixels for each unit of the smear. */
    fun paintFor(smear: MotionSmear, scale: Float): Paint {
        val x = smear.dx / 2 * scale
        val y = smear.dy / 2 * scale
        val edges = smear.slide?.let { Rect(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }
        if (x == wayX && y == wayY && edges == slide) return paint
        wayX = x
        wayY = y
        slide = edges
        builder.uniform("way", x, y)
        builder.uniform("isSlide", if (edges != null) 1f else 0f)
        builder.uniform("slide", edges?.left ?: 0f, edges?.top ?: 0f, edges?.right ?: 0f, edges?.bottom ?: 0f)
        // Skia gives a shader only the content inside the clip. The first and the last sample are moved
        // copies of the content, so Skia also draws what is outside the stage. Without them, an element
        // that crosses the edge of the stage would fade out there.
        val ahead = ImageFilter.makeMatrixTransform(Matrix33.makeTranslate(-x, -y), SamplingMode.LINEAR, null)
        val behind = ImageFilter.makeMatrixTransform(Matrix33.makeTranslate(x, y), SamplingMode.LINEAR, null)
        val blur = ImageFilter.makeRuntimeShader(builder, arrayOf("content", "ahead", "behind"), arrayOf(null, ahead, behind))
        paint.imageFilter = blur
        // The paint and the filter keep what they use.
        blur.close()
        ahead.close()
        behind.close()
        return paint
    }

    override fun close() {
        paint.close()
        builder.close()
    }

    companion object {
        /** `null` when the shader does not compile. The content then stays sharp. */
        fun create(): MotionBlurFilter? =
            compileOrGetSkslEffect(MOTION_BLUR_SKSL, name = "LiveMotionBlur").getOrNull()?.let { MotionBlurFilter(RuntimeShaderBuilder(it)) }
    }
}

/**
 * A slide in a transition touches the other slide, so its edge must not become transparent. Its samples
 * stay inside it, and it keeps the opacity that it has without the blur.
 */
internal const val MOTION_BLUR_SKSL: String = """
uniform shader content;
uniform shader ahead;
uniform shader behind;
uniform float2 way;
uniform float isSlide;
uniform float4 slide;

bool isIn(float2 p) {
    return p.x >= slide.x && p.y >= slide.y && p.x <= slide.z && p.y <= slide.w;
}

float4 at(float2 p) {
    if (isSlide > 0.5) p = clamp(p, slide.xy + 1.0, max(slide.zw - 1.0, slide.xy + 1.0));
    return float4(content.eval(p));
}

half4 main(float2 p) {
    if (isSlide > 0.5 && !isIn(p)) return content.eval(p);
    float2 quarter = way * 0.25;
    float4 sum = at(p) * 0.2;
    sum += (at(p + quarter) + at(p - quarter)) * 0.18090170;
    sum += (at(p + quarter * 2.0) + at(p - quarter * 2.0)) * 0.13090170;
    sum += (at(p + quarter * 3.0) + at(p - quarter * 3.0)) * 0.06909830;
    float4 first = isSlide > 0.5 && !isIn(p + way) ? at(p + way) : float4(ahead.eval(p));
    float4 last = isSlide > 0.5 && !isIn(p - way) ? at(p - way) : float4(behind.eval(p));
    sum += (first + last) * 0.01909830;
    if (isSlide > 0.5) sum *= float(content.eval(p).a) / max(sum.a, 0.0001);
    return half4(sum);
}
"""
