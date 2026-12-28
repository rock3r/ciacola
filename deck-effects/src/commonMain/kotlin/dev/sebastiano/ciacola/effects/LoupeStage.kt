package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import dev.bnorm.storyboard.layout.decorated.DecoratedContainer
import dev.bnorm.storyboard.layout.decorated.Decoration
import dev.bnorm.storyboard.layout.decorated.DecorationLayout
import dev.bnorm.storyboard.layout.decorated.DecorationScope

/** The content of a loupe, recorded once, and where its elements are. Each lens of the loupe draws from it. */
@Stable
internal class LoupeRecording(val layer: GraphicsLayer) {
    /** The place of the whole loupe. */
    var coordinates: LayoutCoordinates? by mutableStateOf(null)
    private var elements: DecoratedContainer? by mutableStateOf(null)
    val capture: Decoration = Decoration { container -> elements = container }

    /** The element [key] as it is drawn now, or `null` when its clipping parents show nothing of it. */
    fun boxOf(key: Any): Rect? = elements?.getBoundingBox(key)?.takeIf { it != Rect.Zero }
}

/** Collects the bitmaps under a loupe when a lens redraws them ([needed]), otherwise `null`. */
@Composable
internal fun rememberLoupeBitmapRegistry(needed: Boolean): LoupeBitmapRegistry? =
    remember(needed) { if (needed) LoupeBitmapRegistry() else null }

/**
 * Draws [content] and records it, and puts [lens] over it. The [decorations] and the lens are not in the
 * recording, so no lens magnifies them.
 *
 * @param hasGlassLens a glass lens gives [content] its own [bitmapRegistry], also when that is `null`.
 */
@Composable
internal fun LoupeStage(
    modifier: Modifier,
    decorations: List<Decoration>,
    hasGlassLens: Boolean,
    bitmapRegistry: LoupeBitmapRegistry?,
    lens: @Composable BoxScope.(LoupeRecording) -> Unit,
    content: @Composable DecorationScope.() -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val recording = remember(layer) { LoupeRecording(layer) }
    Box(modifier = modifier.onPlaced { recording.coordinates = it }) {
        DecorationLayout(
            modifier = Modifier.fillMaxSize(),
            decorations = decorations + recording.capture,
        ) {
            val decorationScope = this
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // The background stays out of the recording, so the fill of the lens shows
                        // wherever the magnified slide is transparent. It is not drawn here either:
                        // the slide draws its own, which can be a gradient or an image.
                        recording.layer.record {
                            this@drawWithContent.drawContent()
                        }
                        drawLayer(recording.layer)
                    },
            ) {
                if (hasGlassLens) {
                    CompositionLocalProvider(LocalLoupeBitmapRegistry provides bitmapRegistry) {
                        with(decorationScope) { content() }
                    }
                } else {
                    with(decorationScope) { content() }
                }
            }
        }
        lens(recording)
    }
}

/**
 * Two lenses of one loupe, where [outgoing] fades into [incoming] as [share] goes from 0 to 1. It is read
 * only while drawing.
 *
 * The two are added up in one layer, each with its own part of the whole. So where both are solid, their sum
 * is solid too, and the slide does not show through halfway. With one lens faded over the other it would, or
 * the lower lens would have to stay solid to the end and then disappear at once beside the upper one.
 */
@Composable
internal fun BoxScope.LoupeLensCrossFade(
    share: () -> Float,
    outgoing: @Composable BoxScope.() -> Unit,
    incoming: @Composable BoxScope.() -> Unit,
) {
    // A layer of its own, so the fade does not record the content of the loupe again.
    Box(Modifier.fillMaxSize().graphicsLayer {}.lensSumLayer(share)) {
        Box(Modifier.fillMaxSize().lensPart(BlendMode.SrcOver) { 1f - share().coerceIn(0f, 1f) }, content = outgoing)
        Box(Modifier.fillMaxSize().lensPart(BlendMode.Plus) { share().coerceIn(0f, 1f) }, content = incoming)
    }
}

/** At both ends only one lens is drawn, straight on the slide, so those frames are exactly the slides at rest. */
private fun Modifier.lensSumLayer(share: () -> Float): Modifier {
    val paint = Paint()
    return drawWithContent {
        val p = share()
        if (p <= 0f || p >= 1f) drawContent() else drawContentInLayer(paint)
    }
}

private fun Modifier.lensPart(blend: BlendMode, part: () -> Float): Modifier {
    val paint = Paint().apply { blendMode = blend }
    return drawWithContent {
        val p = part()
        when {
            p <= 0f -> Unit
            p >= 1f -> drawContent()
            else -> {
                paint.alpha = p
                drawContentInLayer(paint)
            }
        }
    }
}

/** A lens can reach past the frame of its loupe, so the layer has no bounds. */
private fun ContentDrawScope.drawContentInLayer(paint: Paint) {
    drawContext.canvas.saveLayer(UnboundedLensLayer, paint)
    drawContent()
    drawContext.canvas.restore()
}

private val UnboundedLensLayer = Rect(-1e6f, -1e6f, 1e6f, 1e6f)
