@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.CopiedSlide
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSlidePaste
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.inspector.design.DeckFolders
import dev.sebastiano.ciacola.inspector.design.PastedSlideFiles
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import java.lang.ref.WeakReference
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * The slides that Copy Slide or Cut Slide took. There is one clipboard for the whole app, so it stays when another deck
 * opens. It is not the system clipboard, and later edits of the slides do not change it.
 */
internal object StudioSlideClipboard {
    /** Snapshot state, so the menus follow it. */
    var content: Content? by mutableStateOf(null)

    /** Pastes from another deck run one after the other, so each one sees the files and the slides of the last. */
    val pasteTurn = Mutex()

    /**
     * The slides [copied] together, in deck order, with what a paste needs from their deck: the [folders] of the files, the [place] of the deck file or
     * document, and the [specimens]. [wasCut] is `true` when Cut Slide removed the slides from their deck.
     */
    class Content(
        val copied: List<CopiedSlide>,
        val wasCut: Boolean,
        val folders: DeckFolders,
        val place: Path?,
        val specimens: DeckSpecimenRegistry,
        store: DeckDocumentStore,
    ) {
        private val store = WeakReference(store)

        /** Whether the slides come from the deck that [workspace] shows, also when that deck was closed in between. */
        fun isFrom(workspace: StudioWorkspaceController): Boolean =
            store.get() === workspace.store || (place != null && place == workspace.deckFallback.currentFile)
    }
}

/** Whether there are slides to paste, in a deck that can take it. */
internal val StudioWorkspaceController.canPasteSlide: Boolean
    get() = canEditSlides && StudioSlideClipboard.content != null

/** Copies [slideIds] to [StudioSlideClipboard], with the text that the author is typing. Works in a read-only deck too. */
internal fun StudioWorkspaceController.copySlides(slideIds: List<String>): Boolean {
    StudioSlideClipboard.content = takeSlides(slideIds, wasCut = false) ?: return false
    return true
}

/** Copies [slideId] (see [copySlides]). */
internal fun StudioWorkspaceController.copySlide(slideId: String? = presentedSlideId): Boolean = copySlides(listOfNotNull(slideId))

/** Cuts [slideId] (see [cutSlides]). */
internal fun StudioWorkspaceController.cutSlide(slideId: String? = presentedSlideId): Boolean = cutSlides(listOfNotNull(slideId))

/** Copies [slideIds], then deletes them as [deleteSlides] does. A refused deletion leaves the clipboard as it was. */
internal fun StudioWorkspaceController.cutSlides(slideIds: List<String>): Boolean {
    if (!canEditSlides) return false
    val taken = takeSlides(slideIds, wasCut = true) ?: return false
    if (!deleteSlides(taken.copied.map { it.slide.id }, command = "Cut", verb = "Cut")) return false
    StudioSlideClipboard.content = taken
    return true
}

private fun StudioWorkspaceController.takeSlides(slideIds: List<String>, wasCut: Boolean): StudioSlideClipboard.Content? {
    if (!canCopySlides) return null
    elementController.saveOpenTextEdits() // The text editor on the stage too, or the copy has the old text.
    saveBeforeSlideCommand()
    val document = store.document
    val slides = document.slides.filter { it.id in slideIds }.ifEmpty { return null }
    return StudioSlideClipboard.Content(
        copied = slides.map { CopiedSlide(it, document, themeController.activeThemeName) },
        wasCut = wasCut,
        folders = deckFolders(),
        place = deckFallback.currentFile,
        specimens = elementController.specimens,
        store = store,
    )
}

private fun StudioWorkspaceController.deckFolders() = DeckFolders(lintController.deckDir, lintController.assetsDir)

/**
 * Pastes the copied slides after [afterSlideId], or at the end of a deck without it, as one undo step, and shows them.
 *
 * In the deck that they came from, this happens at once. In another deck, their files are copied first, off the UI
 * thread. Nothing is pasted when that deck is closed, switched or made read-only in the meantime, and the
 * copied files go away again.
 */
internal fun StudioWorkspaceController.pasteSlide(afterSlideId: String? = presentedSlideId) {
    if (!canEditSlides) return
    val content = StudioSlideClipboard.content ?: return
    if (content.isFrom(this)) {
        pasteInItsOwnDeck(content, afterSlideId)
        return
    }
    // An open text edit would make the paste wait until the author leaves the text.
    elementController.saveOpenTextEdits()
    saveBeforeSlideCommand()
    val targetStore = store
    val scope = ioScope
    if (scope == null) {
        val files = filesFor(content).prepare()
        if (!finishPaste(files, content.copied.size, targetStore, afterSlideId)) files.discard()
        return
    }
    scope.launch {
        StudioSlideClipboard.pasteTurn.withLock {
            if (store !== targetStore) return@withLock
            val files = filesFor(content)
            var isPasted = false
            try {
                withContext(Dispatchers.IO) { files.prepare() }
                // The store takes no edit during a drag, so the slide waits for its end.
                snapshotFlow { store !== targetStore || !targetStore.hasOpenTransaction }.first { ready -> ready }
                isPasted = finishPaste(files, content.copied.size, targetStore, afterSlideId)
            } finally {
                if (!isPasted) withContext(NonCancellable + Dispatchers.IO) { files.discard() }
            }
        }
    }
}

