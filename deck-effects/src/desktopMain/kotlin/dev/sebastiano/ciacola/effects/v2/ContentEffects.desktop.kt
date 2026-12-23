package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import dev.sebastiano.ciacola.document.EmphasisPresetDeclarations
import dev.sebastiano.ciacola.document.render.NodeVisualOverflow
import dev.sebastiano.ciacola.document.render.unboundedFade
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.util.concurrent.atomic.AtomicLong

/**
 * Applies a full [LayerState] on Desktop Skia, including Skia [ImageFilter.makeBlur],
 * 4×5 [ColorMatrix] filters (`fromDarkness`), and 8-way `Wipe` / `Iris` clipping.
 *
 * With [fadeUnbounded], the alpha is drawn in a layer without bounds instead of on the graphics
 * layer, so content outside the node frame (particles) is not cut off (see [unboundedFade]).
 *
 * [overflow] grows the graphics layer by what the node draws past its frame (a centred stroke, a
 * line head), so the offscreen buffer that an alpha or a filter needs does not cut it off.
 */
fun Modifier.applyLayerState(
    state: LayerState,
    fadeUnbounded: Boolean = false,
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
): Modifier = if (state.isIdentity) this else applyLayerState(fadeUnbounded, overflow) { state }

/**
 * Deferred [applyLayerState] that reads [stateProvider] strictly inside `graphicsLayer` and
 * `drawWithContent` so animated layer frames never trigger recomposition.
 */
