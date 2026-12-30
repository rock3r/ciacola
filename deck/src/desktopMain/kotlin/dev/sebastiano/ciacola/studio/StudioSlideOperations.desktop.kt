@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardDecorator
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardReorder
import dev.bnorm.storyboard.easel.overview.LocalOverviewKeyBindings
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.SLIDE_SECTION_ID
import dev.sebastiano.ciacola.review.allNodeIds
import dev.sebastiano.ciacola.timeline.TimelineSlideMenus
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.joinContextMenuSections
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * Slide operations (insert, duplicate, rename, skip, move, delete) for the Studio. Cut, copy and paste are in
 * StudioSlideClipboard. Each one is a single undoable [DeckSlideEdits] edit through the document store. An
 * operation that adds a slide, or changes the presented one, then shows the slide it left behind; the others leave
 * the stage where it is. They act on the presented slide by default; the Overview, the timeline's slide band and
 * the stage's right-click menu pass the slide under the pointer.
 */
internal val StudioWorkspaceController.canEditSlides: Boolean
    get() = !store.isReadOnly && mode == StudioMode.Edit

/** Whether a slide can be copied. This changes nothing in the deck, so a read-only deck can do it too. */
internal val StudioWorkspaceController.canCopySlides: Boolean
    get() = mode == StudioMode.Edit

/** The slide the stage presents, the default target of the slide commands. */
internal val StudioWorkspaceController.presentedSlideId: String?
    get() = timelineController.currentPresentedSlideId ?: elementController.activeSlide()?.id

/** Why Delete Slide or Skip Slide was refused on the last slide that plays. */
internal const val LAST_PLAYING_SLIDE_MESSAGE: String = "A deck needs at least one slide that plays."

internal fun DeckDocument.slide(id: String): SlideSpec? = slides.firstOrNull { it.id == id }

/** The slide's title in quotes, or `slide N` by its place in the deck: never its raw id (#180). */
private fun DeckDocument.slideName(slide: SlideSpec): String =
    slide.title?.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: "slide ${slides.indexOf(slide) + 1}"

/**
 * Presents [slideId] on its first build step, with nothing selected (as after Insert Slide).
 *
 * The slide commands call this right after a structural edit. That edit rebuilds the stage's
 * animatic on the next frame, so a stage seek made now would go to the animatic that is about to be
 * replaced, and be lost: the stage, the timeline and the breadcrumb would stay on the old slide. The
 * seek is left to [PendingSlideJump], which `TimelineAnimaticSyncEffects` applies to the new animatic.
 */
internal fun StudioWorkspaceController.showSlide(slideId: String) {
    val playing = store.document.slides.filter { !it.skipped }
    val sceneIdx = playing.indexOfFirst { it.id == slideId }
    if (sceneIdx < 0) return
    timelineController.refreshSnapshot()
    elementController.selectLocation(slideId, 0)
    elementController.selectNode(null)
    timelineController.updatePresentedLocation(slideId, sceneIdx, 0)
    if (timelineController.onPlayheadChanged != null) pendingSlideJump.request(slideId)
    returnFocusToStage()
}

/** Gives the keyboard back to the stage. An open Overview covers the stage, so it keeps the keyboard for its cards. */
private fun StudioWorkspaceController.returnFocusToStage() {
    if (!isStageCoveredByOverview) onRestoreStageFocus?.invoke()
}

/**
 * After an edit that deleted, moved or skipped [changed]: the stage stays on [presented], the slide it
 * showed before, with its Build Step and selection. When that is the changed slide, it shows [next].
 */
private fun StudioWorkspaceController.stayOrShow(presented: String?, changed: String, next: String?) {
    val scene = store.document.slides.filter { !it.skipped }.indexOfFirst { it.id == presented }
    if (presented == null || presented == changed || scene < 0) {
        next?.let(::showSlide)
        return
    }
    // The slide can have another number now. The rebuilt stage finds it by its id.
    timelineController.updatePresentedLocation(presented, scene, elementController.activeBeat)
    returnFocusToStage()
}

