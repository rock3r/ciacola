package dev.sebastiano.ciacola.review

import java.nio.file.Path

/**
 * The unsent composer text of the decks that are not open, and the notes that could not be saved
 * while the composer had other text.
 *
 * One [ReviewStageCoordinator] serves every deck, so without this a note typed for one deck shows
 * up in the composer of the next one. Each deck is known by its review folder.
 */
internal class ReviewComposerDrafts {
    var openDeck: Path? = null
    val otherDecks = mutableMapOf<Path, String>()

    /** Goes up each time Studio leaves a deck; see [leaveDeck]. */
    var deckVisit = 0

    /** Notes that came back or made room for another one while the composer was in use. Each one waits until its deck has no draft. */
    val returned = mutableMapOf<Path, MutableList<String>>()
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

/**
 * Gives [text] back to the composer of the deck in [storyboardDir], also when another deck is open by
 * now. It never replaces other text: when there is some, or a composer is open, [text] waits for
 * [showReturnedNote].
 */
internal fun ReviewStageCoordinator.restoreComposerDraft(storyboardDir: Path, text: String) {
    val isOpen = composerDrafts.openDeck == storyboardDir
    when {
        isOpen && pendingSelection == null && composerDraftText.isBlank() -> composerDraftText = text
        !isOpen && composerDrafts.otherDecks[storyboardDir].isNullOrBlank() ->
            composerDrafts.otherDecks[storyboardDir] = text
        else -> composerDrafts.returned.getOrPut(storyboardDir) { mutableListOf() }.add(text)
    }
}

/** Keeps the unsent draft of the open deck for [showReturnedNote] when the composer opens with [note] in its place. */
internal fun ReviewStageCoordinator.keepDraftForLater(note: String) {
    val deck = composerDrafts.openDeck ?: return
    val draft = composerDraftText
    if (draft.isBlank() || draft.trim() == note) return
    composerDrafts.returned.getOrPut(deck) { mutableListOf() }.add(0, draft)
}

/** Makes the next note that came back the draft of the open deck, once no composer or draft is in the way. */
internal fun ReviewStageCoordinator.showReturnedNote() {
    if (pendingSelection != null || composerDraftText.isNotBlank()) return
    val deck = composerDrafts.openDeck ?: return
    composerDraftText = composerDrafts.returned[deck]?.removeFirstOrNull() ?: return
}
