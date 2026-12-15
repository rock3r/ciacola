package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt

/**
 * One line of text that changes on every frame, such as the playhead time. The node reads [text]
 * when it measures and draws, so a new value lays out and draws the text again without recomposing
 * anything (#226). It looks the same as a Jewel `Text` with the same [style] (the colour included),
 * `maxLines = 1` and `TextOverflow.Clip`, and it gives the same text to accessibility.
 */
internal fun Modifier.timelineLiveText(style: TextStyle, text: () -> String): Modifier =
    this then TimelineLiveTextElement(style, text)

private data class TimelineLiveTextElement(
    val style: TextStyle,
    val text: () -> String,
) : ModifierNodeElement<TimelineLiveTextNode>() {
    override fun create() = TimelineLiveTextNode(style, text)

    override fun update(node: TimelineLiveTextNode) = node.update(style, text)

    override fun InspectorInfo.inspectableProperties() {
        name = "timelineLiveText"
        properties["style"] = style
    }
}

private class TimelineLiveTextNode(
    private var style: TextStyle,
    private var text: () -> String,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode, SemanticsModifierNode, CompositionLocalConsumerModifierNode {
    override val shouldAutoInvalidate: Boolean get() = false

    private var measurer: TextMeasurer? = null
    private var layout: TextLayoutResult? = null
    private var semanticsText: String = ""

    fun update(style: TextStyle, text: () -> String) {
        this.style = style
        this.text = text
        invalidateMeasurement()
        invalidateDraw()
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        // Read in the layout phase: a new value measures again, and draw() below draws it.
        val value = text()
        val fontFamilyResolver = currentValueOf(LocalFontFamilyResolver)
        val textMeasurer = measurer
            ?: TextMeasurer(fontFamilyResolver, this, layoutDirection, cacheSize = 0).also { measurer = it }
        val result = textMeasurer.measure(
            text = AnnotatedString(value),
            style = style,
            overflow = TextOverflow.Clip,
            softWrap = true,
            maxLines = 1,
            constraints = constraints,
            layoutDirection = layoutDirection,
            density = this,
            fontFamilyResolver = fontFamilyResolver,
        )
        layout = result
        if (value != semanticsText) {
            semanticsText = value
            invalidateSemantics()
        }
        val width = result.size.width
        val height = result.size.height
        val placeable = measurable.measure(Constraints.fixed(width, height))
        return layout(
            width,
            height,
            mapOf(FirstBaseline to result.firstBaseline.roundToInt(), LastBaseline to result.lastBaseline.roundToInt()),
        ) {
            placeable.place(0, 0)
        }
    }

    override fun ContentDrawScope.draw() {
        // Read in the draw phase too, so a new value that keeps the same size still draws again.
        text()
        val result = layout ?: return
        if (result.hasVisualOverflow) {
            clipRect { drawText(result) }
        } else {
            drawText(result)
        }
        drawContent()
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        text = AnnotatedString(semanticsText)
    }
}
