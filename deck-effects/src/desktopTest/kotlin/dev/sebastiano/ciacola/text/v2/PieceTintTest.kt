package dev.sebastiano.ciacola.text.v2

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.EffectCall
import dev.sebastiano.ciacola.StyledText
import dev.sebastiano.ciacola.TextBuildKind
import dev.sebastiano.ciacola.TextContent
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.document.render.onComposeUiThread
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.MotionPresets
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Surface

/** Colour-matrix pieces drawn from a cached raster match the colour-filter layer they replace. */
class PieceTintTest {

    private val density = Density(2f)
    private val background = 0xFF0E1117.toInt()

    // Other test classes in the same JVM draw tinted text too, so start every test from zero.
    @BeforeTest
    @AfterTest
    fun reset() {
        PieceTint.layerOnlyForTests = false
        PieceTint.clearForTests()
        PieceTint.rastersPaintedForTests = 0
    }

    private fun layout(text: AnnotatedString, style: TextStyle): TextLayoutResult {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        return MagicTextV2TestSupport.createMeasurer(density).measure(text, resolver.resolveTextStyle("Inter", style))
    }

    private fun render(layout: TextLayoutResult, draw: (androidx.compose.ui.graphics.Canvas) -> Unit): ByteArray =
        MagicTextV2TestSupport.renderCanvasToRgba(layout.size.width + 8, layout.size.height + 8, density, clearColorArgb = background) {
            drawIntoCanvas { canvas ->
                canvas.translate(4f, 4f)
                draw(canvas)
            }
        }

    /** The previous rendering: the piece in an offscreen layer with the matrix as an image filter. */
    private fun layered(layout: TextLayoutResult, matrix: FloatArray, alpha: Float) = render(layout) { canvas ->
        val cf = ColorFilter.makeMatrix(ColorMatrix(matrix))
        val filter = ImageFilter.makeColorFilter(cf, null, null)
        SkiaPaint().use { paint ->
            paint.color = ((alpha * 255f + 0.5f).toInt() shl 24)
            paint.imageFilter = filter
            canvas.nativeCanvas.saveLayer(null, paint)
            TextPainter.paint(canvas, layout)
            canvas.nativeCanvas.restore()
        }
        filter.close()
        cf.close()
    }

    /** Draws through the cached path; a steady piece is admitted on its second draw at a key. */
    private fun drawAdmitted(
        canvas: androidx.compose.ui.graphics.Canvas,
        layout: TextLayoutResult,
        bounds: org.jetbrains.skia.Rect,
        matrix: FloatArray,
        alpha: Float,
        paint: SkiaPaint,
    ): Boolean {
        // A refused draw paints nothing, so drawing again is safe.
        return PieceTint.draw(canvas, layout, bounds, matrix, alpha, paint) ||
            PieceTint.draw(canvas, layout, bounds, matrix, alpha, paint)
    }

    private fun direct(layout: TextLayoutResult, matrix: FloatArray, alpha: Float) = render(layout) { canvas ->
        val h = layout.size.height.toFloat()
        val bounds = org.jetbrains.skia.Rect.makeLTRB(-h, -h, layout.size.width + h, h * 2f)
        SkiaPaint().use { paint -> assertTrue(drawAdmitted(canvas, layout, bounds, matrix, alpha, paint)) }
    }

    @Test
    fun `the cached raster with a colour filter matches the colour-filter layer`() {
        val pieces = listOf(
            layout(AnnotatedString("word042"), TextStyle(color = Color.White, fontSize = 16.sp, lineHeight = 22.sp)),
            layout(AnnotatedString("Every"), TextStyle(color = Color.White, fontSize = 72.sp, fontWeight = FontWeight.Bold)),
            layout(AnnotatedString("tinted"), TextStyle(color = Color(0xFF3366CC), fontSize = 40.sp)),
            layout(AnnotatedString("faded"), TextStyle(color = Color(0x99F4F1EA), fontSize = 40.sp)),
        )
        for (piece in pieces) {
            for (tint in listOf(Color(0xFFFF9F0A), Color(0xFF00C2FF), Color.Black)) {
                for (amount in listOf(0.15f, 0.5f, 1f)) {
                    for (alpha in listOf(1f, 0.55f)) {
                        val m = MotionPresets.tintColorMatrix(tint, amount)
                        val diff = MagicTextV2TestSupport.compareRgba(layered(piece, m, alpha), direct(piece, m, alpha), tolerance = 2)
                        assertTrue(diff.maxDelta <= 1, "${piece.layoutInput.text} $tint $amount $alpha: $diff")
                    }
                }
            }
        }
    }

