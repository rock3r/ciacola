package dev.c5inco.charts.compose

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import dev.c5inco.charts.core.ChartScene
import dev.c5inco.charts.core.ChartSpec
import dev.c5inco.charts.core.SceneMotion
import dev.c5inco.charts.core.SceneTween

// Ciacola addition, not part of upstream compose-charts (see ../../../../../../README.md).

/**
 * [spec] drawn at an explicit [progress] (0..1) of its transition, for hosts that own the clock:
 * a presentation timeline that scrubs, steps back and exports frames at fixed times, where
 * [Chart]'s own animation (which starts when the spec changes and runs on the frame clock) cannot
 * be used. From [from]'s scene when given, with the library's keyed tween (matched marks move,
 * new ones grow, removed ones fade); without it, the library's entrance (marks growing in from the
 * baseline, staggered). At 1 it is [spec]'s scene.
 *
 * Scenes compile in place, in the composition that has the size, so the first frame already has
 * them; [progress] is read only while drawing, so stepping it redraws without recomposing. There is
 * no input, focus, tooltip or haptic: the chart is a picture.
 */
@Composable
public fun ChartFrame(
    spec: ChartSpec,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    from: ChartSpec? = null,
    style: ChartStyle = ChartStyle.clean(),
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val textStyles = remember(style) { style.textStyles() }
    val texts = remember(measurer, textStyles) { TextCache(measurer, textStyles) }
    val metrics = remember(style, density) { style.metrics(density) }
    val painter = rememberScenePainter()
    val fonts = texts.fontsRevision()
    BoxWithConstraints(modifier) {
        val size = IntSize(constraints.maxWidth, constraints.maxHeight)
        fun compile(chart: ChartSpec): ChartScene? =
            BaseInputs.of(chart, size, metrics, texts, fonts)?.let { SceneInputs(it, null).compileHere() }
        val to = remember(spec, size, metrics, texts, fonts) { compile(spec) }
        val start = remember(from, to, size, metrics, texts, fonts) {
            if (to == null) null else if (from == null) SceneMotion.reveal(to) else compile(from)
        }
        val tween = remember(start, to) { if (start != null && to != null) SceneTween(start, to) else null }
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer()
                .drawBehind {
                    val scene = tween?.at(progress().coerceIn(0f, 1f)) ?: to ?: return@drawBehind
                    with(painter) { paint(scene, style, { null }, texts) }
                },
        )
    }
}