/** Puts what the author is typing or dragging in the deck, while its slide is still there. */
internal fun StudioWorkspaceController.saveBeforeSlideCommand() {
    commitOtherActiveGestures()
    elementController.commitLiveTextEdit()
    pendingTextEdits.flushAll() // Typed notes and field values go in first, while their slide is there.
}

/** Runs [transform] as one undoable edit labelled [label]; `false` when read-only or rejected. */
internal fun StudioWorkspaceController.slideEdit(label: String, transform: (DeckDocument) -> DeckDocument): Boolean {
    if (!canEditSlides) return false
    saveBeforeSlideCommand()
    val ok = store.edit(label, transform)
    if (ok) {
        timelineController.refreshSnapshot()
        dismissEditNotice()
    }
    return ok
}

/**
 * The slide ids that review comments and hidden problems name. They are saved outside the deck and
 * stay when their slide is deleted, so a new slide with the same id would show them as its own.
 */
internal fun StudioWorkspaceController.slideIdsInUseOutsideDeck(): Set<String> = buildSet {
    reviewStore?.let { reviews ->
        // Undo brings a dismissed comment back.
        (reviews.comments + reviews.trashedComments).mapNotNullTo(this) { it.slideId }
    }
    lintController.effectiveIgnoreStore()?.load()?.ignores?.mapNotNullTo(this) { it.slideId }
}

/** As [slideIdsInUseOutsideDeck], for the elements of [slideId]. Its return slides show those elements too. */
internal fun StudioWorkspaceController.elementIdsInUseOutsideDeck(slideId: String): Set<String> = buildSet {
    val showing = store.document.slides.mapNotNullTo(mutableSetOf(slideId)) { slide -> slide.id.takeIf { slide.reprise == slideId } }
    reviewStore?.let { reviews ->
        for (comment in reviews.comments + reviews.trashedComments) {
            if (comment.slideId !in showing) continue
            addAll(comment.allNodeIds)
            comment.animation?.nodeId?.let(::add)
        }
    }
    lintController.effectiveIgnoreStore()?.load()?.ignores?.forEach { if (it.slideId in showing) it.nodeId?.let(::add) }
}

/** Inserts an empty slide after [afterSlideId] and shows it. */
internal fun StudioWorkspaceController.insertSlideAfter(afterSlideId: String? = presentedSlideId): String? {
    var created: String? = null
    val ok = slideEdit("Insert slide") { doc ->
        DeckStructureEdits.insertSlide(doc, afterSlideId, reservedIds = slideIdsInUseOutsideDeck()).also { created = it.second }.first
    }
    return created?.takeIf { ok }?.also(::showSlide)
}

/** Inserts a copy of [slideId] after it, with fresh element ids, and shows the copy. */
internal fun StudioWorkspaceController.duplicateSlide(slideId: String? = presentedSlideId): String? {
    val source = slideId ?: return null
    var created: String? = null
    val ok = slideEdit("Duplicate slide") { doc ->
        DeckSlideEdits.duplicateSlide(doc, source, slideIdsInUseOutsideDeck()).also { created = it.second }.first
    }
    val copy = created?.takeIf { ok } ?: return null
    // The copy is now the presented slide, and Edit ▸ Undo names the change: no message is needed.
    showSlide(copy)
    return copy
}

/**
 * Deletes [slideId] and fixes what referred to it (see [DeckSlideEdits.deleteSlide]). When the stage
 * showed it, the slide that took its place shows. When the deletion also changed other slides or added lint issues, the
 * banner under the App Bar says so: the stage does not show those changes. [label] names the undo step and
 * [verb] starts the message, for a slide that is cut.
 */
