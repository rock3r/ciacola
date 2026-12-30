package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.saveInlineTextEdit
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import androidx.compose.runtime.snapshotFlow
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.util.EnumMap
import java.util.EnumSet
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * The Studio windows and overlays that are not the stage, each with the modes it belongs to.
 *
 * This table is the one place that says which surface may stay open in which mode.
 * [StudioModeSurfaces] reads it on every mode change: a surface that is open when Studio enters a
 * mode outside [modes] closes. When [restoresOnReturn] is set and the surface was open in one of its
 * own modes, it opens again when Studio comes back to one of them.
 *
 * Two rules keep Present clean:
 * - Present opens only the surfaces that belong to it ([StudioModeSurfaces.mayOpen]). These are the
 *   Deck Theme and Issues side windows, which are how `F7` and the Issues toggle work in Present, and
 *   the Presenter window, which Present itself opens. Edit and Review may open any surface on purpose
 *   (for example the Review panel from the menu in Edit), and the next mode change closes it.
 * - Every time Studio sets the mode to Present, Clean Show Mode closes every surface except the
 *   Presenter window, the side windows too ([StudioModeSurfaces.cleanShow]). This also happens when
 *   Studio is already in Present, for example when the Presenter view's Close Tools button runs.
 *
 * Each surface also names the [command] that opens it. A surface whose command the open deck does not
 * allow ([StudioNoUsableDeck.allows]) closes when the deck stops being usable, and cannot open until a
 * usable deck is open again ([StudioModeSurfaces.closeWhatNeedsADeck], [StudioModeSurfaces.mayOpen]).
 * It does not open again by itself when the deck works again (see [StudioModeSurfaces.closeWhatNeedsADeck]).
 * A surface with no command needs no deck.
 *
 * Surfaces that are not in this table depend neither on the mode nor on the deck: the quick slide jump
 * (made for Present, and refused with no slide), the Keyboard Shortcuts dialog, and the deck sync and
 * hot reload notices, which already hide while the stage is in front of an audience.
 */
enum class StudioSurface(
    val modes: Set<StudioMode>,
    val restoresOnReturn: Boolean,
    /** The command that opens this surface, or `null` when it needs no deck. */
    val command: JewelAction?,
    /** Whether Clean Show Mode closes this surface. Only the Presenter window, made for Present, stays. */
    val closesForCleanShow: Boolean = true,
) {
    /** The Review panel window. Review opens it. Edit and Present close it, and Review brings it back. */
    ReviewPanel(setOf(StudioMode.Review), restoresOnReturn = true, command = StudioActions.ReviewPanel),

    /**
     * The detached timeline window. Present closes it. Edit docks the timeline again, so it stays closed.
     * A deck with nothing to show closes it too, and in Edit the timeline is then docked ([keepTimelineInEdit]).
     */
    DetachedTimeline(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = false, command = StudioActions.DetachedTimeline),

    /**
     * The Deck Theme side window: the Present form of the Deck Theme dialog, which `F7` opens in
     * Present. Clean Show Mode closes it. Leaving Present keeps it open long enough for Studio to turn
     * it into the Deck Theme dialog.
     */
    DeckThemeSideWindow(StudioMode.entries.toSet(), restoresOnReturn = false, command = StudioActions.DeckTheme),

    /**
     * The Issues side window: the Present form of the Issues dock, which the Issues toggle opens in
     * Present. Clean Show Mode closes it. Leaving Present turns an open one into the Issues dock.
     */
    IssuesSideWindow(StudioMode.entries.toSet(), restoresOnReturn = false, command = StudioActions.Issues),

    /** The Issues dock under the stage. Present closes it, and Edit or Review brings it back. */
    IssuesDock(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = true, command = StudioActions.Issues),

    /** The Deck Theme dialog: an Edit tool. A modal dialog never opens again by itself. */
    DeckThemeDialog(setOf(StudioMode.Edit), restoresOnReturn = false, command = StudioActions.DeckTheme),

    /** The Insights settings dialog: an Edit tool. Its settings belong to Studio, not to the deck. */
    InsightsSettingsDialog(setOf(StudioMode.Edit), restoresOnReturn = false, command = null),

    /** The Pair Fonts and Browse Google Fonts sheets, which open from the Deck Theme dialog. */
    FontSheets(setOf(StudioMode.Edit), restoresOnReturn = false, command = StudioActions.DeckTheme),

    /**
     * The data editor of a table or a chart, which opens from the inspector's Table or Chart section. The
     * section is in the inspector and needs a selected element, so the editor follows the Inspector command.
     */
    DataEditor(setOf(StudioMode.Edit), restoresOnReturn = false, command = StudioActions.Inspector),

    /**
     * The presentation warm-up notice. The Studio shell shows it only in these modes, so it has no
     * open state to close or restore here. With no usable deck the shell shows no stage, so no notice.
     */
    WarmUpNotice(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = false, command = null),

    /**
     * The Presenter window. It belongs to every mode: starting Present opens it, and the user may open
     * it on purpose in Edit and Review. Clean Show Mode keeps it. It needs a slide to show.
     */
    PresenterWindow(
        StudioMode.entries.toSet(),
        restoresOnReturn = false,
        command = StudioActions.PresenterView,
        closesForCleanShow = false,
    ),
    ;

    /** Whether this surface may be open in [mode]. */
    fun belongsTo(mode: StudioMode): Boolean = mode in modes

    /** Whether this surface may be open with [deck]: the same rule as the App Bar and the menus. */
    fun isAllowedOn(deck: StudioNoUsableDeck?): Boolean = command == null || deck.allows(command)
}

