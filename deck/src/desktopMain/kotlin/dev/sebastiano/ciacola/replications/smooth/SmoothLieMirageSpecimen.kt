package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.asComposeShader
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.effects.compileOrGetSkslEffect
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader as SkiaShader
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.math.PI

const val SMOOTH_LIE_MELT_SHADER_REF: String = "smooth.lieMeltShader"

private const val MIRAGE_LOOP_MS = 12_000L

/** Calm, readable frame used by stills: a gentle haze frozen at a fixed moment, with its reflection. */
private const val MIRAGE_STILL_INTENSITY = 0.55f
private const val MIRAGE_STILL_PHASE = 1.3f

/**
 * Heat-haze mirage over a pre-rasterised text layer.
 *
 * - Rising shimmer bands push pixels sideways; the push grows towards the bottom of the glyphs, like air
 *   heating up over a road.
 * - Below the text, a squashed, inverted copy wavers harder the further it is from the text and fades out.
 *
 * Every time term uses a whole multiple of `uPhase` (one loop period is 2π), so the loop is seamless.
 * At zero intensity the shader returns the layer untouched.
 */
private const val LIE_MIRAGE_SKSL: String = """
uniform shader content;
uniform float2 iResolution;
uniform float uIntensity;
uniform float uPhase;
uniform float uTextTop;
uniform float uTextBottom;

float haze(float2 p, float depth) {
    // Long bands rising through the air, slowly breathing across the width, plus a faint fine flicker.
    float rising = sin(p.y * 0.07 + uPhase * 6.0);
    float bands = 0.65 + 0.35 * sin(p.x * 0.011 - uPhase * 2.0);
    float swell = sin(p.y * 0.031 - p.x * 0.006 + uPhase * 3.0);
    float fine = sin(p.y * 0.19 + p.x * 0.01 + uPhase * 13.0);
    return (rising * bands * 0.75 + swell * 0.35 + fine * 0.12) * depth;
}

half4 main(float2 fragCoord) {
    if (uIntensity <= 0.001) {
        return content.eval(fragCoord);
    }
    float textH = max(uTextBottom - uTextTop, 1.0);

    // Refraction grows from a whisper at the top of the glyphs to its strongest at their feet.
    float rampDown = smoothstep(uTextTop, uTextBottom, fragCoord.y);
    float depth = 0.15 + 0.85 * rampDown * rampDown;
    float dx = haze(fragCoord, depth) * 8.0 * uIntensity;
    // Near the road the air bends light upwards, so the feet of the glyphs stretch and lift slightly.
    float dy = (sin(fragCoord.x * 0.02 + uPhase * 4.0) * 1.4 + 3.0 * rampDown * rampDown) * depth * uIntensity;
    half4 base = content.eval(float2(fragCoord.x + dx, fragCoord.y + dy));

    // Inverted reflection below the baseline: squashed, wavering more with distance, fading out.
    float below = fragCoord.y - uTextBottom;
    if (below <= 0.0) {
        return base;
    }
    float t = below / (textH * 0.7);
    if (t >= 1.0) {
        return base;
    }
    float mirrorY = uTextBottom - below * 1.45;
    float wobble = haze(float2(fragCoord.x, mirrorY), 1.0) * (6.0 + 16.0 * t) * uIntensity;
    float shear = sin(below * 0.05 - uPhase * 5.0) * (2.0 + 7.0 * t) * uIntensity;
    half4 mirrored = content.eval(float2(fragCoord.x + wobble + shear, mirrorY));
    float fade = (1.0 - t) * (1.0 - t) * 0.5 * uIntensity;
    // Thin heat bands break the reflection into slivers, the way a road mirage flickers.
    float slivers = 0.78 + 0.22 * sin(below * 0.32 - uPhase * 9.0);
    half4 reflection = mirrored * half(fade * slivers);
    return base + reflection * (1.0 - base.a);
}
"""

private class LieMirageShaderHolder(effect: RuntimeEffect) {
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint()
    private var currentShader: SkiaShader? = null
    private var retiredShader: SkiaShader? = null

    fun prepare(
        contentShader: SkiaShader,
        widthPx: Float,
        heightPx: Float,
        intensity: Float,
        phase: Float,
        textTop: Float,
        textBottom: Float,
    ): Paint {
        retiredShader?.close()
        retiredShader = currentShader
        builder.child("content", contentShader)
        builder.uniform("iResolution", widthPx, heightPx)
        builder.uniform("uIntensity", intensity)
        builder.uniform("uPhase", phase)
        builder.uniform("uTextTop", textTop)
        builder.uniform("uTextBottom", textBottom)
        val next = builder.makeShader()
        paint.shader = next.asComposeShader()
        currentShader = next
        return paint
    }

