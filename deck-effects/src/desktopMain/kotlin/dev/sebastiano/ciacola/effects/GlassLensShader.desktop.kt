package dev.sebastiano.ciacola.effects

import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import org.jetbrains.skia.IRect
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeShaderBuilder

/**
 * Glass optics for an in-place loupe, applied as an image filter to the lens layer that the
 * render core already magnified by re-rendering.
 *
 * Adapted from the `shaders.liquidGlassLens` specimen's `RefractivePill`, minus its
 * magnification term (zoom comes from re-rendering), and simplified for speed: it aims to look
 * plausible, not to be physically exact.
 * - **Core:** everything inside the rim band is returned untouched, after a single sample. This is
 *   most of the lens, so most pixels cost one texture read.
 * - **Rim band:** a barrel-style inward pull that grows towards the silhouette (stronger with a
 *   higher `uIor`), red and blue split a few pixels along the normal (samples that would leave the
 *   lens fall back to green, so nothing fringes outside it), a highlight lit from the top left and
 *   a thin specular lip on the silhouette.
 * - **Outside:** a soft premultiplied-black contact shadow that drops and spreads with `uLift`.
 * - **Meniscus:** while the lens emerges or melts, `uMeniscus` widens the rim band and softens the
 *   silhouette so the glass reads as liquid.
 *
 * Everything scales with `uThickness`; at 0 the filter returns its input unchanged. The output is
 * premultiplied, as Skia requires.
 */
internal val GlassLensSksl: String = """
    uniform shader content;
    uniform float2 uCenter;
    uniform float2 uHalfSize;
    uniform float uCornerRadius;
    uniform float uThickness;
    uniform float uIor;
    uniform float uDispersion;
    uniform float uLift;
    uniform float uShadowStrength;
    uniform float4 uRimColor;
    uniform float uMeniscus;

    float sdRoundedBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + float2(r);
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }

    float lensDistance(float2 coord) {
        return sdRoundedBox(coord - uCenter, uHalfSize, uCornerRadius);
    }

    half4 main(float2 coord) {
        half4 base = content.eval(coord);
        if (uThickness <= 0.0) {
            return base;
        }
        float d = lensDistance(coord);
        // The rim band widens into a liquid meniscus while the lens emerges or melts.
        float bevel = max(min(uHalfSize.x, uHalfSize.y), 1.0) * mix(0.18, 0.48, uMeniscus);
        // Core: no effect at all away from the rim.
        if (d < -bevel) {
            return base;
        }

        // Contact shadow (outside, and blended under the anti-aliased silhouette).
        float shadowBlur = mix(6.0, 30.0, uLift);
        float ds = sdRoundedBox(coord - uCenter - float2(0.0, mix(2.0, 14.0, uLift)), uHalfSize * (1.0 + 0.03 * uLift), uCornerRadius);
        float shadowAlpha = (1.0 - smoothstep(-shadowBlur * 0.25, shadowBlur, ds))
            * uShadowStrength * uThickness * mix(0.42, 0.22, uLift);
        half4 shadow = half4(0.0, 0.0, 0.0, shadowAlpha);
        if (d > 1.0 + 4.0 * uMeniscus) {
            return shadow;
        }

        // Outward normal by central differences.
        float2 n = normalize(float2(
            lensDistance(coord + float2(1.0, 0.0)) - lensDistance(coord - float2(1.0, 0.0)),
            lensDistance(coord + float2(0.0, 1.0)) - lensDistance(coord - float2(0.0, 1.0))) + float2(1e-5, 0.0));

        // 0 at the inner edge of the rim band, 1 at the silhouette.
        float edge = 1.0 - clamp(-d / bevel, 0.0, 1.0);
        float bend = edge * edge * uThickness;

        // Barrel-style inward pull, then a red/blue split along the normal.
        float2 coordG = coord - n * bend * bevel * 0.7 * clamp((uIor - 1.0) * 2.0, 0.0, 2.0);
        float spread = uDispersion * bend;
        float2 coordR = coordG + n * spread;
        float2 coordB = coordG - n * spread;
        if (lensDistance(coordR) > -1.0) { coordR = coordG; }
        if (lensDistance(coordB) > -1.0) { coordB = coordG; }
        half4 g = content.eval(coordG);
        half4 glass = half4(content.eval(coordR).r, g.g, content.eval(coordB).b, g.a);

        // Rim highlight lit from the top left, plus a thin lip on the silhouette.
        float light = 0.35 + 0.65 * max(dot(n, float2(-0.7071, -0.7071)), 0.0);
        float lip = exp(-pow((-d - 1.0) / 1.25, 2.0)) * 0.55;
        float highlight = clamp((pow(edge, 4.0) * 0.45 + lip) * light * uThickness, 0.0, 1.0) * uRimColor.a;
        glass.rgb = mix(glass.rgb, half3(uRimColor.rgb) * glass.a, half(highlight));

        float soft = 0.5 + 4.0 * uMeniscus;
        return mix(shadow, glass, half(smoothstep(soft, -soft, d)));
    }
""".trimIndent()

internal actual class GlassLensEffectCache actual constructor() {
    private var builder: RuntimeShaderBuilder? = null
    private var filter: ImageFilter? = null
    private var retired: ImageFilter? = null
    private var effect: RenderEffect? = null
    private var lastKey: GlassLensUniforms? = null

    actual fun effectFor(uniforms: GlassLensUniforms): RenderEffect? {
        if (uniforms.thickness <= 0f) return null
        if (uniforms == lastKey) return effect
        val b = builder ?: RuntimeShaderBuilder(compileOrGetSkslEffect(GlassLensSksl, name = "GlassLens").getOrThrow()).also { builder = it }
        b.uniform("uCenter", uniforms.centerX, uniforms.centerY)
        b.uniform("uHalfSize", uniforms.halfWidth, uniforms.halfHeight)
        b.uniform("uCornerRadius", uniforms.cornerRadius)
        b.uniform("uThickness", uniforms.thickness)
        b.uniform("uIor", uniforms.ior)
        b.uniform("uDispersion", uniforms.dispersion)
        b.uniform("uLift", uniforms.lift)
        b.uniform("uShadowStrength", uniforms.shadowStrength)
        b.uniform("uRimColor", uniforms.rimRed, uniforms.rimGreen, uniforms.rimBlue, uniforms.rimAlpha)
        b.uniform("uMeniscus", uniforms.meniscus)
        val shader = ImageFilter.makeRuntimeShader(runtimeShaderBuilder = b, shaderName = "content", input = null)
        // Runtime-shader image filters are unbounded: without the crop Skia would run the shader
        // over the whole stage instead of the lens layer.
        val next = try {
            ImageFilter.makeOffset(0f, 0f, shader, IRect.makeWH(uniforms.layerWidth, uniforms.layerHeight))
        } finally {
            shader.close()
        }
        // Keep the previous filter alive for one more frame: the last recorded layer may still use it.
        retired?.close()
        retired = filter
        filter = next
        lastKey = uniforms
        return next.asComposeRenderEffect().also { effect = it }
    }

    actual fun close() {
        retired?.close()
        filter?.close()
        builder?.close()
        retired = null
        filter = null
        builder = null
        effect = null
        lastKey = null
    }
}
