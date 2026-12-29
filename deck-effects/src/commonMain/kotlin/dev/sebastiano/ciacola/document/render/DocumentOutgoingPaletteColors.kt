package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.forStyle

/**
 * Magic Move draws a matched pair with the colours of the slide it arrives on ([incoming]). Tokens
 * such as `accent` can mean another colour on the slide it leaves. This writes those colours into
 * the outgoing nodes as hex, so the move starts from the colours that were on screen.
 * Slides with the same palette get the same list back.
 */
internal fun List<MatchedPair>.withOutgoingPalette(
    outgoing: DocumentColorResolver,
    incoming: DocumentColorResolver,
): List<MatchedPair> {
    if (outgoing.slidePaletteSpec == incoming.slidePaletteSpec) return this
    val colors = OutgoingPaletteColors(outgoing, incoming)
    return map { it.copy(fromNode = colors.node(it.fromNode)) }
}

/**
 * This context for a child that exists only on [fromSlide]: it keeps the palette of that slide and
 * its last build, the nodes of that slide that travel by themselves stay out of it, and its
 * connectors follow the nodes that travel under another id.
 */
internal fun DocumentNodeRenderContext.forOutgoingChild(fromSlide: SlideSpec): DocumentNodeRenderContext {
    val base = copy(
        slide = fromSlide,
        beatIndex = fromSlide.beats.lastIndex.coerceAtLeast(0),
        suppressedNodeIds = outgoingSuppressedNodeIds,
        connectorEndpointRemap = outgoingConnectorEndpointRemap,
        resolveNodeAtBeat = JsonMergePatch::resolveNodeAtBeat,
        resolveNodeAfterBuild = JsonMergePatch::resolveNodeAfterBuild,
    )
    val paletteSpec = fromSlide.palette?.let { document.palettes[it] }
    if (paletteSpec == colorResolver.slidePaletteSpec) return base
    val resolver = colorResolver.copy(slidePaletteSpec = paletteSpec)
    return base.copy(
        colorResolver = resolver,
        slidePalette = resolveSlidePalette(fromSlide, document, resolver),
        effectiveSolidBg = resolveEffectiveSolidBackground(fromSlide, resolver),
    )
}

private class OutgoingPaletteColors(
    private val outgoing: DocumentColorResolver,
    private val incoming: DocumentColorResolver,
) {
    /** [spec] as hex when the two slides show it differently, else [spec] itself. */
    private fun color(spec: String): String {
        val from = outgoing.resolveOrNull(spec) ?: return spec
        return if (from == incoming.resolveOrNull(spec)) spec else colorToHexArgb(from)
    }

    fun node(node: NodeSpec): NodeSpec = node.copy(
        text = node.text?.let(this::text),
        code = node.code?.let { it.copy(surface = it.surface?.let(this::surface)) },
        shape = node.shape?.let(this::shape),
        image = node.image?.let { it.copy(tint = it.tint?.let(this::color)) },
        connector = node.connector?.let(this::connector),
        stack = node.stack?.let(this::container),
        row = node.row?.let(this::container),
        column = node.column?.let(this::container),
        loupe = node.loupe?.let { it.copy(children = it.children.map(this::node), lensFill = it.lensFill?.let(this::fill)) },
        mark = node.mark?.let(this::mark),
        repeat = node.repeat?.let { r -> r.copy(colors = r.colors?.let { it.copy(from = color(it.from), to = color(it.to)) }) },
    )

    private fun container(container: ContainerPayload): ContainerPayload =
        container.copy(children = container.children.map(this::node), surface = container.surface?.let(this::surface))

    private fun surface(surface: SurfaceSpec): SurfaceSpec =
        surface.copy(fill = surface.fill?.let(this::fill), stroke = surface.stroke?.let(this::stroke))

    private fun shape(shape: ShapePayload): ShapePayload {
        // A line without a stroke draws with the accent colour.
        val drawn = shape.effectiveStroke
        val recolored = drawn?.let(this::stroke)
        return shape.copy(
            fill = shape.fill?.let(this::fill),
            stroke = if (recolored == drawn) shape.stroke else recolored,
        )
    }

    private fun connector(connector: ConnectorPayload): ConnectorPayload {
        // A connector without a stroke draws with the accent colour.
        val drawn = connector.effectiveStroke
        val recolored = stroke(drawn)
        return if (recolored == drawn) connector else connector.copy(stroke = recolored)
    }

    private fun mark(mark: MarkPayload): MarkPayload {
        // A mark without a colour draws the one of its style, which can be a token.
        val drawn = MarkStyles.drawnColor(mark)
        val recolored = color(drawn)
        return if (recolored == drawn) mark else mark.copy(color = recolored)
    }

    private fun stroke(stroke: StrokeSpec): StrokeSpec = stroke.copy(color = color(stroke.color))

    private fun fill(fill: Fill): Fill = when (fill) {
        is Fill.Solid -> Fill.Solid(color(fill.color))
        is Fill.Gradient -> Fill.Gradient(
            fill.gradient.copy(stops = fill.gradient.stops.map { it.copy(color = color(it.color)) }),
        )
        is Fill.Image -> Fill.Image(fill.image.copy(tint = fill.image.tint?.let(this::color)))
    }

    private fun text(text: TextPayload): TextPayload {
        val value = text.value
        // Text without a colour takes the one of its theme role, then the palette's ink.
        val inherited = outgoing.themeSpec?.typography?.forStyle(text.style)?.color
            ?: "ink".takeIf { outgoing.baseTheme.typography.roleStyle(text.style).color == Color.Unspecified }
        return text.copy(
            value = if (value is RichTextValue.Runs) {
                RichTextValue.Runs(
                    value.runs.map { it.copy(color = it.color?.let(this::color), background = it.background?.let(this::color)) },
                )
            } else {
                value
            },
            color = text.color?.let(this::color) ?: inherited?.let { spec -> color(spec).takeIf { it != spec } },
            surface = text.surface?.let(this::surface),
        )
    }
}