    @Test
    fun `canvases the cached raster cannot reproduce keep the layer`() {
        val piece = layout(AnnotatedString("word042"), TextStyle(color = Color.White, fontSize = 16.sp))
        val m = MotionPresets.tintColorMatrix(Color(0xFFFF9F0A), 0.5f)
        val bounds = org.jetbrains.skia.Rect.makeLTRB(0f, 0f, 10f, 10f)
        render(piece) { canvas ->
            SkiaPaint().use { paint ->
                // No verified ink bounds.
                assertFalse(PieceTint.draw(canvas, piece, null, m, 1f, paint))
                canvas.save()
                canvas.rotate(10f)
                assertFalse(PieceTint.draw(canvas, piece, bounds, m, 1f, paint), "rotated")
                canvas.restore()
                canvas.save()
                canvas.scale(-1f, 1f)
                assertFalse(PieceTint.draw(canvas, piece, bounds, m, 1f, paint), "mirrored")
                canvas.restore()
                canvas.save()
                canvas.scale(1.5f, 1.5f)
                assertTrue(drawAdmitted(canvas, piece, bounds, m, 1f, paint), "scaled is fine")
                canvas.restore()
            }
        }
    }

    @Test
    fun `scaled and sub-pixel offsets match the layer too`() {
        val piece = layout(AnnotatedString("Every"), TextStyle(color = Color.White, fontSize = 40.sp))
        val m = MotionPresets.tintColorMatrix(Color(0xFF00C2FF), 0.6f)
        for ((scale, dx) in listOf(1.5f to 0.25f, 0.75f to 0.6f, 1f to 0.33f)) {
            fun at(draw: (androidx.compose.ui.graphics.Canvas) -> Unit) = render(piece) { c ->
                c.translate(dx, dx / 2f)
                c.scale(scale, scale)
                draw(c)
            }
            val layer = at { c ->
                val cf = ColorFilter.makeMatrix(ColorMatrix(m))
                val filter = ImageFilter.makeColorFilter(cf, null, null)
                SkiaPaint().use { p ->
                    p.imageFilter = filter
                    c.nativeCanvas.saveLayer(null, p)
                    TextPainter.paint(c, piece)
                    c.nativeCanvas.restore()
                }
                filter.close(); cf.close()
            }
            val cached = at { c ->
                val h = piece.size.height.toFloat()
                SkiaPaint().use { p -> assertTrue(drawAdmitted(c, piece, org.jetbrains.skia.Rect.makeLTRB(-h, -h, piece.size.width + h, 2 * h), m, 1f, p)) }
            }
            val diff = MagicTextV2TestSupport.compareRgba(layer, cached, tolerance = 1)
            assertTrue(diff.maxDelta <= 1, "scale $scale dx $dx: $diff")
        }
    }

    @Test
    fun `colorPulse frames through the renderer match the layered rendering and repeat exactly`() {
        compareColorPulse(gpu = null, tolerance = 1)
    }

    @Test
    fun `on the host GPU the cached raster matches the layer too`() {
        val backend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        // No usable GPU (CI, software GL): the raster comparison above still covers the path.
        val gpuName = probeHardwareGpu(backend).description ?: return
        println("PieceTint layer comparison on $gpuName")
        // GPU text and filtering round a little differently from the CPU raster pipeline.
        // The GPU context and the scenes that draw with it live on the event thread.
        onComposeUiThread { backend.withDirectContext { ctx -> compareColorPulse(gpu = ctx, tolerance = 2) } }
    }

    private fun compareColorPulse(gpu: DirectContext?, tolerance: Int) {
        val fast = renderColorPulse(gpu)
        assertTrue(PieceTint.rastersPaintedForTests > 0, "the cached path really ran")
        // The frames really are tinted, or the comparison proves nothing.
        assertTrue(fast.all { MagicTextV2TestSupport.countColoredNonGrayscalePixels(it) > 500 })
        assertContentEquals(fast, renderColorPulse(gpu), "same frames, same pixels")
        PieceTint.layerOnlyForTests = true
        try {
            val layeredFrames = renderColorPulse(gpu)
            for (i in fast.indices) {
                val diff = MagicTextV2TestSupport.compareRgba(layeredFrames[i], fast[i], tolerance = tolerance)
                assertTrue(diff.maxDelta <= tolerance, "frame $i (${if (gpu == null) "raster" else "GPU"}): $diff")
            }
        } finally {
            PieceTint.layerOnlyForTests = false
        }
    }

    private fun assertContentEquals(a: List<ByteArray>, b: List<ByteArray>, message: String) {
        assertEquals(a.size, b.size, message)
        for (i in a.indices) assertContentEquals(a[i], b[i], "$message (frame $i)")
    }

    private fun renderColorPulse(gpu: DirectContext?): List<ByteArray> =
        renderBuild(MotionPresetDeclarations.COLOR_PULSE, TextBuildKind.Action, listOf(150f, 300f, 450f, 700f), EffectArgs(mapOf("cycles" to 2f)), gpu)

