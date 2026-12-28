package dev.c5inco.charts.compose

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import dev.c5inco.charts.core.ArcNode
import dev.c5inco.charts.core.AreaNode
import dev.c5inco.charts.core.ChartScene
import dev.c5inco.charts.core.ChartSpec
import dev.c5inco.charts.core.DotNode
import dev.c5inco.charts.core.LineNode
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.RectNode
import dev.c5inco.charts.core.RuleNode
import dev.c5inco.charts.core.SceneTween
import dev.c5inco.charts.core.TextNode

// Ciacola addition, not part of upstream compose-charts (see ../../../../../../README.md).

/** How a piece of a [ChartPiecesFrame] arrives as its progress runs from 0 to 1. */
public enum class PieceArrival {
    /** Grows from where it stands on the axis, in its stack or in its pie ([ChartPieceStarts]). */
    Grow,

    /** Fades in where it stands. */
    Fade,

    /** Shows at once as soon as its progress is above 0. */
    Appear,
}

/**
 * [spec] built up piece by piece, for hosts that own the clock (see [ChartFrame]). Every guide,
 * mark and label belongs to the piece [pieceOf] names; each piece is drawn at its own
 * [progressOf] (0 hidden, 1 in place), arriving as [arrival] says. Marks paint in the order of the
 * scene, as in a [ChartFrame], so the last frame of a build is the chart at rest. In an area chart
 * that keeps every line above every fill.
 *
 * [groupOf] names the marks that grow together. It is [pieceOf] unless pieces are split further, for
 * example to hide some of their marks.
 *
 * Scenes compile in place and the pieces are split once per scene; [progressOf] is read only while
 * drawing.
 */
@Composable
public fun ChartPiecesFrame(
    spec: ChartSpec,
    pieceOf: (Node) -> String,
    progressOf: (String) -> Float,
    modifier: Modifier = Modifier,
    arrival: PieceArrival = PieceArrival.Grow,
    style: ChartStyle = ChartStyle.clean(),
    groupOf: (Node) -> String = pieceOf,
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
        val to = remember(spec, size, metrics, texts, fonts) {
            BaseInputs.of(spec, size, metrics, texts, fonts)?.let { SceneInputs(it, null).compileHere() }
        }
        val pieces = remember(to, pieceOf, groupOf) { to?.let { splitPieces(it, pieceOf, ChartPieceStarts(it, groupOf)) }.orEmpty() }
        val paintOrder = remember(to) {
            val order = HashMap<String, Int>()
            to?.marks?.forEachIndexed { index, node -> order.getOrPut(node.key) { index } }
            order
        }
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer()
                .drawBehind {
                    val scene = to ?: return@drawBehind
                    val guides = ArrayList<Node>()
                    val marks = ArrayList<Node>()
                    val labels = ArrayList<Node>()
                    for (piece in pieces) {
                        val p = progressOf(piece.key).coerceIn(0f, 1f)
                        if (p <= 0f) continue
                        val drawn = when {
                            p >= 1f || arrival == PieceArrival.Appear -> piece.scene
                            arrival == PieceArrival.Fade -> piece.scene.faded(p)
                            else -> piece.tween.at(p)
                        }
                        guides += drawn.guides
                        marks += drawn.marks
                        labels += drawn.labels
                    }
                    marks.sortBy { paintOrder[it.key] ?: Int.MAX_VALUE }
                    val frame = scene.copy(guides = guides, marks = marks, labels = labels, leavingMarks = 0)
                    with(painter) { paint(frame, style, { null }, texts) }
                },
        )
    }
}

private class Piece(val key: String, val scene: ChartScene, start: ChartScene) {
    val tween = SceneTween(start, scene)
}

private fun splitPieces(scene: ChartScene, pieceOf: (Node) -> String, starts: ChartPieceStarts): List<Piece> {
    val keys = LinkedHashSet<String>()
    for (layer in listOf(scene.guides, scene.marks, scene.labels)) for (node in layer) keys += pieceOf(node)
    return keys.map { key ->
        val piece = scene.copy(
            guides = scene.guides.filter { pieceOf(it) == key },
            marks = scene.marks.filter { pieceOf(it) == key },
            labels = scene.labels.filter { pieceOf(it) == key },
            leavingMarks = 0,
        )
        Piece(key, piece, starts.startOf(piece))
    }
}

private fun ChartScene.faded(alpha: Float): ChartScene =
    copy(guides = guides.map { it.faded(alpha) }, marks = marks.map { it.faded(alpha) }, labels = labels.map { it.faded(alpha) })

private fun Node.faded(a: Float): Node = when (this) {
    is RuleNode -> copy(alpha = alpha * a)
    is RectNode -> copy(alpha = alpha * a)
    is LineNode -> copy(alpha = alpha * a)
    is AreaNode -> copy(alpha = alpha * a)
    is DotNode -> copy(alpha = alpha * a)
    is ArcNode -> copy(alpha = alpha * a)
    is TextNode -> copy(alpha = alpha * a)
}
