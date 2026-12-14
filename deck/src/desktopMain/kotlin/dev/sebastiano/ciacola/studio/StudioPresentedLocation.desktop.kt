package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * Reads the stage's presented slide and build step ([presentedLocation]) in its own scope and passes
 * them to [content]. A new slide or build step then recomposes this scope only, not the composable
 * that calls it. Studio's app root reads the location through here, so a build step does not
 * recompose the whole app (#228).
 */
@Composable
internal fun PresentedLocationScope(
    animatic: Animatic,
    content: @Composable (sceneIndex: Int, beatIndex: Int) -> Unit,
) {
    val (sceneIndex, beatIndex) = animatic.presentedLocation()
    content(sceneIndex, beatIndex)
}

/**
 * The slide on stage as an index in [document], read when called. [activeSlides] are the slides
 * that are not skipped, in stage order. `null` when [document] has no slide with that id.
 */
internal fun Animatic.presentedDocumentSlideIndex(document: DeckDocument, activeSlides: List<SlideSpec>): Int? {
    val slideId = activeSlides.getOrNull(presentedLocation().first)?.id ?: return null
    return document.slides.indexOfFirst { it.id == slideId }.takeIf { it >= 0 }
}
