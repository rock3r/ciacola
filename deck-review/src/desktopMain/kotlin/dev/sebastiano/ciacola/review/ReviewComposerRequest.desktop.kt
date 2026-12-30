package dev.sebastiano.ciacola.review

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Studio is about to show another deck: closes the popups, and drops a comment composer that was asked for but is not open yet. */
fun ReviewStageCoordinator.leaveDeck() {
    composerDrafts.deckVisit++
    dismissActivePopups()
}

/** Returns a check of whether the deck that is open now is still open. Take it before work that suspends. */
fun ReviewStageCoordinator.openDeckCheck(): () -> Boolean {
    val visit = composerDrafts.deckVisit
    return { composerDrafts.deckVisit == visit }
}

/** Opens the comment composer once [select] has the picture of the stage, unless the author left the deck by then. */
internal fun ReviewStageCoordinator.openComposerWhenReady(
    scope: CoroutineScope,
    select: suspend () -> PendingReviewSelection,
) {
    val isDeckStillOpen = openDeckCheck()
    scope.launch {
        val selection = select()
        if (isDeckStillOpen()) pendingSelection = selection
    }
}
