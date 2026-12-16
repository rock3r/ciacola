package dev.sebastiano.ciacola.effects.v2

import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import org.jetbrains.skia.IRect
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.PI

/**
 * Skia image filter for [LiquidDistortion]: a runtime shader that samples the layer at positions
 * pushed by a smooth field of overlapping sine waves.
 */
internal object LiquidDistortionFilter {
    internal const val SKSL: String = """
        uniform shader content;
        uniform float uAmount;
        uniform float uFreq;
        uniform float uPhase;
        uniform float uSeed;
        uniform float2 uOrigin;

        half4 main(float2 p) {
            float2 q = (p + uOrigin) * uFreq;
            float t = uPhase * 6.2831853;
            float s = uSeed * 1.618034;
            float dx = 0.6 * sin(q.y + t + s) + 0.4 * sin(2.3 * q.y - 0.7 * q.x + 1.7 * t + 1.3 * s);
            float dy = 0.6 * sin(1.1 * q.x - t + 0.7 * s) + 0.4 * sin(1.9 * q.x + 0.8 * q.y - 1.3 * t + 2.1 * s);
            return content.eval(p + uAmount * float2(dx, dy));
        }
    """

    /**
     * Builds the filter over [input] (`null` for the layer itself). [originX] and [originY] place
     * the layer inside its text, so the pieces of one text share a single continuous ripple.
     * Returns `null` when the shader is unavailable, in which case the layer draws undistorted.
     *
     * A runtime shader can draw anywhere, so without [crop] Skia evaluates it over the whole clip
     * (the full stage for an unclipped piece). Pass the layer's ink bounds, expanded by the ripple,
     * to keep the work to the pixels it can actually reach.
     */
    fun make(
        distortion: LiquidDistortion,
        originX: Float,
        originY: Float,
        input: ImageFilter?,
        crop: IRect? = null,
    ): ImageFilter? {
        val effect = compileOrGetSkslEffect(SKSL, name = "LiquidDistortion").getOrNull() ?: return null
        val builder = RuntimeShaderBuilder(effect)
        return try {
            builder.uniform("uAmount", distortion.amountPx)
            builder.uniform("uFreq", (2.0 * PI / distortion.wavelengthPx.coerceAtLeast(1f)).toFloat())
            builder.uniform("uPhase", distortion.phase)
            builder.uniform("uSeed", (distortion.seed % 10_000).toFloat())
            builder.uniform("uOrigin", originX, originY)
            val ripple = ImageFilter.makeRuntimeShader(runtimeShaderBuilder = builder, shaderName = "content", input = input)
            if (crop == null) {
                ripple
            } else {
                try {
                    ImageFilter.makeOffset(0f, 0f, ripple, crop)
                } finally {
                    ripple.close()
                }
            }
        } finally {
            builder.close()
        }
    }
}