fun Modifier.applyLayerState(
    fadeUnbounded: Boolean = false,
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
    stateProvider: () -> LayerState,
): Modifier {
    val filterCache = object {
        var hasCached: Boolean = false
        var blurRadiusPx: Float = 0f
        var colorMatrix: FloatArray? = null
        var distortion: LiquidDistortion? = null
        var originPx: Int = 0
        var renderEffect: RenderEffect? = null

        fun resolve(state: LayerState, originPx: Int): RenderEffect? {
            if (hasCached &&
                blurRadiusPx == state.blurRadiusPx &&
                distortion == state.distortion &&
                (distortion == null || this.originPx == originPx) &&
                ((colorMatrix == null && state.colorMatrix == null) ||
                    (colorMatrix != null && state.colorMatrix != null && colorMatrix.contentEquals(state.colorMatrix)))
            ) {
                return renderEffect
            }
            hasCached = true
            blurRadiusPx = state.blurRadiusPx
            colorMatrix = state.colorMatrix
            distortion = state.distortion
            this.originPx = originPx
            renderEffect = buildSkiaImageFilter(state, originPx)?.asComposeRenderEffect()
            return renderEffect
        }
    }

    return this
        .drawWithContent {
            val state = stateProvider()
            val clip = state.clip
            if (clip is EffectClip.RestBounds) {
                clipRect(
                    left = -clip.padLeft,
                    top = -clip.padTop,
                    right = size.width + clip.padRight,
                    bottom = size.height + clip.padBottom,
                ) {
                    this@drawWithContent.drawContent()
                }
            } else {
                drawContent()
            }
        }
        .graphicsLayer {
            val state = stateProvider()
            alpha = if (fadeUnbounded) 1f else state.alpha.coerceIn(0f, 1f)
            translationX = state.translationX
            translationY = state.translationY
            scaleX = state.scaleX
            scaleY = state.scaleY
            transformOrigin = state.transformOrigin
            rotationZ = state.rotationZ
            rotationX = state.rotationX
            rotationY = state.rotationY
            cameraDistance = if (state.cameraDistance > 0f) state.cameraDistance else DefaultCameraDistance
            overflow.applyTo(this)
            // The outsets shift the recorded content inside the layer; the distortion's wave field
            // shifts back by the same amount, so it stays where it was without them.
            renderEffect = filterCache.resolve(state, if (state.distortion != null) overflow.outsetPx(this) else 0)
        }
        .unboundedFade(fadeUnbounded) { stateProvider().alpha }
        .drawWithContent {
            val state = stateProvider()
            val perspective = state.perspective
            val drawClipped: () -> Unit = {
                when (val clip = state.clip) {
                    EffectClip.None, is EffectClip.RestBounds -> drawContent()
                    is EffectClip.Wipe -> {
                        val path = LayerEffects.buildWipeClipPath(size, clip)
                        clipPath(path) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    is EffectClip.Iris -> {
                        val path = LayerEffects.buildIrisClipPath(size, clip)
                        clipPath(path) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    is EffectClip.Mask -> {
                        clipPath(LayerEffects.buildMaskClipPath(size, clip)) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
            }
            if (perspective != null) {
                val matrix = perspective.skiaMatrix(0f, 0f)
                val pivotX = size.width * state.transformOrigin.pivotFractionX
                val pivotY = size.height * state.transformOrigin.pivotFractionY
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    native.save()
                    native.translate(pivotX, pivotY)
                    native.concat(matrix)
                    native.translate(-pivotX, -pivotY)
                }
                try {
                    drawClipped()
                } finally {
                    drawIntoCanvas { it.nativeCanvas.restore() }
                }
            } else {
                drawClipped()
            }
        }
}

/** [Perspective3D.homography] as a Skia matrix. */
internal fun Perspective3D.skiaMatrix(translationX: Float, translationY: Float): Matrix33 {
    val m = homography(translationX, translationY)
    return Matrix33(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
}

/**
 * Draws the content with [LayerState.perspective] around the layer's transform origin. The layer's
 * own translation, scale and rotation stay on the graphics layer, so they apply flat on top.
 */
private fun Modifier.perspective(state: LayerState): Modifier {
    val perspective = state.perspective ?: return this
    val matrix = perspective.skiaMatrix(0f, 0f)
    return drawWithContent {
        val pivotX = size.width * state.transformOrigin.pivotFractionX
        val pivotY = size.height * state.transformOrigin.pivotFractionY
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.translate(pivotX, pivotY)
            native.concat(matrix)
            native.translate(-pivotX, -pivotY)
        }
        try {
            drawContent()
        } finally {
            drawIntoCanvas { it.nativeCanvas.restore() }
        }
    }
}

private fun buildSkiaImageFilter(state: LayerState, originPx: Int): ImageFilter? {
    val blur = if (state.blurRadiusPx > 0.05f) {
        val sigma = state.blurRadiusPx * 0.57735f
        ImageFilter.makeBlur(sigma, sigma, FilterTileMode.DECAL)
    } else {
        null
    }
    val colorFilter = state.colorMatrix?.takeIf { it.size == 20 }?.let { matrix ->
        ImageFilter.makeColorFilter(
            f = ColorFilter.makeMatrix(ColorMatrix(matrix)),
            input = blur,
            crop = null,
        )
    }
    val base = colorFilter ?: blur
    val distortion = state.distortion ?: return base
    return LiquidDistortionFilter.make(distortion, -originPx.toFloat(), -originPx.toFloat(), base) ?: base
}

/**
 * Production SkSL runtime shaders for Keynote's Content-tier effects (`trace`, `sparkle`, `shimmer`).
 *
 * Each shader samples the rendered node pixels via `uniform shader content;` and converges cleanly:
 * - Enter: transparent `half4(0)` at `uProgress == 0`, exact `content.eval(fragCoord)` at `uProgress == 1`.
 * - Exit: exact `content.eval(fragCoord)` at `uProgress == 0`, transparent `half4(0)` at `uProgress == 1`.
 * - Emphasis (`shimmer`): exact `content.eval(fragCoord)` at both `uProgress == 0` and `uProgress == 1`.
 */
object ContentEffectShaders {
    const val TRACE_SKSL: String = """
        uniform shader content;
        uniform float2 iResolution;
        uniform float uProgress;
        uniform float2 uDir;
        uniform float4 uAccentColor;
        uniform float uIsExit;
        uniform float4 uInk;

        // The sweep runs across the content's ink (uInk: left, top, right, bottom as fractions of
        // the layer), not the whole frame: short text in a wide frame would otherwise be crossed
        // in a fraction of the build and then wait for the sweep to leave the empty frame.
        float2 inkUv(float2 uv) {
            return (uv - uInk.xy) / max(uInk.zw - uInk.xy, float2(0.0001));
        }

        float directionalProj(float2 uv, float2 dir) {
            float2 c0 = float2(0.0, 0.0);
            float2 c1 = float2(1.0, 0.0);
            float2 c2 = float2(0.0, 1.0);
            float2 c3 = float2(1.0, 1.0);
            float p0 = dot(c0, dir);
            float p1 = dot(c1, dir);
            float p2 = dot(c2, dir);
            float p3 = dot(c3, dir);
            float pMin = min(min(p0, p1), min(p2, p3));
            float pMax = max(max(p0, p1), max(p2, p3));
            return (dot(uv, dir) - pMin) / max(pMax - pMin, 0.0001);
        }

        half4 main(float2 fragCoord) {
            float p = clamp(uProgress, 0.0, 1.0);
            half4 src = content.eval(fragCoord);
            if (uIsExit < 0.5) {
                if (p <= 0.0001) return half4(0.0);
                if (p >= 0.9999) return src;
            } else {
                if (p <= 0.0001) return src;
                if (p >= 0.9999) return half4(0.0);
            }

            float2 res = max(iResolution, float2(1.0));
            float2 uv = fragCoord / res;
            float proj = directionalProj(inkUv(uv), normalize(uDir));

            // 8-neighbor alpha silhouette edge detector (2 px kernel for crisp 1080p strokes).
            float stepPx = 1.75;
            float aC = float(src.a);
            float aL = float(content.eval(fragCoord + float2(-stepPx, 0.0)).a);
            float aR = float(content.eval(fragCoord + float2( stepPx, 0.0)).a);
            float aU = float(content.eval(fragCoord + float2(0.0, -stepPx)).a);
            float aD = float(content.eval(fragCoord + float2(0.0,  stepPx)).a);
            float aUL = float(content.eval(fragCoord + float2(-stepPx, -stepPx)).a);
            float aUR = float(content.eval(fragCoord + float2( stepPx, -stepPx)).a);
            float aDL = float(content.eval(fragCoord + float2(-stepPx,  stepPx)).a);
            float aDR = float(content.eval(fragCoord + float2( stepPx,  stepPx)).a);

            float maxA = max(max(max(aL, aR), max(aU, aD)), max(max(aUL, aUR), max(aDL, aDR)));
            float minA = min(min(min(aL, aR), min(aU, aD)), min(min(aUL, aUR), min(aDL, aDR)));
            float edge = clamp((maxA - minA) * 1.45, 0.0, 1.0);

            float traceHead;
            float traceWindow;
            float fillAlpha;
            if (uIsExit < 0.5) {
                // Enter: edge trace sweeps 0..0.75 while interior fills smoothly over 0.60..1.00.
                traceHead = clamp(p / 0.75, 0.0, 1.0);
                traceWindow = smoothstep(traceHead + 0.04, traceHead - 0.02, proj);
                fillAlpha = smoothstep(0.60, 1.00, p);
            } else {
                // Exit: interior fades out 0..0.40, then silhouette trace erases 0.25..1.00.
                fillAlpha = 1.0 - smoothstep(0.0, 0.40, p);
                traceHead = clamp((p - 0.25) / 0.75, 0.0, 1.0);
                traceWindow = smoothstep(traceHead - 0.04, traceHead + 0.02, proj);
            }

            // Bright leading spark right at the advancing trace head along silhouette edges.
            float headProximity = exp(-pow((proj - traceHead) / 0.055, 2.0));
            float sparkActive = smoothstep(0.0, 0.06, p) * (1.0 - smoothstep(0.85, 1.0, p));
            float spark = edge * headProximity * sparkActive;
            float outlineMask = edge * traceWindow * (1.0 - fillAlpha * 0.85);

            float3 accent = uAccentColor.rgb;
            float3 fillPremul = float3(src.rgb) * fillAlpha;
            float3 traceRgb = mix(accent, float3(1.0, 1.0, 1.0), clamp(spark * 0.85, 0.0, 1.0));
            float traceAlpha = clamp(outlineMask * 0.92 + spark * 0.95, 0.0, 1.0);

            float outAlpha = clamp(float(src.a) * fillAlpha + traceAlpha * (1.0 - float(src.a) * fillAlpha), 0.0, 1.0);
            float3 outPremul = fillPremul + traceRgb * traceAlpha * (1.0 - float(src.a) * fillAlpha * 0.5);
            return half4(half3(clamp(outPremul, 0.0, 1.0)), half(outAlpha));
        }
    """

    const val SPARKLE_SKSL: String = """
        uniform shader content;
        uniform float2 iResolution;
        uniform float uProgress;
        uniform float2 uDir;
        uniform float4 uSparkleColor;
        uniform float uSeed;
        uniform float uIsExit;
        uniform float4 uInk;

        // The sweep runs across the content's ink (uInk: left, top, right, bottom as fractions of
        // the layer), not the whole frame: short text in a wide frame would otherwise be crossed
        // in a fraction of the build and then wait for the sweep to leave the empty frame.
        float2 inkUv(float2 uv) {
            return (uv - uInk.xy) / max(uInk.zw - uInk.xy, float2(0.0001));
        }

        float hash21(float2 p) {
            p = fract(p * float2(123.34, 456.21) + uSeed * 0.137);
            p += dot(p, p + 45.32);
            return fract(p.x * p.y);
        }

        float directionalProj(float2 uv, float2 dir) {
            float p0 = 0.0;
            float p1 = dir.x;
            float p2 = dir.y;
            float p3 = dir.x + dir.y;
            float pMin = min(min(p0, p1), min(p2, p3));
            float pMax = max(max(p0, p1), max(p2, p3));
            return (dot(uv, dir) - pMin) / max(pMax - pMin, 0.0001);
        }

        float starGlint(float2 cellUv, float2 center, float size) {
            float2 d = (cellUv - center) / max(size, 0.001);
            float core = exp(-dot(d, d) * 6.0);
            float spikeH = exp(-abs(d.y) * 14.0) * exp(-abs(d.x) * 2.2);
            float spikeV = exp(-abs(d.x) * 14.0) * exp(-abs(d.y) * 2.2);
            return clamp(core + (spikeH + spikeV) * 0.65, 0.0, 1.0);
        }

        half4 main(float2 fragCoord) {
            float p = clamp(uProgress, 0.0, 1.0);
            half4 src = content.eval(fragCoord);
            if (uIsExit < 0.5) {
                if (p <= 0.0001) return half4(0.0);
                if (p >= 0.9999) return src;
            } else {
                if (p <= 0.0001) return src;
                if (p >= 0.9999) return half4(0.0);
            }

            float2 res = max(iResolution, float2(1.0));
            float2 uv = fragCoord / res;
            float proj = directionalProj(inkUv(uv), normalize(uDir));

            // Sweep front slightly wider than [0, 1] so sparkle band clears both edges cleanly.
            float front = mix(-0.18, 1.18, p);
            float reveal = (uIsExit < 0.5)
                ? smoothstep(front + 0.10, front - 0.08, proj)
                : smoothstep(front - 0.10, front + 0.08, proj);

            // Halo around the ink, so the stars gather on and just around the content and never
            // fill the empty frame.
            float nearA = float(src.a);
            for (int i = 0; i < 8; i++) {
                float a = float(i) * 0.785398;
                float2 o = float2(cos(a), sin(a));
                nearA = max(nearA, float(content.eval(fragCoord + o * 9.0).a));
                nearA = max(nearA, 0.6 * float(content.eval(fragCoord + o * 20.0).a));
            }

            // A wide band of stars leads the reveal and trails behind it, as in Keynote's Sparkle.
            float band = exp(-pow((proj - front) / 0.2, 2.0));
            float envelope = smoothstep(0.0, 0.08, p) * (1.0 - smoothstep(0.92, 1.0, p));

            // Two layers of sparse star glints that flare and fade as the band passes.
            float2 gridA = fragCoord / 26.0;
            float2 idA = floor(gridA);
            float2 fA = fract(gridA);
            float hA1 = hash21(idA);
            float hA2 = hash21(idA + 19.7);
            float liveA = step(0.45, hash21(idA + 7.3));
            float twinkleA = pow(0.5 + 0.5 * sin(p * 30.0 + hA1 * 24.0), 2.0);
            float gA = starGlint(fA, float2(0.25 + 0.5 * hA1, 0.25 + 0.5 * hA2), 0.5) * twinkleA * liveA;

            float2 gridB = fragCoord / 15.0 + float2(3.7, 1.3);
            float2 idB = floor(gridB);
            float2 fB = fract(gridB);
            float hB1 = hash21(idB + 53.1);
            float hB2 = hash21(idB + 91.4);
            float liveB = step(0.6, hash21(idB + 11.9));
            float twinkleB = pow(0.5 + 0.5 * sin(p * 38.0 + hB2 * 31.0), 2.0);
            float gB = starGlint(fB, float2(0.25 + 0.5 * hB1, 0.25 + 0.5 * hB2), 0.42) * twinkleB * liveB;

            float glitter = clamp((gA * 1.3 + gB * 0.9) * band * envelope * nearA, 0.0, 1.0);
            float3 glitterColor = mix(uSparkleColor.rgb, float3(1.0, 1.0, 1.0), glitter * 0.65);

            float baseAlpha = float(src.a) * reveal;
            float3 basePremul = float3(src.rgb) * reveal;
            float outAlpha = clamp(baseAlpha + glitter * (1.0 - baseAlpha), 0.0, 1.0);
            float3 outPremul = clamp(basePremul + glitterColor * glitter, 0.0, 1.0);
            return half4(half3(outPremul), half(outAlpha));
        }
    """

    const val SHIMMER_SKSL: String = """
        uniform shader content;
        uniform float2 iResolution;
        uniform float uProgress;
        uniform float2 uDir;
        uniform float4 uHighlightColor;
        uniform float uIntensity;
        uniform float uIsEmphasis;
        uniform float4 uInk;

        // The sweep runs across the content's ink (uInk: left, top, right, bottom as fractions of
        // the layer), not the whole frame: short text in a wide frame would otherwise be crossed
        // in a fraction of the build and then wait for the sweep to leave the empty frame.
        float2 inkUv(float2 uv) {
            return (uv - uInk.xy) / max(uInk.zw - uInk.xy, float2(0.0001));
        }

        float hash21(float2 p) {
            p = fract(p * float2(234.34, 435.345));
            p += dot(p, p + 34.23);
            return fract(p.x * p.y);
        }

        float directionalProj(float2 uv, float2 dir) {
            float p0 = 0.0;
            float p1 = dir.x;
            float p2 = dir.y;
            float p3 = dir.x + dir.y;
            float pMin = min(min(p0, p1), min(p2, p3));
            float pMax = max(max(p0, p1), max(p2, p3));
            return (dot(uv, dir) - pMin) / max(pMax - pMin, 0.0001);
        }

        float glint4(float2 cellUv, float2 center) {
            float2 d = (cellUv - center) * 3.4;
            float core = exp(-dot(d, d) * 5.0);
            float crossH = exp(-abs(d.y) * 16.0) * exp(-abs(d.x) * 1.9);
            float crossV = exp(-abs(d.x) * 16.0) * exp(-abs(d.y) * 1.9);
            return clamp(core + (crossH + crossV) * 0.85, 0.0, 1.0);
        }

        half4 main(float2 fragCoord) {
            float p = clamp(uProgress, 0.0, 1.0);
            half4 src = content.eval(fragCoord);
            if (uIsEmphasis > 0.5) {
                if (p <= 0.0001 || p >= 0.9999) return src;
            } else {
                if (p <= 0.0001) return half4(0.0);
                if (p >= 0.9999) return src;
            }

            float2 res = max(iResolution, float2(1.0));
            float2 uv = fragCoord / res;
            float proj = directionalProj(inkUv(uv), normalize(uDir));

            float sweepCenter = mix(-0.22, 1.22, p);
            float sheenBand = exp(-pow((proj - sweepCenter) / 0.13, 2.0));
            float envelope = smoothstep(0.0, 0.10, p) * (1.0 - smoothstep(0.90, 1.0, p));

            // Crisp 4-point star glints riding the specular sweep across visible content alpha.
            float2 cell = fragCoord / 28.0;
            float2 id = floor(cell);
            float2 f = fract(cell);
            float h1 = hash21(id);
            float h2 = hash21(id + 41.2);
            float starActive = step(0.55, h1);
            float star = glint4(f, float2(0.25 + 0.5 * h1, 0.25 + 0.5 * h2)) * starActive * sheenBand;

            float reveal = (uIsEmphasis > 0.5)
                ? 1.0
                : smoothstep(sweepCenter + 0.14, sweepCenter - 0.10, proj);

            float srcA = float(src.a) * reveal;
            float dim = 1.0 - 0.4 * clamp(uIntensity, 0.0, 1.5) * envelope * (1.0 - sheenBand);
            float3 basePremul = float3(src.rgb) * reveal * dim;
            float highlightAmt = clamp((sheenBand * 0.55 + star * 1.15) * uIntensity * envelope, 0.0, 1.5);
            float3 outPremul = clamp(basePremul + uHighlightColor.rgb * highlightAmt * srcA, 0.0, 1.0);
            return half4(half3(outPremul), half(clamp(srcA, 0.0, 1.0)));
        }
    """

    fun skslFor(effectId: String): String? = when (effectId) {
        BuildEffects.TRACE -> TRACE_SKSL
        BuildEffects.SPARKLE -> SPARKLE_SKSL
        // `sheen` is the shimmer's light band played as an emphasis.
        BuildEffects.SHIMMER, EmphasisPresetDeclarations.SHEEN -> SHIMMER_SKSL
        else -> null
    }
}

/**
 * Pure Skia offscreen evaluator for Content-tier effects (`trace`, `sparkle`, `shimmer`), rendering
 * [sourceImage] through the compiled SkSL `RuntimeShader` into a new raster [SkiaImage].
 */
fun renderContentEffectImage(
    sourceImage: SkiaImage,
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    args: EffectArgs = EffectArgs.Empty,
): SkiaImage {
    val w = sourceImage.width.coerceAtLeast(1)
    val h = sourceImage.height.coerceAtLeast(1)
    val surface = Surface.makeRasterN32Premul(w, h)
    try {
        val sksl = ContentEffectShaders.skslFor(effectId)
            ?: error("Effect '$effectId' is not a Content-tier SkSL effect")
        val runtimeEffect = compileOrGetSkslEffect(sksl, name = effectId).getOrThrow()
        val builder = RuntimeShaderBuilder(runtimeEffect)
        try {
            val contentShader = sourceImage.makeShader(
                tmx = FilterTileMode.CLAMP,
                tmy = FilterTileMode.CLAMP,
                sampling = SamplingMode.LINEAR,
            )
            try {
                bindContentEffectUniforms(
                    builder = builder,
                    effectId = effectId,
                    kind = kind,
                    progress = progress.coerceIn(0f, 1f),
                    width = w.toFloat(),
                    height = h.toFloat(),
                    args = args,
                )
                builder.child("content", contentShader)
                val shader = builder.makeShader()
                try {
                    val paint = SkiaPaint().apply { this.shader = shader }
                    try {
                        surface.canvas.drawRect(SkiaRect.makeWH(w.toFloat(), h.toFloat()), paint)
                    } finally {
                        paint.close()
                    }
                } finally {
                    shader.close()
                }
            } finally {
                contentShader.close()
            }
        } finally {
            builder.close()
        }
        return surface.makeImageSnapshot()
    } finally {
        surface.close()
    }
}

/**
 * Compose modifier applying a Content-tier SkSL shader (`trace`, `sparkle`, `shimmer`) to any child
 * composable via Compose's native `GraphicsLayer` + Skia `ImageFilter.makeRuntimeShader`, so the
 * child is captured at full stage/device resolution without per-frame CPU raster allocations.
 *
 * Prefer the `progress: () -> Float` overload for animated values: it reads progress in the layer
 * phase, so animated frames do not trigger recomposition.
 */
fun Modifier.applyContentEffect(
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    args: EffectArgs = EffectArgs.Empty,
    reducedMotion: Boolean = false,
    curve: CurveV2? = null,
): Modifier {
    val rawP = progress.coerceIn(0f, 1f)
    if (reducedMotion) {
        return applyLayerState(LayerEffects.evaluateDissolve(kind, rawP, curve))
    }

    // Fast-path identity and fully-hidden endpoints without activating a render-effect layer.
    when (kind) {
        EffectBuildKind.Enter -> {
            if (rawP <= 0f) return graphicsLayer { alpha = 0f }
            if (rawP >= 1f) return this
        }
        EffectBuildKind.Exit -> {
            if (rawP <= 0f) return this
            if (rawP >= 1f) return graphicsLayer { alpha = 0f }
        }
        EffectBuildKind.Emphasis -> {
            if (rawP <= 0f || rawP >= 1f) return this
        }
    }

    val sksl = ContentEffectShaders.skslFor(effectId) ?: return this
    compileOrGetSkslEffect(sksl, name = effectId).getOrNull() ?: return this

    return applyContentEffectDynamic(
        effectIdProvider = { effectId },
        kindProvider = { kind },
        progressProvider = { rawP },
        argsProvider = { args },
        reducedMotion = false,
        curveProvider = { curve },
    )
}

/**
 * Deferred [applyContentEffect] reading [progress] inside `graphicsLayer` so animated frames do
 * not trigger recomposition.
 */
fun Modifier.applyContentEffect(
    effectId: String,
    kind: EffectBuildKind,
    progress: () -> Float,
    args: EffectArgs = EffectArgs.Empty,
    reducedMotion: Boolean = false,
    curve: CurveV2? = null,
): Modifier = applyContentEffectDynamic(
    effectIdProvider = { effectId },
    kindProvider = { kind },
    progressProvider = progress,
    argsProvider = { args },
    reducedMotion = reducedMotion,
    curveProvider = { curve },
)

/**
 * Deferred [applyContentEffect] evaluating all effect parameters inside `graphicsLayer`.
 * When [effectIdProvider] returns `null`, the modifier acts as an identity pass-through.
 *
 * The modifier node keeps one [RuntimeShaderBuilder] per compiled effect for its whole lifetime
 * (see [ContentEffectShaderCache]) and only rewrites `uProgress` and `iResolution` on animated
 * frames. The builder is closed when the node detaches.
 *
 * [overflow] grows the effect's layer by what the node draws past its frame (a centred stroke, a
 * line head), so the offscreen buffer the shader reads does not cut it off.
 */
fun Modifier.applyContentEffectDynamic(
    effectIdProvider: () -> String?,
    kindProvider: () -> EffectBuildKind,
    progressProvider: () -> Float,
    argsProvider: () -> EffectArgs,
    reducedMotion: Boolean = false,
    curveProvider: () -> CurveV2? = { null },
    inkProvider: () -> Rect? = { null },
    overflow: NodeVisualOverflow = NodeVisualOverflow.None,
): Modifier = this then ContentEffectElement(
    effectIdProvider = effectIdProvider,
    kindProvider = kindProvider,
    progressProvider = progressProvider,
    argsProvider = argsProvider,
    reducedMotion = reducedMotion,
    curveProvider = curveProvider,
    inkProvider = inkProvider,
    overflow = overflow,
)

private data class ContentEffectElement(
    val effectIdProvider: () -> String?,
    val kindProvider: () -> EffectBuildKind,
    val progressProvider: () -> Float,
    val argsProvider: () -> EffectArgs,
    val reducedMotion: Boolean,
    val curveProvider: () -> CurveV2?,
    val inkProvider: () -> Rect? = { null },
    val overflow: NodeVisualOverflow = NodeVisualOverflow.None,
) : ModifierNodeElement<ContentEffectNode>() {
    override fun create(): ContentEffectNode = ContentEffectNode(this)

    override fun update(node: ContentEffectNode) {
        node.element = this
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "applyContentEffect"
        properties["reducedMotion"] = reducedMotion
    }
}

/**
 * Layout node equivalent to `Modifier.graphicsLayer { ... }` that owns a [ContentEffectShaderCache]
 * for its attached lifetime.
 */
private class ContentEffectNode(element: ContentEffectElement) : Modifier.Node(), LayoutModifierNode {
    private val cache = ContentEffectShaderCache()

    // A new block instance makes the layer re-run it after `update`, like `graphicsLayer {}` does
    // when its lambda changes; state reads inside the block re-run it on their own.
    private var layerBlock: GraphicsLayerScope.() -> Unit = blockFor(element)

    var element: ContentEffectElement = element
        set(value) {
            field = value
            layerBlock = blockFor(value)
        }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0, layerBlock = layerBlock)
        }
    }

    override fun onDetach() {
        cache.close()
    }

    private fun blockFor(element: ContentEffectElement): GraphicsLayerScope.() -> Unit = {
        applyContentEffectLayer(element, cache)
    }
}