    @OptIn(InternalComposeUiApi::class)
    private fun renderBuild(
        effectId: String,
        kind: TextBuildKind,
        times: List<Float>,
        args: EffectArgs = EffectArgs.Empty,
        gpu: DirectContext? = null,
    ): List<ByteArray> = onComposeUiThread {
        // On the event thread, so Compose's delayed rect callbacks cannot run during a frame.
        MagicTextV2TestSupport.ensureComposeRegistered()
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val config = MagicTextV2Config(fontResolver = resolver, stageSizeForEffects = Size(960f, 540f))
        val body = resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = 16.sp, lineHeight = 22.sp))
        val text = StyledText(AnnotatedString(List(60) { "word%03d".format(it) }.joinToString(" ")), body, maxWidth = 900f)
        val slots = TextTokenizer.tokenizeForDelivery(text.text.text, DeliveryBy.Word).map {
            Slot(address = it.address, startMs = 0, durationMs = 900, curve = Curve.Linear, phase = SlotPhase.Enter)
        }
        val effect = EffectCall(effectId = effectId, args = args)
        val frames = times.map { ms ->
            TextContent.Build(text = text, by = DeliveryBy.Word, effect = effect, kind = kind, schedule = PieceSchedule(slots), localMs = ms)
        }
        val renderer = MagicTextV2Renderer()
        val frameIdx = mutableIntStateOf(0)
        val surface = gpu?.let { Surface.makeRenderTarget(it, false, ImageInfo.makeN32Premul(960, 540)) } ?: Surface.makeRasterN32Premul(960, 540)
        val recomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = recomposer, density = density, size = IntSize(960, 540))
        try {
            scene.setContent {
                CompositionLocalProvider(LocalMagicTextV2Config provides config) {
                    renderer.Text(content = { frames[frameIdx.intValue] })
                }
            }
            frames.indices.map { i ->
                frameIdx.intValue = i
                Snapshot.sendApplyNotifications()
                recomposer.performFrame(i * 16_666_667L)
                scene.measureAndLayout()
                surface.canvas.clear(background)
                scene.draw(surface.canvas.asComposeCanvas())
                gpu?.flushAndSubmit(surface, syncCpu = true)
                MagicTextV2TestSupport.readSurfaceRgba(surface, 960, 540)
            }
        } finally {
            scene.close()
            recomposer.close()
            surface.close()
        }
    }

    @Test
    fun `a piece that keeps scaling stays on the layer and never paints a raster`() {
        val piece = layout(AnnotatedString("word042"), TextStyle(color = Color.White, fontSize = 16.sp))
        val m = MotionPresets.tintColorMatrix(Color(0xFFFF9F0A), 0.5f)
        val bounds = org.jetbrains.skia.Rect.makeLTRB(-20f, -20f, piece.size.width + 20f, piece.size.height + 20f)
        render(piece) { canvas ->
            SkiaPaint().use { paint ->
                for (i in 0 until 20) {
                    canvas.save()
                    canvas.scale(0.94f + i * 0.003f, 0.94f + i * 0.003f)
                    assertFalse(PieceTint.draw(canvas, piece, bounds, m, 1f, paint), "frame $i")
                    canvas.restore()
                }
            }
        }
        assertEquals(0, PieceTint.rastersPaintedForTests)
    }

    @Test
    fun `a steady piece paints one raster on its second draw and reuses it`() {
        val piece = layout(AnnotatedString("word042"), TextStyle(color = Color.White, fontSize = 16.sp))
        val bounds = org.jetbrains.skia.Rect.makeLTRB(-20f, -20f, piece.size.width + 20f, piece.size.height + 20f)
        val drawn = ArrayList<Boolean>()
        render(piece) { canvas ->
            SkiaPaint().use { paint ->
                for (i in 0 until 6) {
                    // The tint changes every frame; only the transform decides admission.
                    drawn += PieceTint.draw(canvas, piece, bounds, MotionPresets.tintColorMatrix(Color(0xFFFF9F0A), i / 6f), 1f, paint)
                }
            }
        }
        assertEquals(listOf(false, true, true, true, true, true), drawn)
        assertEquals(1, PieceTint.rastersPaintedForTests)
    }

    @Test
    fun `a fromDarkness sweep through the renderer never rebuilds rasters`() {
        val frames = renderBuild(dev.sebastiano.ciacola.effects.v2.BuildEffects.FROM_DARKNESS, TextBuildKind.In, listOf(100f, 200f, 300f, 400f, 500f, 600f))
        assertTrue(frames.all { MagicTextV2TestSupport.countInkPixels(it) > 0 })
        assertEquals(0, PieceTint.rastersPaintedForTests, "fromDarkness scales every frame, so it keeps the layer")
    }
}
