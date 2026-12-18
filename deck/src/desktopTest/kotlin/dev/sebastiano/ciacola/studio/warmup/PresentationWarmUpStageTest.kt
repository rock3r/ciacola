package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresentationWarmUpStageTest {
    @Test
    fun `the stage is the whole screen with the slide fitted to the deck aspect ratio`() {
        assertEquals(
            PresentationStageSize(screen = DpSize(1728.dp, 1117.dp), slide = DpSize(1728.dp, 972.dp)),
            presentationStageSize(Rectangle(0, 0, 1728, 1117), IntSize(1280, 720)),
        )
        assertEquals(
            PresentationStageSize(screen = DpSize(1920.dp, 1080.dp), slide = DpSize(1920.dp, 1080.dp)),
            presentationStageSize(Rectangle(100, 0, 1920, 1080), IntSize(1920, 1080)),
        )
        assertEquals(
            PresentationStageSize(screen = DpSize(1920.dp, 1080.dp), slide = DpSize(1440.dp, 1080.dp)),
            presentationStageSize(Rectangle(0, 0, 1920, 1080), IntSize(1024, 768)),
        )
    }

    @Test
    fun `there is no stage without a screen or a deck size`() {
        assertNull(presentationStageSize(null, IntSize(1280, 720)))
        assertNull(presentationStageSize(Rectangle(0, 0, 0, 0), IntSize(1280, 720)))
        assertNull(presentationStageSize(Rectangle(0, 0, 1920, 1080), IntSize(0, 720)))
    }

    @Test
    fun `tiles cover the whole stage and stay inside it`() {
        assertEquals(listOf(0), warmUpTileOffsets(stage = 900, viewport = 1000))
        assertEquals(listOf(0), warmUpTileOffsets(stage = 1000, viewport = 1000))
        assertEquals(listOf(0, 272), warmUpTileOffsets(stage = 972, viewport = 700))
        assertEquals(listOf(0, 1456), warmUpTileOffsets(stage = 3456, viewport = 2000))
        assertEquals(listOf(0, 1000, 1500), warmUpTileOffsets(stage = 2500, viewport = 1000))
        assertEquals(emptyList(), warmUpTileOffsets(stage = 0, viewport = 100))

        for (stage in listOf(1, 99, 100, 101, 250, 999)) {
            val viewport = 100
            val offsets = warmUpTileOffsets(stage, viewport)
            val covered = BooleanArray(stage)
            for (offset in offsets) {
                assertTrue(offset >= 0 && offset + minOf(viewport, stage) <= stage, "tile $offset of stage $stage")
                for (x in offset until minOf(offset + viewport, stage)) covered[x] = true
            }
            assertTrue(covered.all { it }, "stage $stage is fully covered by $offsets")
        }
    }

    @Test
    fun `the underlay leaves the Studio pixels exactly as they were`() {
        val without = render(underlay = false, coverColor = SHELL)
        val with = render(underlay = true, coverColor = SHELL)
        assertEquals(without.toList(), with.toList())
    }

    @Test
    fun `the underlay draws the stage layer under its cover`() {
        // Without a cover, the red stage shows: the underlay really draws it, so the test above is
        // not equal only because nothing was drawn.
        val without = render(underlay = false, coverColor = SHELL)
        val uncovered = render(underlay = true, coverColor = Color.Transparent)
        assertNotEquals(without.toList(), uncovered.toList())
    }

    private fun render(underlay: Boolean, coverColor: Color): IntArray {
        val warmUp = PresentationWarmUp(runningController()) { unusedStoryboard() }
        val scene = ImageComposeScene(width = 200, height = 120, density = Density(1f)) {
            Shell(warmUp, underlay, coverColor)
        }
        try {
            // The second frame draws what the first one recorded.
            scene.render()
            val pixels = scene.render().toComposeImageBitmap().toPixelMap()
            return IntArray(pixels.width * pixels.height) { i -> pixels[i % pixels.width, i / pixels.width].toArgb() }
        } finally {
            scene.close()
        }
    }

    @Composable
    private fun Shell(warmUp: PresentationWarmUp, underlay: Boolean, coverColor: Color) {
        val layer = rememberGraphicsLayer()
        DisposableEffect(layer) {
            warmUp.stageLayer = layer
            warmUp.stageSize = STAGE
            onDispose {}
        }
        Box(Modifier.fillMaxSize().background(SHELL)) {
            if (underlay) PresentationWarmUpStageUnderlay(warmUp, coverColor, Modifier.matchParentSize())
            // The notice preview, which records the stage and draws it small.
            Box(Modifier.align(Alignment.BottomEnd).size(64.dp, 36.dp)) {
                WarmUpStage(layer, STAGE) { Box(Modifier.fillMaxSize().background(Color.Red)) }
            }
        }
    }

    private fun runningController(): PresentationWarmUpController {
        val states = listOf(
            Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = true),
            Animatic.StateDescriptor(1, 1, 0, isBoundaryStart = true, isBoundaryEnd = false),
        )
        return PresentationWarmUpController().apply {
            schedule(PresentationWarmUpPlanner.plan(states))
            check(canRun)
        }
    }

    private companion object {
        val SHELL = Color(0xFF2B2D30)

        /** Larger than the 200 × 120 window, so the underlay draws more than one tile. */
        val STAGE = PresentationStageSize(screen = DpSize(320.dp, 200.dp), slide = DpSize(320.dp, 180.dp))

        fun unusedStoryboard(): Storyboard = error("The test never composes the warm-up storyboard")
    }
}