private fun StudioWorkspaceController.pasteInItsOwnDeck(content: StudioSlideClipboard.Content, afterSlideId: String?) {
    var pasted = emptyList<String>()
    val ok = slideEdit(slidesLabel("Paste", content.copied.size)) { doc ->
        DeckSlidePaste.pasteInSameDeck(
            document = doc,
            copied = content.copied,
            afterSlideId = afterSlideId,
            reservedIds = slideIdsInUseOutsideDeck(),
            keepIds = content.wasCut,
            specimens = elementController.specimens,
        ).also { pasted = it.second }.first
    }
    if (!ok) return
    showNewSlides(pasted)
    tellAboutPaste(pasted, missingFiles = 0, missingFonts = emptySet())
}

private fun StudioWorkspaceController.filesFor(content: StudioSlideClipboard.Content) = PastedSlideFiles(
    copied = content.copied,
    sourceFolders = content.folders,
    target = store.document,
    targetFolders = deckFolders(),
    targetThemeName = themeController.activeThemeName,
    sourceDocument = content.place,
    specimens = content.specimens,
)

/** Makes the edit, after the files are in place. Returns `false` when the slides are not in the deck. */
private fun StudioWorkspaceController.finishPaste(
    files: PastedSlideFiles,
    count: Int,
    targetStore: DeckDocumentStore,
    afterSlideId: String?,
): Boolean {
    // Another deck is open now. The author did not ask for the slides there.
    if (store !== targetStore) return false
    // The slide to paste after can be gone by now.
    val anchor = afterSlideId?.takeIf { store.document.slide(it) != null } ?: presentedSlideId
    var pasted = emptyList<String>()
    val ok = slideEdit(slidesLabel("Paste", count)) { doc ->
        files.pasteInto(doc, anchor, slideIdsInUseOutsideDeck(), themeController.activeThemeName)
            .also { pasted = it.second }.first
    }
    if (!ok) {
        val subject = if (count == 1) "The slide was" else "The $count slides were"
        showNotice("$subject not pasted, because this deck cannot be edited right now.", StudioNotice.Kind.Warning)
        return false
    }
    showNewSlides(pasted)
    tellAboutPaste(pasted, files.missingFiles, files.missingFonts)
    return true
}

/** Says what the stage does not show about the pasted slides [slideIds]. A paste with nothing to say shows no message. */
private fun StudioWorkspaceController.tellAboutPaste(slideIds: List<String>, missingFiles: Int, missingFonts: Set<String>) {
    val document: DeckDocument = store.document
    val zooms = slideIds.mapNotNull(document::slide).sumOf { DeckSlidePaste.zoomsWithoutSlide(document, it) }
    val parts = buildList {
        if (missingFiles == 1) add("1 file could not be found or copied")
        if (missingFiles > 1) add("$missingFiles files could not be found or copied")
        if (missingFonts.isNotEmpty()) add("These fonts could not be copied: ${missingFonts.joinToString(", ")}")
        if (zooms == 1) add("1 zoom shows a slide that is not in this deck")
        if (zooms > 1) add("$zooms zooms show slides that are not in this deck")
    }
    if (parts.isEmpty()) return
    val isLoss = missingFiles > 0 || missingFonts.isNotEmpty()
    showNotice(
        "Pasted ${if (slideIds.size == 1) "the slide" else "${slideIds.size} slides"}. ${parts.joinToString(". ")}.",
        if (isLoss) StudioNotice.Kind.Warning else StudioNotice.Kind.Information,
    )
}

/** Compares by value, so a recomposition keeps the bindings. */
private data class OverviewCardKeys(val workspace: StudioWorkspaceController, val currentSceneIndex: () -> Int?) {
    val slideId: String?
        get() = currentSceneIndex()?.let { index -> workspace.store.document.slides.filter { !it.skipped }.getOrNull(index)?.id }

    /** All selected slides, or the one with the keyboard. Empty while the keyboard is in Quick Jump. */
    val targets: List<String>
        get() = slideId?.let(workspace::slideCommandTargets).orEmpty()
}

/**
 * The normal cut, copy, paste and Select All keys, on the slide card that has the keyboard or on all selected ones.
 * Once per press: a held key acts once.
 */
private val OverviewSlideClipboardBindings: List<ObservedShortcut<OverviewCardKeys>> = listOf(
    ObservedShortcut<OverviewCardKeys>(
        StudioActions.CutElements,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.workspace.canEditSlides && it.slideId != null },
    ) { keys -> keys.workspace.cutSlides(keys.targets) },
    ObservedShortcut<OverviewCardKeys>(
        StudioActions.CopyElements,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.workspace.canCopySlides && it.slideId != null },
    ) { keys -> keys.workspace.copySlides(keys.targets) },
    ObservedShortcut<OverviewCardKeys>(
        StudioActions.PasteElements,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.workspace.canPasteSlide && it.slideId != null },
    ) { keys -> keys.workspace.pasteSlide(keys.targets.lastOrNull()) },
    ObservedShortcut<OverviewCardKeys>(
        StudioActions.SelectAllElements,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.workspace.canCopySlides && it.slideId != null },
    ) { keys -> keys.workspace.selectAllSlides() },
)

/** Binds the clipboard keys in the Overview (see `LocalOverviewKeyBindings`). */
internal fun StudioWorkspaceController.overviewSlideClipboardKeys(currentSceneIndex: () -> Int?): Modifier =
    Modifier.observedShortcuts(OverviewSlideClipboardBindings, OverviewCardKeys(this, currentSceneIndex))
