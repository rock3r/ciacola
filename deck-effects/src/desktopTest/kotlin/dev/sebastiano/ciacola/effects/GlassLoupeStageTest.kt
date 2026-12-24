package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.theme.DeckThemeProvider
import dev.sebastiano.ciacola.theme.DeckThemes
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.abs
import kotlin.math.sqrt
import dev.sebastiano.ciacola.document.LoupeGlass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Glass loupe render core (#85): the lens re-renders the slide at its zoom instead of upscaling
 * pixels, keeps its anchor still, and samples bitmaps per its `bitmapSampling`.
 */
@OptIn(ExperimentalTestApi::class)
class GlassLoupeStageTest {
    init {
        // Some tests build an ImageBitmap before any Compose test runs: register the graphics
        // stack here so they do not depend on test order.
        dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport.ensureComposeRegistered()
    }

    private val stageW = 640

    /** These tests isolate the render core, so the glass optics are switched off. */
    private val FlatGlass = GlassLensOptics(thickness = 0f)
    private val stageH = 400

    @Test
    fun `geometry centres the lens on the anchor and clamps zoom`() {
        val g = computeGlassLoupeGeometry(
            anchor = Offset(100f, 50f),
            widthPx = 200f,
            shape = GlassLoupeShape.RoundedRect,
            aspectRatio = 2f,
            cornerRadiusPx = 500f,
            zoom = 12f,
            maxZoom = 4f,
        )
        assertEquals(Offset(100f, 50f), g.lensRect.center)
        assertEquals(200f, g.lensRect.width)
        assertEquals(100f, g.lensRect.height)
        assertEquals(50f, g.cornerRadiusPx, "corner radius is capped at half the short side")
        assertEquals(4f, g.zoom)
        assertEquals(Offset(100f, 50f), g.magnify(Offset(100f, 50f)))
        assertEquals(Offset(140f, 50f), g.magnify(Offset(110f, 50f)))
    }

    /** Text magnified by the lens is as sharp as text laid out natively at the zoomed size. */
    @Test
    fun `magnified text keeps native sharpness at 1x 2x and 4x`() {
        for (zoom in listOf(1f, 2f, 4f)) {
            val lens = captureLensText(zoom)
            val native = captureNativeText(zoom)
            val lensSharpness = edgeSharpness(lens)
            val nativeSharpness = edgeSharpness(native)
            assertTrue(
                lensSharpness >= nativeSharpness * 0.8,
                "zoom ${zoom}x: lens sharpness $lensSharpness must match native $nativeSharpness",
            )
        }
        // Control: the metric does catch an upscaled raster, so the parity above means something.
        val upscaled = captureUpscaledRasterText(4f)
        val native4 = edgeSharpness(captureNativeText(4f))
        assertTrue(
            edgeSharpness(upscaled) < native4 * 0.6,
            "an upscaled raster must read as soft (${edgeSharpness(upscaled)} vs native $native4)",
        )
    }

    @Test
    fun `magnified text stays sharp at the in-between zooms of an animated lift`() {
        // Lift drives zoom through fractional values; each must still be a re-render, not a resample.
        for (lift in listOf(0.3, 0.55, 0.8)) {
            val zoom = LoupeGlass.zoomForLift(lift, 4.0).toFloat()
            val lensSharpness = edgeSharpness(captureLensText(zoom))
            val nativeSharpness = edgeSharpness(captureNativeText(zoom))
            assertTrue(
                lensSharpness >= nativeSharpness * 0.8,
                "lift $lift (zoom ${zoom}x): lens sharpness $lensSharpness must match native $nativeSharpness",
            )
        }
    }

    @Test
    fun `anchor stays on the same pixel across a zoom sweep`() = runComposeUiTest {
        var zoom by mutableFloatStateOf(1f)
        val anchor = Offset(250f, 180f)
        setContent {
            stageHost {
                GlassLoupeStage(
                    targetKey = "target",
                    progress = { 1f },
                    optics = { FlatGlass },
                    modifier = Modifier.fillMaxSize(),
                    anchorInStage = { anchor },
                    lensWidth = { 300.dp },
                    zoom = { zoom },
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        // A 6 px red marker centred on the anchor, plus a green one off to the side.
                        Box(Modifier.offset(247.dp, 177.dp).size(6.dp).background(Color.Red).decorate("target"))
                        Box(Modifier.offset(280.dp, 177.dp).size(6.dp).background(Color.Green))
                    }
                }
            }
        }
        for (z in listOf(1f, 1.5f, 2.25f, 3f, 4f)) {
            runOnIdle { zoom = z }
            waitForIdle()
            val pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
            val centroid = centroidOf(pixels) { it.red > 0.8f && it.green < 0.2f && it.blue < 0.2f }
            assertTrue(abs(centroid.x - anchor.x) <= 0.5f && abs(centroid.y - anchor.y) <= 0.5f, "zoom $z: anchor moved to $centroid")
            // Points away from the anchor move outward by exactly the zoom.
            val side = centroidOf(pixels) { it.green > 0.8f && it.red < 0.2f && it.blue < 0.2f }
            assertTrue(abs(side.x - (anchor.x + 33f * z)) <= 0.75f, "zoom $z: side marker at $side")
        }
    }

    @Test
    fun `nearest sampling gives hard pixels inside the lens only`() {
        val smooth = captureCheckerboard(GlassLoupeBitmapSampling.Smooth)
        val nearest = captureCheckerboard(GlassLoupeBitmapSampling.Nearest)
        val lensBox = Box2(260, 150, 380, 250)
        val smoothSoft = countIntermediate(smooth, lensBox)
        val nearestSoft = countIntermediate(nearest, lensBox)
        assertTrue(smoothSoft > 2_000, "smooth sampling interpolates between cells ($smoothSoft soft pixels)")
        assertTrue(nearestSoft < smoothSoft / 10, "nearest sampling keeps hard cell edges ($nearestSoft vs $smoothSoft)")
        // The copy of the image outside the lens is identical in both modes.
        val outside = Box2(20, 20, 84, 84)
        for (y in outside.top until outside.bottom) {
            for (x in outside.left until outside.right) {
                assertEquals(smooth[x, y], nearest[x, y], "outside pixel ($x, $y) changed with lens sampling")
            }
        }
    }

    @Test
    fun `flat glass over uniform content leaves no seam along its rim`() {
        val ink = Color(0xFF3366CC)
        var pixels: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        modifier = Modifier.fillMaxSize(),
                        anchorInStage = { Offset(320.3f, 200.6f) },
                        lensWidth = { 201.dp },
                        shape = GlassLoupeShape.RoundedRect,
                        zoom = { 1.5f },
                        optics = { FlatGlass },
                    ) {
                        Box(Modifier.fillMaxSize().background(ink).decorate("target"))
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val image = pixels!!
        // Magnifying a flat colour shows the same colour, so no pixel may differ, rim included:
        // the lens view is cut to its outline once instead of blending each layer along it.
        for (y in 0 until stageH) {
            for (x in 0 until stageW) {
                assertTrue(channelDiff(image[x, y], ink) < 1.5f / 255f, "seam at ($x, $y): ${image[x, y]}")
            }
        }
    }

    @Test
    fun `flat magnified glass draws nothing outside its round outline`() {
        var pixels: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        modifier = Modifier.fillMaxSize(),
                        anchorInStage = { Offset(320f, 200f) },
                        lensWidth = { 200.dp },
                        shape = GlassLoupeShape.Circle,
                        zoom = { 2f },
                        optics = { FlatGlass },
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.Black).decorate("target")) {
                            // Inside the lens; magnified 2x it would land in the lens box's top-left
                            // corner, outside the circle.
                            Box(Modifier.offset(270.dp, 150.dp).size(10.dp).background(Color.Red))
                        }
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val image = pixels!!
        for (y in 100 until 120) {
            for (x in 220 until 240) {
                assertTrue(image[x, y].red < 0.1f, "magnified content leaked outside the lens at ($x, $y): ${image[x, y]}")
            }
        }
    }

    @Test
    fun `flat unmagnified glass whose fill matches the background is skipped`() {
        val bg = Color(0xFFF0F4FF)
        assertTrue(isGlassLensInvisible(zoom = 1f, thickness = 0f, lensFill = Color.Unspecified, background = bg))
        assertTrue(isGlassLensInvisible(zoom = 1f, thickness = 0f, lensFill = bg, background = bg))
        assertTrue(!isGlassLensInvisible(zoom = 1.01f, thickness = 0f, lensFill = bg, background = bg))
        assertTrue(!isGlassLensInvisible(zoom = 1f, thickness = 0.2f, lensFill = bg, background = bg))
        assertTrue(!isGlassLensInvisible(zoom = 1f, thickness = 0f, lensFill = Color.Red, background = bg))
    }

    @Test
    fun `lens fill shows beneath transparent slide content`() {
        var pixels: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        modifier = Modifier.fillMaxSize(),
                        lensWidth = { 200.dp },
                        zoom = { 2f },
                        optics = { FlatGlass },
                        lensBackgroundColor = Color.Red,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.offset(308.dp, 196.dp).size(8.dp).decorate("target"))
                        }
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val image = pixels!!
        // Empty slide inside the lens shows the lens fill; outside it, the slide background.
        assertEquals(Color.Red, image[342, 200], "lens fill covered by the replayed slide background")
        assertTrue(image[20, 20] != Color.Red, "lens fill leaked outside the lens")
    }

    @Test
    fun `a fading lens keeps the part that reaches past the loupe's frame`() {
        var pixels: PixelMap? = null
        androidx.compose.ui.test.v2.runComposeUiTest {
            setContent {
                stageHost {
                    // The target sits at the right edge of a 200 px loupe, so the lens covers x 140 to 240.
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 0.5f },
                        modifier = Modifier.size(200.dp),
                        lensWidth = { 100.dp },
                        zoom = { 2f },
                        optics = { FlatGlass },
                        lensBackgroundColor = Color.Red,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.offset(180.dp, 90.dp).size(20.dp).decorate("target"))
                        }
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val image = pixels!!
        val inside = image[170, 100]
        assertTrue(channelDiff(inside, image[400, 100]) > 0.2f, "the lens is not drawn at all")
        assertTrue(channelDiff(inside, image[225, 100]) <= 2f / 255f, "lens cut at the frame: ${image[225, 100]} instead of $inside")
    }

    @Test
    fun `nearest sampling leaves bitmaps untouched before emerging and after melting`() {
        val plain = captureCheckerboard(GlassLoupeBitmapSampling.Nearest, progress = 0f)
        val emerging = captureCheckerboard(GlassLoupeBitmapSampling.Nearest, emergence = GlassLoupeEmergence(0f))
        val melted = captureCheckerboard(GlassLoupeBitmapSampling.Nearest, emergence = GlassLoupeEmergence(0f, melting = true))
        for (y in 0 until stageH) for (x in 0 until stageW) {
            assertTrue(channelDiff(plain[x, y], emerging[x, y]) <= 2f / 255f, "emerge start differs at ($x, $y)")
            assertTrue(channelDiff(plain[x, y], melted[x, y]) <= 2f / 255f, "melt end differs at ($x, $y)")
        }
    }

    @Test
    fun `nearest sampling keeps hidden bitmaps hidden`() {
        val board = ImageBitmap(8, 8).also { bmp ->
            val canvas = Canvas(bmp)
            val white = Paint().apply { color = Color.White }
            for (y in 0 until 8) for (x in 0 until 8) {
                if ((x + y) % 2 == 0) canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, white)
            }
        }
        var pixels: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        modifier = Modifier.fillMaxSize(),
                        lensWidth = { 200.dp },
                        zoom = { 4f },
                        optics = { FlatGlass },
                        bitmapSampling = GlassLoupeBitmapSampling.Nearest,
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.DarkGray)) {
                            // A node hidden by its opacity or build: the document applies the
                            // alpha through a graphics layer and reports it to the loupe.
                            Box(
                                Modifier
                                    .offset(296.dp, 184.dp)
                                    .size(32.dp)
                                    .decorate("target")
                                    .loupeVisibilityAlpha { 0f }
                                    .graphicsLayer { alpha = 0f },
                            ) {
                                Image(
                                    bitmap = board,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.fillMaxSize().loupeBitmapSource(board, ContentScale.FillBounds),
                                )
                            }
                        }
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val lens = pixels!!
        for (y in 170 until 230) for (x in 280 until 344) {
            assertEquals(Color.DarkGray, lens[x, y], "hidden bitmap redrawn inside the lens at ($x, $y)")
        }
    }

    @Test
    fun `nearest sampling keeps the clipping of the bitmap's ancestors`() {
        val board = ImageBitmap(8, 8).also { bmp ->
            val canvas = Canvas(bmp)
            val white = Paint().apply { color = Color.White }
            val black = Paint().apply { color = Color.Black }
            for (y in 0 until 8) for (x in 0 until 8) {
                canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, if ((x + y) % 2 == 0) white else black)
            }
        }
        var pixels: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        optics = { FlatGlass },
                        modifier = Modifier.fillMaxSize(),
                        lensWidth = { 200.dp },
                        zoom = { 4f },
                        bitmapSampling = GlassLoupeBitmapSampling.Nearest,
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.DarkGray)) {
                            // A 16 px wide clipping parent shows only the left half of a 32 px image.
                            Box(
                                Modifier
                                    .offset(304.dp, 184.dp)
                                    .size(16.dp, 32.dp)
                                    .decorate("target")
                                    .loupeClipBoundary()
                                    .clipToBounds(),
                            ) {
                                Image(
                                    bitmap = board,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier.requiredSize(32.dp).offset(8.dp, 0.dp).loupeBitmapSource(board, ContentScale.FillBounds),
                                )
                            }
                        }
                    }
                }
            }
            pixels = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        val lens = pixels!!
        // The clipped-away right half, magnified 4x around the target's centre (312, 200), lands
        // at x 344..408: inside the lens it must stay background, as on the slide.
        for (y in 170 until 230) for (x in 350 until 400) {
            assertEquals(Color.DarkGray, lens[x, y], "clipped bitmap pixel leaked into the lens at ($x, $y)")
        }
    }

    /**
     * Spike survey (#85): which non-bitmap content still reaches the lens as 1× pixels. Prints the
     * lens/native sharpness ratio at 4× for each kind of layer; plain text must hold parity.
     */
    @Test
    fun `survey which layers stay sharp under the lens`() {
        val native = edgeSharpness(captureNativeText(4f))
        val cases = linkedMapOf<String, Modifier>(
            "plain" to Modifier,
            "offscreenAlphaLayer" to Modifier.graphicsLayer {
                alpha = 0.99f
                compositingStrategy = CompositingStrategy.Offscreen
            },
            "runtimeShaderRenderEffect" to Modifier.graphicsLayer { renderEffect = identityRuntimeShaderEffect() },
        )
        val ratios = cases.mapValues { (_, layer) -> edgeSharpness(captureLensText(4f, layer)) / native }
        println("GLASS_LOUPE_SHARPNESS_SURVEY ${ratios.entries.joinToString { "${it.key}=${"%.3f".format(it.value)}" }}")
        assertTrue(ratios.getValue("plain") >= 0.8, "plain text must stay sharp: $ratios")
    }

    private fun identityRuntimeShaderEffect(): RenderEffect {
        val effect = RuntimeEffect.makeForShader("uniform shader content; half4 main(float2 p) { return content.eval(p); }")
        val filter = ImageFilter.makeRuntimeShader(
            runtimeShaderBuilder = RuntimeShaderBuilder(effect),
            shaderName = "content",
            input = null,
        )
        return filter.asComposeRenderEffect()
    }

    // region helpers

    private data class Box2(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private val sample = "Hamburgefonstiv 0123"

    private fun captureLensText(zoom: Float, textLayer: Modifier = Modifier): PixelMap {
        var result: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        optics = { FlatGlass },
                        modifier = Modifier.fillMaxSize(),
                        lensWidth = { 620.dp },
                        shape = GlassLoupeShape.RoundedRect,
                        aspectRatio = 620f / 380f,
                        zoom = { zoom },
                        maxZoom = 8f,
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                            BasicText(sample, style = textStyle(12f), modifier = textLayer.decorate("target"))
                        }
                    }
                }
            }
            result = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        return result!!
    }

    private fun captureNativeText(zoom: Float): PixelMap {
        var result: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                        BasicText(sample, style = textStyle(12f * zoom), softWrap = false)
                    }
                }
            }
            result = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        return result!!
    }

    /** The same text rasterised at 1× and drawn [zoom]× bigger with bilinear filtering. */
    private fun captureUpscaledRasterText(zoom: Float): PixelMap {
        var small: ImageBitmap? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    Box(Modifier.size(stageW.dp, stageH.dp).background(Color.Black).testTag("stage"), contentAlignment = Alignment.Center) {
                        BasicText(sample, style = textStyle(12f))
                    }
                }
            }
            small = onNodeWithTag("stage").captureToImage()
        }
        val src = small!!
        val out = ImageBitmap(stageW, stageH)
        val canvas = Canvas(out)
        canvas.drawRect(0f, 0f, stageW.toFloat(), stageH.toFloat(), Paint().apply { color = Color.Black })
        canvas.save()
        canvas.translate(stageW / 2f, stageH / 2f)
        canvas.scale(zoom, zoom)
        canvas.translate(-stageW / 2f, -stageH / 2f)
        canvas.drawImage(src, Offset.Zero, Paint().apply { filterQuality = FilterQuality.Low })
        canvas.restore()
        return out.toPixelMap()
    }

    private fun channelDiff(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue), abs(a.alpha - b.alpha))

    private fun captureCheckerboard(
        sampling: GlassLoupeBitmapSampling,
        progress: Float = 1f,
        emergence: GlassLoupeEmergence = GlassLoupeEmergence.Resting,
    ): PixelMap {
        val board = ImageBitmap(8, 8).also { bmp ->
            val canvas = Canvas(bmp)
            val white = Paint().apply { color = Color.White }
            val black = Paint().apply { color = Color.Black }
            for (y in 0 until 8) for (x in 0 until 8) {
                canvas.drawRect(x.toFloat(), y.toFloat(), x + 1f, y + 1f, if ((x + y) % 2 == 0) white else black)
            }
        }
        var result: PixelMap? = null
        runComposeUiTest {
            setContent {
                stageHost {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { progress },
                        optics = { FlatGlass },
                        modifier = Modifier.fillMaxSize(),
                        lensWidth = { 200.dp },
                        zoom = { 4f },
                        bitmapSampling = sampling,
                        emergence = { emergence },
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.DarkGray)) {
                            listOf(20 to 20, 304 to 184).forEachIndexed { index, (x, y) ->
                                Image(
                                    bitmap = board,
                                    contentDescription = null,
                                    contentScale = ContentScale.FillBounds,
                                    modifier = Modifier
                                        .offset(x.dp, y.dp)
                                        .size(32.dp)
                                        .then(if (index == 1) Modifier.decorate("target") else Modifier)
                                        .loupeBitmapSource(board, ContentScale.FillBounds),
                                )
                            }
                        }
                    }
                }
            }
            result = onNodeWithTag("stage").captureToImage().toPixelMap()
        }
        return result!!
    }

    private fun textStyle(sizePx: Float) = TextStyle(color = Color.White, fontSize = sizePx.sp, fontFamily = FontFamily.SansSerif)

    @androidx.compose.runtime.Composable
    private fun stageHost(content: @androidx.compose.runtime.Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            DeckThemeProvider(DeckThemes.stageDark()) {
                Box(Modifier.size(stageW.dp, stageH.dp).testTag("stage")) { content() }
            }
        }
    }

    private fun luminance(pixels: PixelMap, x: Int, y: Int): Float {
        val c = pixels[x, y]
        return 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
    }

    /**
     * Energy-weighted mean gradient magnitude, `Σ|g|² / Σ|g|`, over the whole image: crisp edges
     * concentrate the luminance step into few large gradients, soft edges spread it into many
     * small ones. Independent of how much text there is. Measured on the band around the text,
     * inside the lens and away from its rim.
     */
    private fun edgeSharpness(pixels: PixelMap): Double {
        var energy = 0.0
        var total = 0.0
        for (y in 140 until 260) {
            for (x in 30 until 610) {
                val gx = (luminance(pixels, x + 1, y) - luminance(pixels, x - 1, y)) / 2f
                val gy = (luminance(pixels, x, y + 1) - luminance(pixels, x, y - 1)) / 2f
                val g = sqrt((gx * gx + gy * gy).toDouble())
                if (g < 0.02) continue
                energy += g * g
                total += g
            }
        }
        return if (total == 0.0) 0.0 else energy / total
    }

    private fun centroidOf(pixels: PixelMap, match: (Color) -> Boolean): Offset {
        var sx = 0.0
        var sy = 0.0
        var n = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            if (match(pixels[x, y])) {
                sx += x + 0.5
                sy += y + 0.5
                n++
            }
        }
        assertTrue(n > 0, "marker not found")
        return Offset((sx / n).toFloat(), (sy / n).toFloat())
    }

    private fun countIntermediate(pixels: PixelMap, box: Box2): Int {
        var n = 0
        for (y in box.top until box.bottom) for (x in box.left until box.right) {
            val l = luminance(pixels, x, y)
            // Neither a white nor a black cell, nor the dark-grey slide background.
            if (l in 0.12f..0.88f && abs(l - luminance0(Color.DarkGray)) > 0.03f) n++
        }
        return n
    }

    private fun luminance0(c: Color): Float = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

    // endregion
}
