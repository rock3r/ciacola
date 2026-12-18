package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.PresentScreenPlanner
import java.awt.GraphicsEnvironment
import java.awt.HeadlessException
import java.awt.Rectangle
import java.awt.Window
import kotlin.math.min

/**
 * What Present shows: the whole [screen], with the [slide] fitted to the deck's aspect ratio and
 * centred in it.
 */
internal data class PresentationStageSize(val screen: DpSize, val slide: DpSize)

/**
 * The sizes that Present uses on [screen] for a deck of [deckSize], or `null` when no screen is known.
 * AWT screen bounds are in the same units as Compose `dp`.
 */
internal fun presentationStageSize(screen: Rectangle?, deckSize: IntSize): PresentationStageSize? {
    if (screen == null || screen.width <= 0 || screen.height <= 0) return null
    if (deckSize.width <= 0 || deckSize.height <= 0) return null
    val fit = min(screen.width.toFloat() / deckSize.width, screen.height.toFloat() / deckSize.height)
    return PresentationStageSize(
        screen = DpSize(screen.width.dp, screen.height.dp),
        slide = DpSize((deckSize.width * fit).dp, (deckSize.height * fit).dp),
    )
}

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
 * The sizes Present would use, on the screen that [PresentScreenPlanner] picks with no remembered
 * choice: the window's own screen when there is one screen, and an external screen when there are
 * more.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberPresentationStageSize(deckSize: IntSize): PresentationStageSize? {
    val window = LocalAwtWindow.current
    return remember(window, deckSize) { presentationStageSize(presentationScreenBounds(window), deckSize) }
}

private fun presentationScreenBounds(window: Window?): Rectangle? {
    val screens = try {
        val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val primary = runCatching { env.defaultScreenDevice }.getOrNull()
        env.screenDevices.mapIndexed { index, device ->
            DisplayScreenInfo(
                id = device.iDstring ?: "display-$index",
                label = "Display ${index + 1}",
                bounds = device.defaultConfiguration.bounds,
                isPrimary = device === primary,
                device = device,
            )
        }
    } catch (_: HeadlessException) {
        emptyList()
    }
    if (screens.size <= 1) return window?.graphicsConfiguration?.bounds ?: screens.firstOrNull()?.bounds
    return PresentScreenPlanner.plan(screens)?.slides?.bounds
}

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
            val slideWidth = stageSize.slide.width.toPx()
            val slideHeight = stageSize.slide.height.toPx()
            if (slideWidth <= 0f || slideHeight <= 0f) return@drawWithContent
            val slideLeft = (stageSize.screen.width.toPx() - slideWidth) / 2f
            val slideTop = (stageSize.screen.height.toPx() - slideHeight) / 2f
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
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .requiredSize(stageSize.screen)
                .drawWithContent { layer.record { this@drawWithContent.drawContent() } },
        ) {
            content()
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
            val stage = IntSize(stageSize.screen.width.roundToPx(), stageSize.screen.height.roundToPx())
            for (y in warmUpTileOffsets(stage.height, size.height.toInt())) {
                for (x in warmUpTileOffsets(stage.width, size.width.toInt())) {
                    translate(-x.toFloat(), -y.toFloat()) { drawLayer(layer) }
                }
            }
            drawRect(coverColor)
        },
    )
}