/**
 * Closes and restores the [StudioSurface]s when the Studio mode changes, and closes the ones that need
 * a deck when the deck stops being usable. [StudioWorkspaceController] calls [onModeChanged] from its
 * mode setter, so every path into a mode (the App Bar, a shortcut, the Presenter view, a tool that
 * leaves Present) goes through it. [noUsableDeck] reads the open deck's state; the Studio root runs
 * [closeWhatNeedsADeck] each time that state or a surface's open state changes
 * ([followDeckUsability]).
 */
class StudioModeSurfaces(private val noUsableDeck: () -> StudioNoUsableDeck? = { null }) {
    private class Binding(val isOpen: () -> Boolean, val setOpen: (Boolean) -> Unit)

    private val bindings = EnumMap<StudioSurface, Binding>(StudioSurface::class.java)
    private val closedByModeChange: MutableSet<StudioSurface> = EnumSet.noneOf(StudioSurface::class.java)

    /** Connects [surface] to its open state. A later call for the same surface replaces the earlier one. */
    fun bind(surface: StudioSurface, isOpen: () -> Boolean, setOpen: (Boolean) -> Unit) {
        bindings[surface] = Binding(isOpen, setOpen)
    }

    /**
     * Whether [surface] may open now, in [mode]. With no usable deck, a surface that needs one never
     * opens. Present opens only its own surfaces. Edit and Review may open any surface on purpose, and
     * the next mode change closes it.
     */
    fun mayOpen(surface: StudioSurface, mode: StudioMode): Boolean =
        surface.isAllowedOn(noUsableDeck()) && (mode != StudioMode.Present || surface.belongsTo(StudioMode.Present))

    /**
     * Clean Show Mode: closes every open surface, including the ones that belong to Present, except
     * the Presenter window. Studio runs it each time it sets the mode to Present, also when it is
     * already in Present. Surfaces that [onModeChanged] closed on the way in keep their place to come back.
     */
    fun cleanShow() {
        for ((surface, binding) in bindings) {
            if (surface.closesForCleanShow && binding.isOpen()) binding.setOpen(false)
        }
    }

    /** Whether a mode change closed [surface] and will open it again in one of its own modes. */
    fun willRestore(surface: StudioSurface): Boolean = surface in closedByModeChange

    /** Closes what does not belong to [to], and opens again what a mode change closed in [to]'s surfaces. */
    fun onModeChanged(from: StudioMode, to: StudioMode) {
        if (from == to) return
        val deck = noUsableDeck()
        for ((surface, binding) in bindings) {
            if (surface.belongsTo(to)) {
                val restore = closedByModeChange.remove(surface) && surface.isAllowedOn(deck)
                if (restore && !binding.isOpen()) binding.setOpen(true)
            } else if (binding.isOpen()) {
                binding.setOpen(false)
                if (surface.restoresOnReturn && surface.belongsTo(from)) closedByModeChange += surface
            }
        }
    }

    /** The open surfaces that the open deck does not allow: [closeWhatNeedsADeck] closes them. */
    fun openSurfacesThatNeedADeck(): List<StudioSurface> {
        val deck = noUsableDeck() ?: return emptyList()
        return bindings.entries.filter { (surface, binding) -> !surface.isAllowedOn(deck) && binding.isOpen() }.map { it.key }
    }