private fun GraphicsLayerScope.applyContentEffectLayer(
    element: ContentEffectElement,
    cache: ContentEffectShaderCache,
) {
    element.overflow.applyTo(this)
    val effectId = element.effectIdProvider()
    if (effectId == null) {
        alpha = 1f
        renderEffect = null
        return
    }
    val kind = element.kindProvider()
    val rawP = element.progressProvider().coerceIn(0f, 1f)
    val curve = element.curveProvider()
    if (element.reducedMotion) {
        val dissolved = LayerEffects.evaluateDissolve(kind, rawP, curve)
        alpha = dissolved.alpha.coerceIn(0f, 1f)
        renderEffect = null
        return
    }
    when (kind) {
        EffectBuildKind.Enter -> {
            if (rawP <= 0f) {
                alpha = 0f
                renderEffect = null
                return
            }
            if (rawP >= 1f) {
                alpha = 1f
                renderEffect = null
                return
            }
        }
        EffectBuildKind.Exit -> {
            if (rawP <= 0f) {
                alpha = 1f
                renderEffect = null
                return
            }
            if (rawP >= 1f) {
                alpha = 0f
                renderEffect = null
                return
            }
        }
        EffectBuildKind.Emphasis -> {
            if (rawP <= 0f || rawP >= 1f) {
                alpha = 1f
                renderEffect = null
                return
            }
        }
    }

    val p = if (curve != null) curve.sample(rawP).coerceIn(0f, 1f) else rawP
    val sksl = ContentEffectShaders.skslFor(effectId)
    val effect = sksl?.let { compileOrGetSkslEffect(it, name = effectId).getOrNull() }
    if (effect == null) {
        alpha = 1f
        renderEffect = null
        return
    }
    alpha = 1f
    renderEffect = cache.renderEffectFor(
        effect = effect,
        effectId = effectId,
        kind = kind,
        args = element.argsProvider(),
        progress = p,
        width = size.width.coerceAtLeast(1f),
        height = size.height.coerceAtLeast(1f),
        ink = element.inkProvider() ?: FULL_INK,
        outset = element.overflow.outsetPx(this).toFloat(),
    )
}

