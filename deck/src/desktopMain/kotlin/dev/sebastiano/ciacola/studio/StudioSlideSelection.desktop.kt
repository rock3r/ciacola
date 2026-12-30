@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import dev.sebastiano.ciacola.document.CopiedSlide
import dev.sebastiano.ciacola.document.DeckSlidePaste
import dev.sebastiano.ciacola.document.DeckSlidesEdits
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.skiko.hostOs

/** The slides selected together in the open Overview, in deck order. Empty when only the current one is selected. */
private val StudioWorkspaceController.severalSelectedSlides: List<String>
    get() {
        if (overview.selection.keys.isEmpty()) return emptyList()
        // The document, not the cards: after an edit, the Overview shows its slides some frames later.
        val playing = store.document.slides.filter { !it.skipped }.map { it.id }
        val selected = overview.selection.among(playing, presentedSlideId)
        return playing.filter { it in selected }
    }

/** Goes back to one selected slide in the open Overview. Returns whether several were selected. */
internal fun StudioWorkspaceController.endSeveralSlidesSelection(): Boolean {
    if (!overview.isVisible || severalSelectedSlides.isEmpty()) return false
    return overview.selection.clear()
}

/** The slides that a slide command acts on, in deck order: all that are selected in the Overview, or else [slideId]. */
internal fun StudioWorkspaceController.slideCommandTargets(slideId: String? = presentedSlideId): List<String> =
    severalSelectedSlides.ifEmpty { listOfNotNull(slideId) }

/** The slides that a gesture on the card of [slideId] acts on: the whole selection when it is in there, or else only that slide. */
internal fun StudioWorkspaceController.slidesOfCard(slideId: String): List<String> =
    severalSelectedSlides.takeIf { slideId in it } ?: listOf(slideId)

/** `"Delete slide"`, or `"Delete 3 slides"`: the name of an undo step. */
internal fun slidesLabel(verb: String, count: Int): String = if (count == 1) "$verb slide" else "$verb $count slides"

/** The menu title of [action] for its [targets]: `Copy Slide`, or `Copy 3 Slides`. Paste counts the copied slides. */
internal fun slideCommandTitle(action: JewelAction, targets: List<String>): String {
    val count = when (action) {
        StudioActions.InsertSlide, StudioActions.RenameSlide -> 1
        StudioActions.PasteSlide -> StudioSlideClipboard.content?.copied?.size ?: 1
        else -> targets.size
    }
    return if (count > 1) action.title.replaceFirst("Slide", "$count Slides") else action.title
}

/** Selects every slide of the open Overview. */
internal fun StudioWorkspaceController.selectAllSlides() {
    overview.selection.select(store.document.slides.filter { !it.skipped }.map { it.id })
}

/** Shows the first of the new slides [slideIds]. An open Overview selects all of them. */
internal fun StudioWorkspaceController.showNewSlides(slideIds: List<String>) {
    showSlide(slideIds.first())
    if (overview.isVisible) overview.selection.select(slideIds)
}

/** Inserts copies of [slideIds] together, after the last one, and shows them. For one slide, see [duplicateSlide]. */
internal fun StudioWorkspaceController.duplicateSlides(slideIds: List<String>): Boolean {
    if (slideIds.size < 2) return duplicateSlide(slideIds.firstOrNull()) != null
    var created = emptyList<String>()
    val ok = slideEdit(slidesLabel("Duplicate", slideIds.size)) { doc ->
        val copied = doc.slides.filter { it.id in slideIds }.map { CopiedSlide(it, doc) }
        DeckSlidePaste.pasteInSameDeck(
            document = doc,
            copied = copied,
            afterSlideId = copied.last().slide.id,
            reservedIds = slideIdsInUseOutsideDeck(),
            specimens = elementController.specimens,
        ).also { created = it.second }.first
    }
    if (ok) showNewSlides(created)
    return ok
}

/** Whether [action] can move, skip or remove [targets] in the deck as it is now. The other actions always can. */
internal fun StudioWorkspaceController.canChangeSlides(action: JewelAction, targets: List<String>): Boolean = when (action) {
    StudioActions.CutSlide, StudioActions.DeleteSlide -> DeckSlidesEdits.canDeleteSlides(store.document, targets)
    StudioActions.SkipSlide -> DeckSlidesEdits.canSkipSlides(store.document, targets)
    StudioActions.MoveSlideUp -> DeckSlidesEdits.canMoveSlidesBy(store.document, targets, -1)
    StudioActions.MoveSlideDown -> DeckSlidesEdits.canMoveSlidesBy(store.document, targets, 1)
    else -> true
}

/** `⌘` on macOS and `Ctrl` elsewhere, held alone, make a click in the Overview add or remove a card. */
internal fun togglesOverviewCard(modifiers: PointerKeyboardModifiers): Boolean =
    if (hostOs.isMacOS) modifiers.isMetaPressed && !modifiers.isCtrlPressed else modifiers.isCtrlPressed && !modifiers.isMetaPressed