internal fun StudioWorkspaceController.deleteSlide(
    slideId: String? = presentedSlideId,
    label: String = "Delete slide",
    verb: String = "Deleted",
): Boolean {
    val target = slideId ?: return false
    val presented = presentedSlideId
    val before = store.document
    if (!DeckSlideEdits.canDeleteSlide(before, target)) {
        showNotice(LAST_PLAYING_SLIDE_MESSAGE, StudioNotice.Kind.Warning)
        return false
    }
    val name = before.slide(target)?.title?.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: "the slide"
    val index = before.slides.indexOfFirst { it.id == target }
    val issuesBefore = store.lintIssues.mapTo(HashSet()) { it.code to it.address }
    val specimens = elementController.specimens
    val themeName = themeController.activeThemeName
    var report = DeckSlideEdits.deleteReport(before, target, specimens, themeName)
    val ok = slideEdit(label) { doc -> DeckSlideEdits.deleteSlide(doc, target, specimens, themeName).also { report = it.second }.first }
    if (!ok) return false
    val after = store.document.slides
    val next = after.drop(index).firstOrNull { !it.skipped } ?: after.take(index).lastOrNull { !it.skipped }
    stayOrShow(presented, target, next?.id)
    val newIssues = store.lintIssues.count { (it.code to it.address) !in issuesBefore }
    val parts = buildList {
        addAll(
            report.describe { id ->
                before.slide(id)?.title?.takeIf { it.isNotBlank() }?.let { "“$it”" }
                    // The number the slide has now in the timeline: skipped slides and the deleted one do not count.
                    ?: "slide ${after.filter { !it.skipped }.indexOfFirst { it.id == id } + 1}"
            },
        )
        if (newIssues > 0) add("$newIssues new ${if (newIssues == 1) "issue" else "issues"}, see Issues")
    }
    if (parts.isNotEmpty()) showNotice("$verb $name. ${parts.joinToString(". ")}.", StudioNotice.Kind.Information)
    return true
}

/** Moves [slideId] one playing slide up (`direction < 0`) or down. The stage keeps its slide. */
internal fun StudioWorkspaceController.moveSlide(direction: Int, slideId: String? = presentedSlideId): Boolean {
    val target = slideId ?: return false
    if (!DeckSlideEdits.canMoveSlideBy(store.document, target, direction)) return false
    val presented = presentedSlideId
    val ok = slideEdit(if (direction < 0) "Move slide up" else "Move slide down") { doc ->
        DeckSlideEdits.moveSlideBy(doc, target, direction) ?: doc
    }
    if (ok) stayOrShow(presented, target, target)
    return ok
}

/** Moves [slideId] next to [anchorSlideId] (the Overview's drag and drop). The stage keeps its slide. */
internal fun StudioWorkspaceController.moveSlideNextTo(slideId: String, anchorSlideId: String, after: Boolean): Boolean {
    if (slideId == anchorSlideId) return false
    val presented = presentedSlideId
    val ok = slideEdit("Move slide") { doc -> DeckSlideEdits.moveSlideNextTo(doc, slideId, anchorSlideId, after) }
    if (ok) stayOrShow(presented, slideId, slideId)
    return ok
}

/** Skips or unskips [slideId]. Skipping the presented slide shows the next one that plays; unskipping shows the slide. */
internal fun StudioWorkspaceController.setSlideSkipped(skipped: Boolean, slideId: String? = presentedSlideId): Boolean {
    val target = slideId ?: return false
    val presented = presentedSlideId
    val doc = store.document
    if (skipped && !DeckSlideEdits.canSkipSlide(doc, target)) {
        showNotice(LAST_PLAYING_SLIDE_MESSAGE, StudioNotice.Kind.Warning)
        return false
    }
    val index = doc.slides.indexOfFirst { it.id == target }
    val ok = slideEdit(if (skipped) "Skip slide" else "Unskip slide") { DeckSlideEdits.setSkipped(it, target, skipped) }
    if (!ok) return false
    if (skipped) {
        val slides = store.document.slides
        val next = slides.drop(index + 1).firstOrNull { !it.skipped } ?: slides.take(index).lastOrNull { !it.skipped }
        // The Overview and Edit ▸ Slide ▸ Skipped Slides show the slide as skipped: no message is needed.
        stayOrShow(presented, target, next?.id)
    } else {
        showSlide(target)
    }
    return true
}