    /**
     * Closes every open surface that needs a usable deck while the deck has nothing to show, and
     * forgets the ones a mode change would have brought back.
     *
     * Nothing comes back by itself when a usable deck opens again. That deck is often another deck,
     * chosen from the switcher or the Reopen button, and a window that opens on its own (the Presenter
     * window may open on another screen) is a surprise. Each surface opens again with one key.
     */
    fun closeWhatNeedsADeck() {
        val deck = noUsableDeck() ?: return
        closedByModeChange.removeAll { !it.isAllowedOn(deck) }
        for ((surface, binding) in bindings) {
            if (!surface.isAllowedOn(deck) && binding.isOpen()) binding.setOpen(false)
        }
    }
}

/**
 * Keeps [StudioWorkspaceController.modeSurfaces] in step with the open deck for as long as it runs.
 * The Studio root runs it in a `LaunchedEffect`.
 *
 * It watches the deck's state itself, not only the open surfaces. So every change into a deck with
 * nothing to show runs [StudioModeSurfaces.closeWhatNeedsADeck], even when nothing is open at that
 * moment: that also forgets what a mode change would have brought back. It also watches the open
 * state of every surface that needs a deck, so one that opens while there is no usable deck (by any
 * path, or as a window that a deck switch rebuilt open) closes at once.
 */
internal suspend fun StudioWorkspaceController.followDeckUsability() {
    snapshotFlow { noUsableDeck to modeSurfaces.openSurfacesThatNeedADeck() }
        .collect { (deck, _) -> if (deck != null) modeSurfaces.closeWhatNeedsADeck() }
}

/** Connects the [StudioSurface]s that the workspace can open and close to [StudioWorkspaceController.modeSurfaces]. */
internal fun StudioWorkspaceController.bindModeSurfaces() {
    val surfaces = modeSurfaces
    surfaces.bind(StudioSurface.ReviewPanel, { isReviewPanelOpenProvider() }) { open ->
        if (open != isReviewPanelOpenProvider()) onToggleReviewPanel?.invoke()
    }
    surfaces.bind(StudioSurface.DetachedTimeline, { timelineWindow?.detachedWindowVisible == true }) { open ->
        timelineWindow?.detachedWindowVisible = open
        keepTimelineInEdit()
    }
    surfaces.bind(StudioSurface.DeckThemeSideWindow, { designSidecarVisibleProvider() }) { setDesignSidecarVisible(it) }
    surfaces.bind(StudioSurface.IssuesSideWindow, { lintSidecarVisibleProvider() }) { setLintSidecarVisible(it) }
    surfaces.bind(StudioSurface.IssuesDock, { issuesDockOpen }) { issuesDockOpen = it }
    surfaces.bind(StudioSurface.DeckThemeDialog, { themeSheetOpen }) { themeSheetOpen = it }
    surfaces.bind(StudioSurface.InsightsSettingsDialog, { insightsSettingsOpen }) { insightsSettingsOpen = it }
    surfaces.bind(StudioSurface.FontSheets, { fontSheets.isOpen }) { open -> if (!open) fontSheets.close() }
    surfaces.bind(StudioSurface.DataEditor, { elementController.editedData != null }) { open ->
        if (!open) elementController.editedData = null
    }
    surfaces.bind(StudioSurface.PresenterWindow, { isPresenterOpenProvider() }) { open ->
        if (open != isPresenterOpenProvider()) onTogglePresenter?.invoke()
    }
}

/**
 * Docks the timeline when Studio is in Edit and the timeline is in no window. The inspector and element
 * picking are there only with the timeline, so without it nothing on the stage could be edited.
 */
internal fun StudioWorkspaceController.keepTimelineInEdit() {
    val window = timelineWindow ?: return
    if (mode == StudioMode.Edit && !window.authoringActive) window.dockedInStoryWindow = true
}

/**
 * Clean Show Mode's own clean-up, before Studio enters Present: the docked timeline folds, open text
 * edits are saved, the selection clears, and Review's inspect mode and popups go away. The side
 * windows and overlays close through [StudioModeSurfaces] when the mode changes.
 */
internal fun closeStudioAuthoringChrome(
    timelineWindow: DocumentTimelineWindow,
    elementController: DocumentElementInspectorController,
    reviewStageCoordinator: ReviewStageCoordinator,
) {
    timelineWindow.dockedInStoryWindow = false
    elementController.saveInlineTextEdit()
    elementController.selectNode(null)
    reviewStageCoordinator.inspectModeEnabled = false
    reviewStageCoordinator.dismissActivePopups()
}
