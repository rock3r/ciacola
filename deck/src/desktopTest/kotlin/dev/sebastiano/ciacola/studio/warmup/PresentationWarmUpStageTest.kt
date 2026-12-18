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
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.InMemoryPresentScreenMemory
import dev.sebastiano.ciacola.presenter.PresentScreenPlanner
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
    fun `the stage is the whole screen in its own pixels with the slide fitted to the deck`() {
        assertEquals(
            PresentationStageSize(screen = IntSize(3456, 2234), slide = IntSize(3456, 1944), density = 2f),
            presentationStageSize(Rectangle(0, 0, 1728, 1117), 2f, IntSize(1280, 720)),
        )
        assertEquals(
            PresentationStageSize(screen = IntSize(1920, 1080), slide = IntSize(1920, 1080), density = 1f),
            presentationStageSize(Rectangle(100, 0, 1920, 1080), 1f, IntSize(1920, 1080)),
        )
        assertEquals(
            PresentationStageSize(screen = IntSize(1920, 1080), slide = IntSize(1440, 1080), density = 1f),
            presentationStageSize(Rectangle(0, 0, 1920, 1080), 1f, IntSize(1024, 768)),
        )
    }

    @Test
    fun `there is no stage without a screen or a deck size`() {
        assertNull(presentationStageSize(null, 1f, IntSize(1280, 720)))
        assertNull(presentationStageSize(Rectangle(0, 0, 0, 0), 1f, IntSize(1280, 720)))
        assertNull(presentationStageSize(Rectangle(0, 0, 1920, 1080), 1f, IntSize(0, 720)))
        assertNull(presentationStageSize(Rectangle(0, 0, 1920, 1080), 0f, IntSize(1280, 720)))
        assertNull(presentationStageFor(emptyList(), memory = null, deckSize = DECK))
    }

    @Test
    fun `a Retina laptop warming for a 1x external screen uses the external screen's pixels`() {
        val stage = presentationStageFor(listOf(LAPTOP_2X, EXTERNAL_1X), memory = null, deckSize = DECK, scaleOf = ::scaleOf)
        assertEquals(PresentationStageSize(IntSize(1920, 1080), IntSize(1920, 1080), density = 1f), stage)
    }

    @Test
    fun `a 1x laptop warming for a Retina external screen uses the external screen's pixels`() {
        val laptop = LAPTOP_2X.copy(id = "laptop-1x", bounds = Rectangle(0, 0, 1440, 900))
        val external = EXTERNAL_1X.copy(id = "external-2x", bounds = Rectangle(1440, 0, 2560, 1440))
        val scales = mapOf("laptop-1x" to 1f, "external-2x" to 2f)
        val stage = presentationStageFor(listOf(laptop, external), memory = null, deckSize = DECK) { scales.getValue(it.id) }
        assertEquals(PresentationStageSize(IntSize(5120, 2880), IntSize(5120, 2880), density = 2f), stage)
    }

    @Test
    fun `with one screen, or mirrored screens, the stage is that screen at its own scale`() {
        val stage = presentationStageFor(listOf(LAPTOP_2X), memory = null, deckSize = DECK, scaleOf = ::scaleOf)
        assertEquals(PresentationStageSize(IntSize(3456, 2234), IntSize(3456, 1944), density = 2f), stage)
    }

    @Test
    fun `the remembered slides screen wins, as it does for Present`() {
        val screens = listOf(LAPTOP_2X, EXTERNAL_1X)
        val memory = InMemoryPresentScreenMemory(initial = mapOf(PresentScreenPlanner.layoutKey(screens) to LAPTOP_2X.id))
        val stage = presentationStageFor(screens, memory, deckSize = DECK, scaleOf = ::scaleOf)
        assertEquals(PresentationStageSize(IntSize(3456, 2234), IntSize(3456, 1944), density = 2f), stage)
    }

    @Test
    fun `the warm-up slide is laid out in the presenting display's pixels and density`() {
        // Studio on a Retina screen (density 2) warming for a 1x external screen.
        val stage = PresentationStageSize(screen = IntSize(1920, 1080), slide = IntSize(1920, 1080), density = 1f)
        var seenDensity = 0f
        var seenSize = IntSize.Zero
        var layer: GraphicsLayer? = null
        val scene = ImageComposeScene(width = 400, height = 300, density = Density(2f)) {
            val stageLayer = rememberGraphicsLayer().also { layer = it }
            Box(Modifier.size(64.dp, 36.dp)) {
                WarmUpStage(stageLayer, stage) {
                    seenDensity = LocalDensity.current.density
                    Box(Modifier.fillMaxSize().onSizeChanged { seenSize = it }.background(Color.Red))
                }
            }
        }
        val recordedSize = try {
            scene.render()
            scene.render()
            checkNotNull(layer).size
        } finally {
            scene.close()
        }
        assertEquals(1f, seenDensity)
        assertEquals(IntSize(1920, 1080), seenSize)
        assertEquals(IntSize(1920, 1080), recordedSize)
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
        val STAGE = PresentationStageSize(screen = IntSize(320, 200), slide = IntSize(320, 180), density = 1f)

        val DECK = IntSize(1920, 1080)
        val LAPTOP_2X = DisplayScreenInfo("laptop", "Laptop", Rectangle(0, 0, 1728, 1117), isPrimary = true, isBuiltIn = true)
        val EXTERNAL_1X = DisplayScreenInfo("external", "External", Rectangle(1728, 0, 1920, 1080), isPrimary = false, isBuiltIn = false)

        fun scaleOf(screen: DisplayScreenInfo): Float = if (screen.id == "laptop") 2f else 1f

        fun unusedStoryboard(): Storyboard = error("The test never composes the warm-up storyboard")
    }
}
