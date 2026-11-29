package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.layout.decorated.DecorationScope
import dev.sebastiano.ciacola.theme.DeckThemeProvider
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Glass loupe shader (#86): flat glass is a no-op, the default glass leaves the core of the lens
 * untouched and only bends, splits and lights the rim, and nothing leaks colour outside the lens.
 */
@OptIn(ExperimentalTestApi::class)
class GlassLensShaderTest {
    private val stage = 480
    private val anchor = Offset(240f, 240f)
    private val radius = 150f

    @Test
    fun `the glass shader compiles`() {
        assertNull(validateSkslShader(GlassLensSksl))
    }

    @Test
    fun `flat glass builds no filter and default glass does`() {
        val cache = GlassLensEffectCache()
        try {
            val geometry = computeGlassLoupeGeometry(anchor, 300f, GlassLoupeShape.Circle, 1f, 0f, 2f, 8f)
            assertNull(cache.effectFor(glassLensUniforms(geometry, Offset.Zero, IntSize(480, 480), GlassLensOptics(thickness = 0f))))
            val effect = cache.effectFor(glassLensUniforms(geometry, Offset.Zero, IntSize(480, 480), GlassLensOptics()))
            assertTrue(effect != null)
            assertTrue(effect === cache.effectFor(glassLensUniforms(geometry, Offset.Zero, IntSize(480, 480), GlassLensOptics())), "same uniforms reuse the filter")
        } finally {
            cache.close()
        }
    }

    @Test
    fun `flat glass is pixel identical to the plain magnified lens`() {
        val flat = capture(GlassLensOptics(thickness = 0f))
        val flatOtherOptics = capture(GlassLensOptics(thickness = 0f, ior = 2.2f, dispersion = 9f, lift = 1f))
        for (y in 0 until stage) for (x in 0 until stage) {
            assertEquals(flat[x, y], flatOtherOptics[x, y], "pixel ($x, $y)")
        }
    }

    @Test
    fun `default glass leaves everything away from the rim untouched`() {
        val flat = capture(GlassLensOptics(thickness = 0f))
        val glass = capture(GlassLensOptics())
        var coreMax = 0f
        var rimChanged = 0
        var rimPixels = 0
        for (y in 0 until stage) for (x in 0 until stage) {
            val r = hypot(x + 0.5f - anchor.x, y + 0.5f - anchor.y) / radius
            val diff = maxChannelDiff(flat[x, y], glass[x, y])
            if (r <= 0.8f) coreMax = maxOf(coreMax, diff)
            if (r in 0.9f..0.98f) {
                rimPixels++
                if (diff > 0.04f) rimChanged++
            }
        }
        assertTrue(coreMax <= 1f / 255f, "everything inside the rim band must match the plain magnified lens, max diff $coreMax")
        assertTrue(rimChanged > rimPixels / 10, "rim must show refraction, dispersion or highlight ($rimChanged of $rimPixels)")
    }

    @Test
    fun `dispersion never puts colour outside the lens`() {
        val glass = capture(GlassLensOptics(dispersion = 8f))
        for (y in 0 until stage) for (x in 0 until stage) {
            val r = hypot(x + 0.5f - anchor.x, y + 0.5f - anchor.y) / radius
            if (r < 1.02f || r > 1.25f) continue
            val c = glass[x, y]
            // Outside the lens there is only the slide (black and white stripes) and the black shadow over it.
            val spread = maxOf(abs(c.red - c.green), abs(c.green - c.blue), abs(c.red - c.blue))
            assertTrue(spread <= 2f / 255f, "colour fringe at ($x, $y): $c")
        }
    }

    private fun maxChannelDiff(a: Color, b: Color): Float =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue), abs(a.alpha - b.alpha))

    @Test
    fun `emergence starts flat, overshoots and settles, melt spreads and thins`() {
        val start = glassEmergenceFrame(GlassLoupeEmergence(0f))
        assertEquals(0f, start.thicknessScale)
        assertEquals(0f, start.zoomMix)
        assertEquals(1f, start.meniscus)
        assertEquals(glassEmergenceFrame(GlassLoupeEmergence.Resting), glassEmergenceFrame(GlassLoupeEmergence(1f, melting = true)))
        val rising = (0..100).map { glassEmergenceFrame(GlassLoupeEmergence(it / 100f)) }
        assertTrue(rising.any { it.widthScale > 1.01f }, "emerge overshoots its resting size")
        assertTrue(rising.zipWithNext().all { (a, b) -> b.zoomMix >= a.zoomMix && b.thicknessScale >= a.thicknessScale })
        val melting = (0..100).map { glassEmergenceFrame(GlassLoupeEmergence(it / 100f, melting = true)) }
        assertTrue(melting.all { it.widthScale >= 1f }, "melt spreads, never shrinks")
        // Pure: the same progress always gives the same frame, so scrubbing back and forth is exact.
        assertEquals(rising[37], glassEmergenceFrame(GlassLoupeEmergence(0.37f)))
    }

    @Test
    fun `a lens that has not emerged yet draws the plain slide`() {
        val plain = capture(GlassLensOptics(), progress = 0f)
        val flat = capture(GlassLensOptics(), emergence = GlassLoupeEmergence(0f))
        val melted = capture(GlassLensOptics(), emergence = GlassLoupeEmergence(0f, melting = true))
        for (y in 0 until stage) for (x in 0 until stage) {
            assertTrue(maxChannelDiff(plain[x, y], flat[x, y]) <= 2f / 255f, "emerge start differs at ($x, $y)")
            assertTrue(maxChannelDiff(plain[x, y], melted[x, y]) <= 2f / 255f, "melt end differs at ($x, $y)")
        }
    }

    @Test
    fun `a lens fill is invisible before emerging and after melting`() {
        val plain = capture(GlassLensOptics(), progress = 0f, stripes = false)
        val flat = capture(GlassLensOptics(), emergence = GlassLoupeEmergence(0f), stripes = false, lensFill = Color.Red)
        val melted = capture(
            GlassLensOptics(),
            emergence = GlassLoupeEmergence(0f, melting = true),
            stripes = false,
            lensFill = Color.Red,
        )
        for (y in 0 until stage) for (x in 0 until stage) {
            assertTrue(maxChannelDiff(plain[x, y], flat[x, y]) <= 2f / 255f, "emerge start shows the fill at ($x, $y)")
            assertTrue(maxChannelDiff(plain[x, y], melted[x, y]) <= 2f / 255f, "melt end shows the fill at ($x, $y)")
        }
    }

    @Test
    fun `half-emerged glass renders a liquid rim without colour outside the lens`() {
        val glass = capture(GlassLensOptics(dispersion = 8f), emergence = GlassLoupeEmergence(0.5f))
        val half = glassEmergenceFrame(GlassLoupeEmergence(0.5f))
        val r0 = radius * half.widthScale
        for (y in 0 until stage) for (x in 0 until stage) {
            val r = hypot(x + 0.5f - anchor.x, y + 0.5f - anchor.y) / r0
            if (r < 1.1f || r > 1.3f) continue
            val c = glass[x, y]
            val spread = maxOf(abs(c.red - c.green), abs(c.green - c.blue), abs(c.red - c.blue))
            assertTrue(spread <= 2f / 255f, "colour fringe at ($x, $y): $c")
        }
    }

    @Test
    fun `a frame renders the same whether reached forwards, backwards or by jumping`() {
        // (zoom, emergence) pairs as a build would produce them; the lens keeps a filter cache, so
        // revisiting a frame after others must still give identical pixels.
        val frames = listOf(
            2f to GlassLoupeEmergence(0.35f),
            2f to GlassLoupeEmergence(1f),
            3.2f to GlassLoupeEmergence.Resting,
            3.2f to GlassLoupeEmergence(0.6f, melting = true),
        )
        val forward = captureSequence(frames)
        val backward = captureSequence(frames.reversed()).reversed()
        val jumped = captureSequence(listOf(frames[2], frames[0], frames[3], frames[1])).let { listOf(it[1], it[3], it[0], it[2]) }
        for (i in frames.indices) {
            for (y in 0 until stage) for (x in 0 until stage) {
                assertEquals(forward[i][x, y], backward[i][x, y], "frame $i backwards differs at ($x, $y)")
                assertEquals(forward[i][x, y], jumped[i][x, y], "frame $i by jumping differs at ($x, $y)")
            }
        }
    }

    private fun captureSequence(frames: List<Pair<Float, GlassLoupeEmergence>>): List<PixelMap> {
        val out = mutableListOf<PixelMap>()
        runComposeUiTest {
            var index by mutableIntStateOf(0)
            setContent {
                host {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { 1f },
                        modifier = Modifier.fillMaxSize(),
                        anchorInStage = { anchor },
                        lensWidth = { (radius * 2).dp },
                        zoom = { frames[index].first },
                        optics = { GlassLensOptics() },
                        emergence = { frames[index].second },
                    ) { slide() }
                }
            }
            for (i in frames.indices) {
                index = i
                waitForIdle()
                out += onNodeWithTag("host").captureToImage().toPixelMap()
            }
        }
        return out
    }

    private fun capture(
        optics: GlassLensOptics,
        progress: Float = 1f,
        emergence: GlassLoupeEmergence = GlassLoupeEmergence.Resting,
        stripes: Boolean = true,
        lensFill: Color = Color.Unspecified,
    ): PixelMap {
        var result: PixelMap? = null
        runComposeUiTest {
            setContent {
                host {
                    GlassLoupeStage(
                        targetKey = "target",
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        anchorInStage = { anchor },
                        lensWidth = { (radius * 2).dp },
                        zoom = { 2f },
                        optics = { optics },
                        emergence = { emergence },
                        lensBackgroundColor = lensFill,
                    ) { slide(stripes) }
                }
            }
            result = onNodeWithTag("host").captureToImage().toPixelMap()
        }
        return result!!
    }

    /** Grey-scale slide: vertical black/white stripes with a colour target in the middle. */
    @Composable
    private fun DecorationScope.slide(stripes: Boolean = true) {
        if (stripes) {
            Row(Modifier.fillMaxSize()) {
                repeat(stage / 24) { i ->
                    Box(Modifier.width(24.dp).fillMaxHeight().background(if (i % 2 == 0) Color.Black else Color.White))
                }
            }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BasicText(
                "glass",
                style = TextStyle(color = Color(0xFFFF2D55), fontSize = 18.sp),
                modifier = Modifier.background(Color(0xFF1E88E5)).decorate("target"),
            )
        }
    }

    @Composable
    private fun host(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            DeckThemeProvider(DeckThemes.stageDark()) {
                Box(Modifier.size(stage.dp).testTag("host")) { content() }
            }
        }
    }
}
