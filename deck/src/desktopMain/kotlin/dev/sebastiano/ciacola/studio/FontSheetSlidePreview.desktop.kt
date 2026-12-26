package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.ui.studioInsetFill
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * One slide of [document] at rest on build [beat], drawn by the deck renderer, the same way the
 * effect previews draw ([StudioEffectPreviewRenderer]). The deck theme colours only this picture;
 * the frame around it follows Jewel. It reads no input, and screen readers skip it: the sheet
 * names the fonts in text next to it.
 *
 * When [document] is `null`, the fonts are still loading, and the box shows the muted placeholder
 * that the Google Fonts rows use.
 */
@Composable
internal fun FontSheetSlidePreview(
    document: DeckDocument?,
    config: DocumentRenderConfig,
    beat: Int,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(4.dp)
    val frame = modifier
        .aspectRatio(16f / 9f)
        .clip(shape)
        .border(1.dp, JewelTheme.globalColors.borders.normal, shape)
        .clearAndSetSemantics {}
    if (document == null) {
        Box(frame.background(studioInsetFill()))
        return
    }
    Box(frame.clipToBounds()) {
        SlideStill(document, config, beat)
    }
}

@Composable
private fun SlideStill(document: DeckDocument, config: DocumentRenderConfig, beat: Int) {
    val session = remember(document) { RenderSession.forStill(documentSnapshot = document) }
    val storyboard = rememberDocumentStoryboard(session = session, config = config)
    val last = (document.slides.firstOrNull()?.beats?.size ?: 1) - 1
    val index = Storyboard.Index(0, beat.coerceIn(0, last.coerceAtLeast(0)))
    val animatic = rememberAnimatic(initialIndex = index, storyboard = { storyboard })
    LaunchedEffect(animatic, index) { if (animatic.currentIndex != index) animatic.jumpTo(index) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        IsolatedFromStudioStage { Easel(animatic, mode = SceneMode.Preview) }
    }
}