/**
 * Reuses one [RuntimeShaderBuilder] per compiled [RuntimeEffect]. Static uniforms (direction,
 * colors, seed, mode flags) are bound only when the effect, kind, or args change; `uProgress` and
 * `iResolution` are rewritten in place on each new frame. Mirrors `GlassLensEffectCache`.
 */
internal class ContentEffectShaderCache {
    private var effect: RuntimeEffect? = null
    private var builder: RuntimeShaderBuilder? = null
    private var boundEffectId: String? = null
    private var boundKind: EffectBuildKind? = null
    private var boundArgs: EffectArgs? = null
    private var lastProgress = Float.NaN
    private var lastWidth = Float.NaN
    private var lastHeight = Float.NaN
    private var lastOutset = Float.NaN
    private var lastInk: Rect? = null
    private var lastRenderEffect: RenderEffect? = null

    /**
     * [width] and [height] are the node frame, and [ink] is in fractions of it. [outset] is how far
     * the layer reaches past the frame on each side: the shader sees the grown layer, so its size and
     * the ink are mapped to that layer and the sweep stays where it is without outsets.
     */
    fun renderEffectFor(
        effect: RuntimeEffect,
        effectId: String,
        kind: EffectBuildKind,
        args: EffectArgs,
        progress: Float,
        width: Float,
        height: Float,
        ink: Rect = FULL_INK,
        outset: Float = 0f,
    ): RenderEffect {
        var b = builder
        if (b == null || this.effect !== effect) {
            b?.close()
            b = RuntimeShaderBuilder(effect)
            contentEffectBuildersCreated.incrementAndGet()
            builder = b
            this.effect = effect
            boundEffectId = null
            lastRenderEffect = null
        }
        if (effectId != boundEffectId || kind != boundKind || (args !== boundArgs && args != boundArgs)) {
            bindStaticContentEffectUniforms(b, effectId, kind, args)
            boundEffectId = effectId
            boundKind = kind
            boundArgs = args
            lastRenderEffect = null
            lastInk = null
        }
        val cached = lastRenderEffect
        val sameLayer = width == lastWidth && height == lastHeight && outset == lastOutset
        if (cached != null && progress == lastProgress && sameLayer && ink == lastInk) {
            return cached
        }
        val layerWidth = width + 2f * outset
        val layerHeight = height + 2f * outset
        if (ink != lastInk || !sameLayer) {
            if (outset == 0f) {
                b.uniform("uInk", ink.left, ink.top, ink.right, ink.bottom)
            } else {
                b.uniform(
                    "uInk",
                    (outset + ink.left * width) / layerWidth,
                    (outset + ink.top * height) / layerHeight,
                    (outset + ink.right * width) / layerWidth,
                    (outset + ink.bottom * height) / layerHeight,
                )
            }
            lastInk = ink
        }
        b.uniform("iResolution", layerWidth, layerHeight)
        b.uniform("uProgress", progress)
        // The image filter snapshots the builder's uniforms, so the builder stays reusable.
        val next = ImageFilter.makeRuntimeShader(
            runtimeShaderBuilder = b,
            shaderName = "content",
            input = null,
        ).asComposeRenderEffect()
        lastProgress = progress
        lastWidth = width
        lastHeight = height
        lastOutset = outset
        lastRenderEffect = next
        return next
    }

