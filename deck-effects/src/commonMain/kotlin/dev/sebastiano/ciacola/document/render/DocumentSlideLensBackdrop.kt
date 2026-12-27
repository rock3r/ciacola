package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.effects.GlassLensBackdrop
import dev.sebastiano.ciacola.effects.recordGlassLensBackdrop
import dev.sebastiano.ciacola.effects.rememberGlassLensBackdrop
import dev.sebastiano.ciacola.theme.DeckTheme

internal fun containsLoupe(node: NodeSpec): Boolean = node.loupe != null || node.children.any(::containsLoupe)

private fun SlideSpec.hasPaintedBackground(): Boolean = background is Fill.Gradient || background is Fill.Image

/** Whether the solid backgrounds of the two slides can have different colours. */
private fun SlideSpec.mayChangeBackground(other: SlideSpec): Boolean =
    background != other.background || palette != other.palette

/**
 * The backdrop for the lenses of [slide], and of [other] during a Magic Move between the two.
 * `null` when no lens needs it: without a loupe, or when the background is one solid colour that
 * does not change.
 */
@Composable
internal fun rememberSlideLensBackdrop(slide: SlideSpec, other: SlideSpec? = null): GlassLensBackdrop? {
    val painted = slide.hasPaintedBackground() || other?.hasPaintedBackground() == true
    val needed = remember(slide, other) {
        (painted || (other != null && slide.mayChangeBackground(other))) &&
            (slide.nodes.any(::containsLoupe) || other?.nodes?.any(::containsLoupe) == true)
    }
    return if (needed) rememberGlassLensBackdrop(isSolid = !painted) else null
}

/**
 * The cross-fading backgrounds of the two slides of a Magic Move, under the scenes. They are recorded
 * together in [lensBackdrop], so a glass lens shows the same mix as the stage at every moment.
 */
@Composable
internal fun MagicMoveSlideBackgrounds(
    crossCtx: ActiveCrossSlideContext,
    lensBackdrop: GlassLensBackdrop?,
    doc: DeckDocument,
    assetsRootDir: String?,
    theme: DeckTheme,
    activeThemeSpec: DeckThemeSpec?,
    structuralClock: DeckClock?,
    clockProvider: () -> DeckClock?,
    stageSize: Size,
) {
    val resolverA = remember(activeThemeSpec, theme, crossCtx.fromSlide.palette, doc.palettes) {
        DocumentColorResolver(
            themeSpec = activeThemeSpec,
            baseTheme = theme,
            slidePaletteSpec = crossCtx.fromSlide.palette?.let { doc.palettes[it] },
        )
    }
    val resolverB = remember(activeThemeSpec, theme, crossCtx.toSlide.palette, doc.palettes) {
        DocumentColorResolver(
            themeSpec = activeThemeSpec,
            baseTheme = theme,
            slidePaletteSpec = crossCtx.toSlide.palette?.let { doc.palettes[it] },
        )
    }
    Box(Modifier.fillMaxSize().recordGlassLensBackdrop(lensBackdrop)) {
        DocumentFillBackgroundBox(
            fill = crossCtx.fromSlide.background,
            fallbackColor = resolverA.resolve("canvas", theme.colors.background),
            colorResolver = resolverA,
            deckId = doc.id,
            assetsRootDir = assetsRootDir,
            modifier = Modifier
                .fillMaxSize()
                .testTag("doc-magicmove-bg-a")
                .graphicsLayer {
                    val clk = clockProvider() ?: structuralClock
                    val comp = clk?.let { crossCtx.evaluateComposition(it, stageSize) }
                    val rawA = comp?.magicMove?.backgroundAAlpha ?: (1f - (clk?.progress() ?: 0f))
                    alpha = if (rawA > 0.0005f) rawA.coerceIn(0f, 1f) else 0f
                },
        )
        DocumentFillBackgroundBox(
            fill = crossCtx.toSlide.background,
            fallbackColor = resolverB.resolve("canvas", theme.colors.background),
            colorResolver = resolverB,
            deckId = doc.id,
            assetsRootDir = assetsRootDir,
            modifier = Modifier
                .fillMaxSize()
                .testTag("doc-magicmove-bg-b")
                .graphicsLayer {
                    val clk = clockProvider() ?: structuralClock
                    val comp = clk?.let { crossCtx.evaluateComposition(it, stageSize) }
                    val rawB = comp?.magicMove?.backgroundBAlpha ?: (clk?.progress() ?: 0f)
                    alpha = if (rawB > 0.0005f) rawB.coerceIn(0f, 1f) else 0f
                },
        )
    }
}