    fun close() {
        paint.shader = null
        currentShader?.close()
        currentShader = null
        retiredShader?.close()
        retiredShader = null
        builder.close()
    }
}

private class LieRasterSource(val image: SkiaImage, val shader: SkiaShader) {
    fun close() {
        shader.close()
        image.close()
    }
}

/** Mirage strength for a `melt` track fraction: a crisp beat first, then the haze blooms in. */
internal fun computeLieMirageIntensity(trackFraction: Float): Float =
    smoothstep(0.08f, 0.9f, trackFraction.coerceIn(0f, 1f))

/**
 * `s47` "Everything is a lie": `LIE` in strawberry red dissolving into a heat-haze mirage (SkSL runtime
 * shader over a rasterised text layer). The `melt` track blooms the haze in once the slide is up; the
 * `time` loop drives the shimmer. Stills show a calm frozen haze with its reflection; reduced motion shows
 * the crisp word.
 */
internal fun SpecimenBuilder.registerLieMeltShaderSpecimen() {
    val melt = track(name = "melt", beat = 0, durationMs = 4_500)
    val time = loop(name = "time", label = "Mirage Shimmer", periodMs = MIRAGE_LOOP_MS, perNode = true)

    content {
        val surfaceBg = effectiveBackground ?: SmoothPalette.OliveInk
        // Still comes first: still exports also run with reduced motion on.
        val intensity: Float
        val phase: Float
        when {
            purpose == RenderPurpose.Still -> {
                intensity = MIRAGE_STILL_INTENSITY
                phase = MIRAGE_STILL_PHASE
            }
            reducedMotion -> {
                intensity = 0f
                phase = 0f
            }
            else -> {
                intensity = computeLieMirageIntensity(melt())
                phase = (time().toFloat() / MIRAGE_LOOP_MS.toFloat()) * 2f * PI.toFloat()
            }
        }
        val effect = remember { compileOrGetSkslEffect(LIE_MIRAGE_SKSL).getOrThrow() }
        val holder = remember(effect) { LieMirageShaderHolder(effect) }
        DisposableEffect(holder) {
            onDispose { holder.close() }
        }

        val measurer = rememberTextMeasurer(cacheSize = 2)
        val density = LocalDensity.current
        val lieStyle = remember {
            SmoothFonts.displayStyle(
                sizeSp = 156f,
                weight = FontWeight.Black,
                color = SmoothPalette.StrawberryRed,
                lineHeightSp = 166f,
                letterSpacingSp = 4f,
                textAlign = TextAlign.Center,
            )
        }

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val wPx = with(density) { maxWidth.roundToPx().coerceAtLeast(120) }
                val hPx = with(density) { maxHeight.roundToPx().coerceAtLeast(120) }
                val layout = remember(lieStyle, wPx) { measurer.measure(AnnotatedString("LIE"), style = lieStyle) }
                val top = 8f
                // Glyph extents inside the layer: cap height down to the baseline.
                val textTop = top + layout.getLineTop(0) + (layout.getLineBaseline(0) - layout.getLineTop(0)) * 0.22f
                val textBottom = top + layout.getLineBaseline(0)
                val source = remember(layout, wPx, hPx) {
                    val surf = SkiaSurface.makeRasterN32Premul(wPx, hPx)
                    try {
                        surf.canvas.clear(0)
                        val c: ComposeCanvas = surf.canvas.asComposeCanvas()
                        c.save()
                        c.translate(((wPx - layout.size.width) / 2f).coerceAtLeast(0f), top)
                        TextPainter.paint(c, layout)
                        c.restore()
                        val img = surf.makeImageSnapshot()
                        val sh = img.makeShader(FilterTileMode.DECAL, FilterTileMode.DECAL, SamplingMode.LINEAR)
                        LieRasterSource(img, sh)
                    } finally {
                        surf.close()
                    }
                }
                DisposableEffect(source) {
                    onDispose { source.close() }
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (size.width <= 1f || size.height <= 1f) return@Canvas
                    val paint = holder.prepare(
                        contentShader = source.shader,
                        widthPx = size.width,
                        heightPx = size.height,
                        intensity = intensity,
                        phase = phase,
                        textTop = textTop,
                        textBottom = textBottom,
                    )
                    drawContext.canvas.drawRect(Rect(0f, 0f, size.width, size.height), paint)
                }
            }
        }
    }
}
