package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import dev.bnorm.storyboard.BasicCode
import dev.bnorm.storyboard.DiffContents
import dev.bnorm.storyboard.State as WarpTokenState
import dev.bnorm.storyboard.buildDiffList
import dev.bnorm.storyboard.content
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.drawn
import dev.sebastiano.ciacola.theme.DeckCodePalette
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A code card on its way from one slide to the next. The card blends like in a `change` build, and the code
 * changes token by token: what both slides have moves, the rest fades out and in. [fromNode] and [toNode]
 * are the element at rest on each slide; the raw nodes still have their builds. [modifier] moves the card.
 *
 * [WarpCodeAdapter] plays the same change on the clock of a Build Step. A Magic Move has a clock of its own
 * that can stand anywhere, so here each frame follows from [moveProgress] alone. The code is compared and
 * measured once for the pair; layout and drawing only read the progress.
 */
@Composable
internal fun TravellingCode(
    fromNode: NodeSpec,
    rawFromNode: NodeSpec,
    toNode: NodeSpec,
    rawToNode: NodeSpec,
    fromSlide: SlideSpec,
    ctx: DocumentNodeRenderContext,
    moveProgress: () -> Float,
    resolvedNode: () -> NodeSpec,
    modifier: Modifier,
) {
    val fromCode = fromNode.code ?: return
    val toCode = toNode.code ?: return
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val morph = remember(
        fromNode, rawFromNode, fromSlide.beats.size, toNode, rawToNode, ctx.slide.beats.size,
        ctx.theme, ctx.colorResolver, ctx.fontResolverHandle, density, textMeasurer,
    ) {
        val diffs = buildDiffList(
            listOf(BasicCode(fromCode.value), BasicCode(toCode.value)),
            listOf(resolveWarpLanguage(fromCode.language), resolveWarpLanguage(toCode.language)),
        )
        CodeMorph(
            from = codeAtRest(diffs[0], fromNode, fromCode, rawFromNode, fromSlide.beats.size, ctx, density, textMeasurer),
            to = codeAtRest(diffs[1], toNode, toCode, rawToNode, ctx.slide.beats.size, ctx, density, textMeasurer),
        )
    }
    val progress: () -> Float = remember(moveProgress) { { moveProgress().coerceIn(0f, 1f) } }

    val defaultSurface = remember(ctx.theme, density) { drawnCodeCard(ctx.theme, density.density) }
    val tagPrefix = if (LocalIsGhostSubtree.current) "doc-ghost-warp" else "doc-warp"
    val card = Modifier.testTag("$tagPrefix-surface-${toNode.id}").let {
        val surface = toCode.surface ?: defaultSurface
        if (fromCode.surface == toCode.surface) {
            it.applyDocumentSurfaceChrome(surface, ctx.colorResolver, density)
        } else {
            it.applyDocumentSurfaceChrome(
                surfaceProvider = {
                    if (fromCode.surface == null || toCode.surface == null) {
                        // Only the renderer knows the default card, so the blend from or to it happens here.
                        interpolateSurface(
                            fromCode.surface ?: defaultSurface,
                            toCode.surface ?: defaultSurface,
                            fromNode,
                            toNode,
                            progress(),
                            ctx.colorResolver,
                        )
                    } else {
                        resolvedNode().code?.surface
                    }
                },
                fallbackSurface = surface,
                colorResolver = ctx.colorResolver,
                density = density,
            )
        }
    }
    val lookaheadStore = ctx.lookaheadStore
    Layout(
        modifier = modifier.testTag("$tagPrefix-box-${toNode.id}").clipToBounds(),
        content = {
            Box(card.clipOverflowingCode(morph, progress)) {
                CodeTokensLayer(morph, morph.leaving, progress, ::leavingAlpha)
                CodeTokensLayer(morph, morph.arriving, progress, ::arrivingAlpha)
                Spacer(Modifier.fillMaxSize().drawBehind { drawKeptTokens(morph, progress()) })
            }
        },
    ) { measurables, constraints ->
        val p = progress()
        val fromPlace = lookaheadStore?.get(fromSlide.id, fromNode.id)
        val toPlace = lookaheadStore?.get(ctx.slide.id, toNode.id)
        val fromWidth = morph.from.cardWidth(fromPlace?.widthPx)
        val toWidth = morph.to.cardWidth(toPlace?.widthPx)
        val fromHeight = morph.from.cardHeight(fromPlace?.heightPx)
        val toHeight = morph.to.cardHeight(toPlace?.heightPx)
        val placeable = measurables.first().measure(
            Constraints.fixed(
                mix(fromWidth.toFloat(), toWidth.toFloat(), p).roundToInt(),
                mix(fromHeight.toFloat(), toHeight.toFloat(), p).roundToInt(),
            ),
        )
        // The box is the element's frame. The card can be smaller: it sits at the top left.
        val boxWidth = mix(
            (morph.from.frameWidth ?: fromPlace?.widthPx ?: fromWidth).toFloat(),
            (morph.to.frameWidth ?: toPlace?.widthPx ?: toWidth).toFloat(),
            p,
        ).roundToInt()
        val width = boxWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) { placeable.place(0, 0) }
    }
}