/**
 * Shows [slideId] and focuses the Title field of the Design inspector's Slide section, expanding the
 * section first: a collapsed section has no Title field to focus.
 */
internal fun StudioWorkspaceController.renameSlide(slideId: String? = presentedSlideId) {
    val target = slideId ?: return
    if (!canEditSlides) return
    overview.close()
    showSlide(target)
    if (!isInspectorVisible) toggleInspector()
    selectTabInStudio(StudioInspectorTab.Design)
    inspectorSections.setExpanded(SLIDE_SECTION_ID, true)
    elementController.slideSectionRequests.focusTitle = true
}

/** The skipped slides right after [slideId], before the next slide that plays: what its menu can unskip. */
private fun skippedSlidesAfter(document: DeckDocument, slideId: String): List<SlideSpec> {
    val index = document.slides.indexOfFirst { it.id == slideId }
    if (index < 0) return emptyList()
    return document.slides.drop(index + 1).takeWhile { it.skipped }
}

/**
 * The Edit ▸ Slide menu's `Skipped Slides` submenu: one `(label, unskip)` row per skipped slide, in deck
 * order. A skipped slide shows nowhere else when no playing slide comes before it.
 */
internal fun StudioWorkspaceController.skippedSlideMenuItems(): List<Pair<String, () -> Unit>> =
    store.document.slides.withIndex().filter { it.value.skipped }.map { (index, slide) ->
        "${index + 1}. ${slide.title?.takeIf { it.isNotBlank() } ?: "Slide ${index + 1}"}" to { setSlideSkipped(false, slide.id); Unit }
    }

/**
 * The right-click menu rows for [slideId]: insert, duplicate and rename; cut, copy and paste; skip (and unskip
 * the skipped slides that follow it); move up and down; delete. A read-only deck only has Copy Slide. Empty
 * outside Edit mode.
 */
internal fun StudioWorkspaceController.slideMenuEntries(slideId: String): List<CiacolaContextMenuEntry> {
    if (!canCopySlides) return emptyList()
    val doc = store.document
    if (doc.slide(slideId) == null) return emptyList()
    fun entry(action: JewelAction, label: String = action.title, enabled: Boolean = true, onClick: () -> Unit) =
        CiacolaContextMenuEntry.Action(
            label = label,
            shortcutHint = keymap.shortcutText(action),
            enabled = enabled,
            testTag = "ciacola-slide-menu-${action.id.value.substringAfterLast('.')}",
            onClick = onClick,
        )
    val copy = entry(StudioActions.CopySlide) { copySlide(slideId) }
    if (!canEditSlides) return listOf(copy)
    return joinContextMenuSections(
        listOf(
            listOf(
                entry(StudioActions.InsertSlide) { insertSlideAfter(slideId) },
                entry(StudioActions.DuplicateSlide) { duplicateSlide(slideId) },
                entry(StudioActions.RenameSlide) { renameSlide(slideId) },
            ),
            listOf(
                entry(StudioActions.CutSlide, enabled = DeckSlideEdits.canDeleteSlide(doc, slideId)) { cutSlide(slideId) },
                copy,
                entry(StudioActions.PasteSlide, enabled = canPasteSlide) { pasteSlide(slideId) },
            ),
            listOf(entry(StudioActions.SkipSlide, enabled = DeckSlideEdits.canSkipSlide(doc, slideId)) { setSlideSkipped(true, slideId) }) +
                skippedSlidesAfter(doc, slideId).map { skipped ->
                    CiacolaContextMenuEntry.Action(
                        label = "Unskip ${doc.slideName(skipped)}",
                        testTag = "ciacola-slide-menu-unskip-${skipped.id}",
                    ) { setSlideSkipped(false, skipped.id) }
                },
            listOf(
                entry(StudioActions.MoveSlideUp, enabled = DeckSlideEdits.canMoveSlideBy(doc, slideId, -1)) { moveSlide(-1, slideId) },
                entry(StudioActions.MoveSlideDown, enabled = DeckSlideEdits.canMoveSlideBy(doc, slideId, 1)) { moveSlide(1, slideId) },
            ),
            listOf(entry(StudioActions.DeleteSlide, enabled = DeckSlideEdits.canDeleteSlide(doc, slideId)) { deleteSlide(slideId) }),
        ),
    )
}

