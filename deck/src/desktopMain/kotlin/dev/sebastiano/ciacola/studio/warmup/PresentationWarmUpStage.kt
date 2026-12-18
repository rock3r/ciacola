package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.PresentScreenMemory
import dev.sebastiano.ciacola.presenter.PresentScreenPlanner
import dev.sebastiano.ciacola.presenter.awtDisplayScreens
import java.awt.Rectangle
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * What Present shows, in pixels of the display that shows the slides: the whole [screen], with the
 * [slide] fitted to the deck's aspect ratio and centred in it. [density] is that display's scale (2 on
 * a Retina screen), which Present's window uses when it lays the slides out there.
 */
internal data class PresentationStageSize(val screen: IntSize, val slide: IntSize, val density: Float)

/**
 * The sizes that Present uses on a display with [screen] bounds (in AWT units, the same as Compose
 * `dp`) and [scale] pixels per unit, for a deck of [deckSize]. `null` when no screen is known.
 */
internal fun presentationStageSize(screen: Rectangle?, scale: Float, deckSize: IntSize): PresentationStageSize? {
    if (screen == null || screen.width <= 0 || screen.height <= 0 || scale <= 0f) return null
    if (deckSize.width <= 0 || deckSize.height <= 0) return null
    val screenPx = IntSize((screen.width * scale).roundToInt(), (screen.height * scale).roundToInt())
    val fit = min(screenPx.width.toFloat() / deckSize.width, screenPx.height.toFloat() / deckSize.height)
    return PresentationStageSize(
        screen = screenPx,
        slide = IntSize((deckSize.width * fit).roundToInt(), (deckSize.height * fit).roundToInt()),
        density = scale,
    )
}

/**
 * The sizes Present would use now: on the screen that [PresentScreenPlanner] picks from [screens] and
 * the remembered choice in [memory], as Present itself does when it starts, at that screen's own
 * scale ([scaleOf]). With one screen, or several that mirror each other (AWT then reports one), that
 * is the window's own screen.
 */
internal fun presentationStageFor(
    screens: List<DisplayScreenInfo>,
    memory: PresentScreenMemory?,
    deckSize: IntSize,
    scaleOf: (DisplayScreenInfo) -> Float = ::displayScale,
): PresentationStageSize? {
    val plan = if (memory != null) PresentScreenPlanner.plan(screens, memory) else PresentScreenPlanner.plan(screens)
    val slides = plan?.slides ?: return null
    return presentationStageSize(slides.bounds, scaleOf(slides), deckSize)
}

/** The pixels per AWT unit of [screen]: 2 on a Retina screen, 1 when unknown. */
private fun displayScale(screen: DisplayScreenInfo): Float =
    screen.device?.defaultConfiguration?.defaultTransform?.scaleX?.toFloat()?.takeIf { it > 0f } ?: 1f

/**
 * Where to put a viewport of [viewport] pixels over a stage of [stage] pixels so the copies together
 * cover the whole stage. The first copy starts at 0 and the last one ends at the stage's far edge.
 */
internal fun warmUpTileOffsets(stage: Int, viewport: Int): List<Int> {
    if (stage <= 0 || viewport <= 0) return emptyList()
    if (stage <= viewport) return listOf(0)
    val offsets = ArrayList<Int>()
    var offset = 0
    while (offset + viewport < stage) {
        offsets += offset
        offset += viewport
    }
    offsets += stage - viewport
    return offsets
}

/**
 * The sizes Present would use (see [presentationStageFor]), read again every few seconds, so a screen
 * that is plugged in, removed or changed while the warm-up runs moves the warm-up to it.
 */
@Composable
internal fun rememberPresentationStageSize(deckSize: IntSize, memory: PresentScreenMemory?): PresentationStageSize? {
    val stage by produceState(presentationStageFor(awtDisplayScreens(), memory, deckSize), deckSize, memory) {
        while (true) {
            delay(STAGE_RECHECK_MS)
            value = presentationStageFor(awtDisplayScreens(), memory, deckSize)
        }
    }
    return stage
}

