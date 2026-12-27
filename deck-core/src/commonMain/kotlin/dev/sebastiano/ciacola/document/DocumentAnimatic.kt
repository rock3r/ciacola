package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic

/** The slides that the current animatic plays, so that the next one can find them again. */
private class PlayedSlides(var slides: List<SlideSpec>)

/**
 * Remembers the [Animatic] that plays [document] through [storyboard], which must be built from the
 * same [document].
 *
 * When slides are added, removed or moved, the stage stays on the slide it shows, found by its id
 * (see [restoreNavigationIndex]). It also stays on its Build Step when steps are added or removed before
 * that one (see [stepAfterChange]). The new position is known before the first frame, so no other slide
 * is ever composed in between.
 */
@Composable
fun rememberDocumentAnimatic(storyboard: Storyboard, document: DeckDocument): Animatic {
    val slides = remember(document) { document.slides.filterNot { it.skipped } }
    val played = remember { PlayedSlides(slides) }
    val animatic = rememberAnimatic(
        restoreIndex = { index -> restoreIndexById(played.slides, index, slides) },
        storyboard = { storyboard },
    )
    SideEffect { played.slides = slides }
    return animatic
}

private fun restoreIndexById(previous: List<SlideSpec>, index: Storyboard.Index, next: List<SlideSpec>): Storyboard.Index {
    // With the same ids in the same order nothing moved. This also keeps the position in a broken deck
    // that uses one id twice, where a search by id would find the first of the two.
    if (previous.map { it.id } == next.map { it.id }) {
        val before = previous.getOrNull(index.sceneIndex) ?: return index
        return Storyboard.Index(index.sceneIndex, stepAfterChange(before, index.frameIndex, next[index.sceneIndex]) ?: index.frameIndex)
    }
    val shown = previous.getOrNull(index.sceneIndex) ?: return index
    return restoreNavigationIndex(previous, shown.id, index.frameIndex, next)
}