    fun close() {
        builder?.close()
        builder = null
        effect = null
        boundEffectId = null
        boundKind = null
        boundArgs = null
        lastRenderEffect = null
        lastProgress = Float.NaN
        lastWidth = Float.NaN
        lastHeight = Float.NaN
        lastOutset = Float.NaN
        lastInk = null
    }
}

/** The whole frame, as ink fractions: the sweep's extent when the content's ink is unknown. */
private val FULL_INK = Rect(0f, 0f, 1f, 1f)

/** Number of [RuntimeShaderBuilder]s created by [ContentEffectShaderCache]; exposed for tests. */
internal val contentEffectBuildersCreated = AtomicLong(0)

private fun bindContentEffectUniforms(
    builder: RuntimeShaderBuilder,
    effectId: String,
    kind: EffectBuildKind,
    progress: Float,
    width: Float,
    height: Float,
    args: EffectArgs,
) {
    builder.uniform("iResolution", width, height)
    builder.uniform("uProgress", progress)
    bindStaticContentEffectUniforms(builder, effectId, kind, args)
}

private fun bindStaticContentEffectUniforms(
    builder: RuntimeShaderBuilder,
    effectId: String,
    kind: EffectBuildKind,
    args: EffectArgs,
) {
    val defaultDir = when (effectId) {
        BuildEffects.SHIMMER, EmphasisPresetDeclarations.SHEEN -> EffectDirection8.TopLeftToBottomRight
        else -> EffectDirection8.LeftToRight
    }
    val dirVec: Offset = args.direction8("direction", defaultDir).unitVector()
    builder.uniform("uDir", dirVec.x, dirVec.y)
    builder.uniform("uInk", 0f, 0f, 1f, 1f)

    when (effectId) {
        BuildEffects.TRACE -> {
            val accent = args.color("accentColor", Color(0xFF8BE9FD))
            builder.uniform("uAccentColor", accent.red, accent.green, accent.blue, accent.alpha)
            builder.uniform("uIsExit", if (kind == EffectBuildKind.Exit) 1f else 0f)
        }
        BuildEffects.SPARKLE -> {
            val sparkle = args.color("sparkleColor", Color(0xFFFFF3B0))
            val seed = (args.long("seed", 1337L) % 10_000L).toFloat()
            builder.uniform("uSparkleColor", sparkle.red, sparkle.green, sparkle.blue, sparkle.alpha)
            builder.uniform("uSeed", seed)
            builder.uniform("uIsExit", if (kind == EffectBuildKind.Exit) 1f else 0f)
        }
        BuildEffects.SHIMMER, EmphasisPresetDeclarations.SHEEN -> {
            val highlight = args.color("highlightColor", Color(0xFFFFFFFF))
            val intensity = args.float("intensity", 1.15f).coerceIn(0f, 3f)
            builder.uniform("uHighlightColor", highlight.red, highlight.green, highlight.blue, highlight.alpha)
            builder.uniform("uIntensity", intensity)
            builder.uniform("uIsEmphasis", if (kind == EffectBuildKind.Emphasis) 1f else 0f)
        }
    }
}
