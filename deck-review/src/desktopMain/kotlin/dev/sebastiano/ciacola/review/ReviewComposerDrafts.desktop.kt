package dev.sebastiano.ciacola.review

import java.nio.file.Path

/**
 * The unsent composer text of the decks that are not open.
 *
 * One [ReviewStageCoordinator] serves every deck, so without this a note typed for one deck shows
 * up in the composer of the next one. Each deck is known by its review folder.
 */
internal class ReviewComposerDrafts {
    var openDeck: Path? = null
    val otherDecks = mutableMapOf<Path, String>()
}

/** Puts the draft of the deck in [storyboardDir] in the composer, and keeps the one that was there. */
internal fun ReviewStageCoordinator.showComposerDraftOf(storyboardDir: Path) {
    val previous = composerDrafts.openDeck
    if (previous == storyboardDir) return
    composerDrafts.openDeck = storyboardDir
    if (previous == null) return
    composerDrafts.otherDecks[previous] = composerDraftText
    composerDraftText = composerDrafts.otherDecks.remove(storyboardDir).orEmpty()
}

/** Gives [text] back to the composer of the deck in [storyboardDir], also when another deck is open by now. */
internal fun ReviewStageCoordinator.restoreComposerDraft(storyboardDir: Path, text: String) {
    if (composerDrafts.openDeck == storyboardDir) composerDraftText = text else composerDrafts.otherDecks[storyboardDir] = text
}