/** The menu rows for the slide at [sceneIndex] among the slides that play (Overview cards). */
internal fun StudioWorkspaceController.slideMenuEntriesForScene(sceneIndex: Int): List<CiacolaContextMenuEntry> {
    val slideId = store.document.slides.filter { !it.skipped }.getOrNull(sceneIndex)?.id ?: return emptyList()
    return slideMenuEntries(slideId)
}

/** Drops the slide at scene [from] onto scene [to] in the Overview: before it when moving up, after it when moving down. */
internal fun StudioWorkspaceController.moveSlideInOverview(from: Int, to: Int): Boolean {
    if (from == to || !canEditSlides) return false
    val playing = store.document.slides.filter { !it.skipped }
    val moving = playing.getOrNull(from)?.id ?: return false
    val anchor = playing.getOrNull(to)?.id ?: return false
    return moveSlideNextTo(moving, anchor, after = to > from)
}

/** Lets the timeline's slide band offer this workspace's slide menu. */
internal fun StudioWorkspaceController.registerSlideMenus() {
    TimelineSlideMenus.register(timelineController) { slideId -> slideMenuEntries(slideId) }
}

/**
 * Whether [action] has something to do on the presented slide: the first and last playing slides
 * cannot move further, and Paste needs a copied slide. Skip, Cut and Delete stay on, because they say why they refuse.
 */
internal fun StudioWorkspaceController.canRunSlideOperation(action: JewelAction): Boolean {
    if (action == StudioActions.CopySlide) return canCopySlides && presentedSlideId != null
    if (!canEditSlides) return false
    if (action == StudioActions.PasteSlide) return canPasteSlide
    val direction = when (action) {
        StudioActions.MoveSlideUp -> -1
        StudioActions.MoveSlideDown -> 1
        else -> return true
    }
    return presentedSlideId?.let { DeckSlideEdits.canMoveSlideBy(store.document, it, direction) } == true
}

/** Runs one of [StudioActions.SlideOperations] on the presented slide (the Edit ▸ Slide menu). */
internal fun StudioWorkspaceController.runSlideOperation(action: JewelAction) {
    when (action) {
        StudioActions.InsertSlide -> insertSlideAfter()
        StudioActions.DuplicateSlide -> duplicateSlide()
        StudioActions.RenameSlide -> renameSlide()
        StudioActions.CutSlide -> cutSlide()
        StudioActions.CopySlide -> copySlide()
        StudioActions.PasteSlide -> pasteSlide()
        StudioActions.SkipSlide -> setSlideSkipped(true)
        StudioActions.MoveSlideUp -> moveSlide(-1)
        StudioActions.MoveSlideDown -> moveSlide(1)
        StudioActions.DeleteSlide -> deleteSlide()
    }
}

/**
 * In Edit mode, the Overview's slide menu on each grid card, and the cut, copy and paste keys on the card with the
 * keyboard. While slides can be edited, also dragging a card onto another to move that slide.
 */
internal fun StudioWorkspaceController.overviewSlideOperationValues(): Array<ProvidedValue<*>> {
    val editable = canEditSlides
    val menu: @Composable (Int, @Composable () -> Unit) -> Unit = { sceneIndex, content ->
        CiacolaContextMenuArea(entries = { slideMenuEntriesForScene(sceneIndex) }) { content() }
    }
    val reorder: (Int, Int) -> Unit = { from, to -> moveSlideInOverview(from, to) }
    return arrayOf(
        LocalOverviewCardDecorator provides if (canCopySlides) menu else null,
        LocalOverviewKeyBindings provides if (canCopySlides) this::overviewSlideClipboardKeys else null,
        LocalOverviewCardReorder provides if (editable) reorder else null,
    )
}