// The order of a code change in a Build Step: words leave, the ones that stay make room, and new words come into
// that room. Both halves mirror each other, so going back looks the same.
private const val FADE_SHARE = 0.45f
private const val WORDS_START = 0.2f
private const val WORDS_END = 0.8f

private fun leavingAlpha(progress: Float): Float = 1f - (progress / FADE_SHARE).coerceIn(0f, 1f).let { it * it }

private fun arrivingAlpha(progress: Float): Float = leavingAlpha(1f - progress)

/** How far the words that stay are on their way inside the card, when the card is at [progress]. */
private fun wordShare(progress: Float): Float {
    val t = ((progress - WORDS_START) / (WORDS_END - WORDS_START)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Padding in whole pixels, as the layout of a code card at rest rounds it. */
private class CodePaddingPx(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** One word of the code, at its place in the code of its slide. */
private class CodeToken(val layout: TextLayoutResult, val x: Float, val y: Float, val color: Color, val alpha: Float) {
    val fontSize: TextUnit get() = layout.layoutInput.style.fontSize
}

/** The code of one slide at rest. */
private class CodeAtRest(
    /** What the slide shares with the other one, by the index that the token has in the code of the new slide. */
    val shared: Map<Int, CodeToken>,
    val own: List<CodeToken>,
    val width: Int,
    val height: Int,
    val padding: CodePaddingPx,
    val frameWidth: Int?,
    val frameHeight: Int?,
    val fillsWidth: Boolean,
) {
    /** How wide the card is when the element is [laidOutWidth] wide. The same rules as in [WarpCodeAdapter]. */
    fun cardWidth(laidOutWidth: Int?): Int {
        val hugging = width + padding.left + padding.right
        val box = frameWidth ?: laidOutWidth ?: return hugging
        return if (fillsWidth) box else min(hugging, box)
    }

    fun cardHeight(laidOutHeight: Int?): Int {
        val hugging = height + padding.top + padding.bottom
        return frameHeight ?: min(hugging, laidOutHeight ?: hugging)
    }
}

/** A word that both slides have. */
private class KeptCodeToken(val from: CodeToken, val to: CodeToken) {
    /** Whether the word has the same font on both slides, apart from its size and colour. */
    val sameFont: Boolean = from.layout.layoutInput.style.fontOnly() == to.layout.layoutInput.style.fontOnly()

    private fun TextStyle.fontOnly(): TextStyle =
        copy(color = Color.Unspecified, fontSize = TextUnit.Unspecified, lineHeight = TextUnit.Unspecified)
}

private class CodeMorph(val from: CodeAtRest, val to: CodeAtRest) {
    val leaving: List<CodeToken> get() = from.own
    val arriving: List<CodeToken> get() = to.own
    val kept: List<KeptCodeToken> = to.shared.mapNotNull { (index, token) -> from.shared[index]?.let { KeptCodeToken(it, token) } }

    fun left(progress: Float): Float = mix(from.padding.left.toFloat(), to.padding.left.toFloat(), progress)
    fun top(progress: Float): Float = mix(from.padding.top.toFloat(), to.padding.top.toFloat(), progress)
    fun right(progress: Float): Float = mix(from.padding.right.toFloat(), to.padding.right.toFloat(), progress)
    fun bottom(progress: Float): Float = mix(from.padding.bottom.toFloat(), to.padding.bottom.toFloat(), progress)
}

private fun codeAtRest(
    rows: DiffContents,
    node: NodeSpec,
    code: CodePayload,
    rawNode: NodeSpec,
    beatCount: Int,
    ctx: DocumentNodeRenderContext,
    density: Density,
    textMeasurer: TextMeasurer,
): CodeAtRest {
    val palette: DeckCodePalette = ctx.theme.colors.code
    val padding = (code.surface?.padding ?: drawnCodeCard(ctx.theme, density.density).padding ?: PaddingSpec(0.0)).drawn()
    val frameWidth = node.frame?.w?.roundToInt()?.coerceAtLeast(1)
    val baseStyle = resolveDocumentCodeTextStyle(ctx.theme, ctx.colorResolver, code.fit, density, ctx.fontResolverHandle)
    val style = if (code.fit == SHRINK_TO_WIDTH && frameWidth != null) {
        // This fit gives all the code of a slide one size, so it needs the code of every Build Step.
        computeFittedCodeStyle(
            diffList = buildCodeStateTimeline(rawNode, beatCount.coerceAtLeast(1)).diffList(),
            baseStyle = baseStyle,
            fit = code.fit,
            innerMaxWidthPx = (frameWidth - (padding.left + padding.right).roundToInt()).coerceAtLeast(1),
            textMeasurer = textMeasurer,
        )
    } else {
        baseStyle
    }
    fun measure(text: String, style: TextStyle) = textMeasurer.measure(text, style = style, softWrap = false, maxLines = 1)

    val highlights = code.existingHighlightLines()
    val shared = LinkedHashMap<Int, CodeToken>()
    val own = ArrayList<CodeToken>()
    var width = 0
    var y = 0
    rows.rows.forEachIndexed { rowIndex, row ->
        var x = 0
        var rowHeight = if (row.isEmpty()) measure(" ", style).size.height else 0
        for (state in row) {
            if (state == WarpTokenState.Empty) continue
            val text = state.content()
            val isBlank = text.isBlank()
            val tokenStyle = if (isBlank) style else style.merge(state.docResolveColorToken().docStyleIn(palette))
            val layout = measure(text, tokenStyle)
            if (!isBlank) {
                val token = CodeToken(layout, x.toFloat(), y.toFloat(), tokenStyle.color, codeLineAlpha(highlights, rowIndex))
                if (state is WarpTokenState.Match) shared[state.currentIdx] = token else own += token
            }
            x += layout.size.width
            rowHeight = max(rowHeight, layout.size.height)
        }
        width = max(width, x)
        y += rowHeight
    }
    fun pixels(length: Double): Int = with(density) { length.toStageDp(density).roundToPx() }.coerceAtLeast(0)
    return CodeAtRest(
        shared = shared,
        own = own,
        width = width,
        height = y,
        padding = CodePaddingPx(pixels(padding.left), pixels(padding.top), pixels(padding.right), pixels(padding.bottom)),
        frameWidth = frameWidth,
        frameHeight = node.frame?.h?.roundToInt()?.coerceAtLeast(1),
        fillsWidth = code.fit == "fillWidth" || code.fit == "compact",
    )
}

/** Words that only one slide has. They stay at their place in the card and fade together. */
@Composable
private fun CodeTokensLayer(morph: CodeMorph, tokens: List<CodeToken>, progress: () -> Float, alphaAt: (Float) -> Float) {
    if (tokens.isEmpty()) return
    Spacer(
        Modifier.fillMaxSize()
            .graphicsLayer {
                val p = progress()
                alpha = alphaAt(p)
                translationX = morph.left(p)
                translationY = morph.top(p)
            }
            .drawBehind {
                for (token in tokens) drawText(token.layout, color = token.color, topLeft = Offset(token.x, token.y), alpha = token.alpha)
            },
    )
}

private fun DrawScope.drawKeptTokens(morph: CodeMorph, progress: Float) {
    val left = morph.left(progress)
    val top = morph.top(progress)
    val share = wordShare(progress)
    for (token in morph.kept) {
        // The size of the text follows the card, so the words do not outgrow it. Only their order has its own timing.
        val growth = if (token.from.fontSize == token.to.fontSize) 1f else token.to.fontSize.value / token.from.fontSize.value
        val fromScale = mix(1f, growth, progress)
        val toScale = mix(1f / growth, 1f, progress)
        fun place(from: Float, to: Float) = (1f - share) * fromScale * from + share * toScale * to
        val x = left + place(token.from.x, token.to.x)
        // On the baseline, so that a word that changes its size does not go up and down.
        val baseline = top + place(token.from.y + token.from.layout.firstBaseline, token.to.y + token.to.layout.firstBaseline)
        val color = if (token.from.color == token.to.color) token.to.color else lerp(token.from.color, token.to.color, share)
        val alpha = mix(token.from.alpha, token.to.alpha, share)

        fun draw(source: CodeToken, zoom: Float, visible: Float) {
            if (visible <= 0f) return
            withTransform({
                translate(x, baseline - source.layout.firstBaseline * zoom)
                if (zoom != 1f) scale(zoom, zoom, pivot = Offset.Zero)
            }) {
                drawText(source.layout, color = color, alpha = alpha * visible)
            }
        }
        if (token.sameFont) {
            // Each half draws the word as measured on the nearer slide, so both ends are exactly as at rest.
            if (share < 0.5f) draw(token.from, fromScale, 1f) else draw(token.to, toScale, 1f)
        } else {
            draw(token.from, fromScale, 1f - share)
            draw(token.to, toScale, share)
        }
    }
}

/** At rest, code that is too large for its card ends at the padding. Code that fits is not cut. */
private fun Modifier.clipOverflowingCode(morph: CodeMorph, progress: () -> Float): Modifier = drawWithContent {
    val p = progress()
    val right = size.width - morph.right(p)
    val bottom = size.height - morph.bottom(p)
    // One pixel of room: the size of the card is rounded.
    val isTooWide = morph.left(p) + mix(morph.from.width.toFloat(), morph.to.width.toFloat(), p) > right + 1f
    val isTooHigh = morph.top(p) + mix(morph.from.height.toFloat(), morph.to.height.toFloat(), p) > bottom + 1f
    if (isTooWide || isTooHigh) {
        clipRect(right = if (isTooWide) right else size.width, bottom = if (isTooHigh) bottom else size.height) {
            this@drawWithContent.drawContent()
        }
    } else {
        drawContent()
    }
}

private fun mix(from: Float, to: Float, progress: Float): Float = from + (to - from) * progress