private const val STAGE_RECHECK_MS = 2_000L

/**
 * Lays [content] out at the size of the whole presenting screen and records its drawing into [layer].
 * Then it draws the slide part of [layer] scaled down to fit this box, which is the preview in the
 * Studio notice.
 *
 * The GPU picks how to draw a shape from its size and place on screen. A shader that fills a slide, a
 * large text run or a blur is drawn one way when the slide is a small preview and another way when it
 * fills the screen, and each way needs its own compiled GPU program. Drawing the slide only small
 * would compile the programs for small slides, and Present would still compile its own on the first
 * frame of each slide. So the slide is drawn as Present draws it, centred on a screen-sized stage, into
 * [layer], and [PresentationWarmUpStageUnderlay] draws that layer at full size in the Studio window.
 */
@Composable
internal fun WarmUpStage(layer: GraphicsLayer, stageSize: PresentationStageSize, content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().drawWithContent {
            // The stage below only records into the layer: it draws nothing here itself.
            drawContent()
            val slideWidth = stageSize.slide.width.toFloat()
            val slideHeight = stageSize.slide.height.toFloat()
            if (slideWidth <= 0f || slideHeight <= 0f) return@drawWithContent
            val slideLeft = (stageSize.screen.width - slideWidth) / 2f
            val slideTop = (stageSize.screen.height - slideHeight) / 2f
            val fit = min(size.width / slideWidth, size.height / slideHeight)
            translate((size.width - slideWidth * fit) / 2f, (size.height - slideHeight * fit) / 2f) {
                scale(fit, pivot = Offset.Zero) {
                    clipRect(0f, 0f, slideWidth, slideHeight) {
                        translate(-slideLeft, -slideTop) { drawLayer(layer) }
                    }
                }
            }
        },
    ) {
        // Sized in the presenting display's pixels, and laid out at that display's density, so the slide
        // has the same pixel sizes as in Present even when Studio is on a screen with another scale.
        val presentingDensity = Density(stageSize.density, LocalDensity.current.fontScale)
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .layout { measurable, _ ->
                    val width = stageSize.screen.width
                    val height = stageSize.screen.height
                    val placeable = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { placeable.place(0, 0) }
                }
                .drawWithContent { layer.record { this@drawWithContent.drawContent() } },
        ) {
            CompositionLocalProvider(LocalDensity provides presentingDensity) { content() }
        }
    }
}

/**
 * Draws the warm-up slide at the presenting size under the Studio stage, then paints [coverColor]
 * over it, so nothing of it shows. Put it under the stage, where the window shows [coverColor]: the
 * Studio window then looks exactly as before, while the GPU still compiles the programs Present needs
 * (see [WarmUpStage]). The slide is drawn more than once when it is larger than this box, each time
 * moved, so every part of it falls inside the window once: the GPU skips shapes that are fully out of
 * the window.
 */
@Composable
fun PresentationWarmUpStageUnderlay(warmUp: PresentationWarmUp, coverColor: Color, modifier: Modifier = Modifier) {
    val controller = warmUp.controller
    Box(
        modifier.clipToBounds().drawBehind {
            // The layer's size is not state, and its content changes do not redraw this box: draw
            // it by the stage size, and the window draws whatever the layer holds at each frame.
            val layer = warmUp.stageLayer ?: return@drawBehind
            val stageSize = warmUp.stageSize ?: return@drawBehind
            if (!controller.canRun || layer.isReleased) return@drawBehind
            val stage = stageSize.screen
            for (y in warmUpTileOffsets(stage.height, size.height.toInt())) {
                for (x in warmUpTileOffsets(stage.width, size.width.toInt())) {
                    translate(-x.toFloat(), -y.toFloat()) { drawLayer(layer) }
                }
            }
            drawRect(coverColor)
        },
    )
}
