package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.saveInlineTextEdit
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import java.util.EnumMap
import java.util.EnumSet

/**
 * The Studio windows and overlays that are not the stage, each with the modes it belongs to.
 *
 * This table is the one place that says which surface may stay open in which mode.
 * [StudioModeSurfaces] reads it on every mode change: a surface that is open when Studio enters a
 * mode outside [modes] closes. When [restoresOnReturn] is set and the surface was open in one of its
 * own modes, it opens again when Studio comes back to one of them.
 *
 * Two rules keep Present clean:
 * - Present opens only the surfaces that belong to it ([StudioModeSurfaces.mayOpen]). Only the Deck
 *   Theme and Issues side windows do: they are how `F7` and the Issues toggle work in Present. Edit and
 *   Review may open any surface on purpose (for example the Review panel from the menu in Edit), and
 *   the next mode change closes it.
 * - Every time Studio sets the mode to Present, Clean Show Mode closes every surface, the side windows
 *   too ([StudioModeSurfaces.cleanShow]). This also happens when Studio is already in Present, for
 *   example when the Presenter view's Close Tools button runs.
 *
 * Surfaces that are not in this table do not depend on the mode: the Presenter window and the quick
 * slide jump (both made for Present), the Keyboard Shortcuts dialog, and the deck sync and hot reload
 * notices, which already hide while the stage is in front of an audience.
 */
enum class StudioSurface(val modes: Set<StudioMode>, val restoresOnReturn: Boolean) {
    /** The Review panel window. Review opens it. Edit and Present close it, and Review brings it back. */
    ReviewPanel(setOf(StudioMode.Review), restoresOnReturn = true),

    /** The detached timeline window. Present closes it. Edit docks the timeline again, so it stays closed. */
    DetachedTimeline(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = false),

    /**
     * The Deck Theme side window: the Present form of the Deck Theme dialog, which `F7` opens in
     * Present. Clean Show Mode closes it. Leaving Present keeps it open long enough for Studio to turn
     * it into the Deck Theme dialog.
     */
    DeckThemeSideWindow(StudioMode.entries.toSet(), restoresOnReturn = false),

    /**
     * The Issues side window: the Present form of the Issues dock, which the Issues toggle opens in
     * Present. Clean Show Mode closes it. Leaving Present turns an open one into the Issues dock.
     */
    IssuesSideWindow(StudioMode.entries.toSet(), restoresOnReturn = false),

    /** The Issues dock under the stage. Present closes it, and Edit or Review brings it back. */
    IssuesDock(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = true),

    /** The Deck Theme dialog: an Edit tool. A modal dialog never opens again by itself. */
    DeckThemeDialog(setOf(StudioMode.Edit), restoresOnReturn = false),

    /** The Insights settings dialog: an Edit tool. */
    InsightsSettingsDialog(setOf(StudioMode.Edit), restoresOnReturn = false),

    /** The Pair Fonts and Browse Google Fonts sheets, which open from the Deck Theme dialog. */
    FontSheets(setOf(StudioMode.Edit), restoresOnReturn = false),

    /**
     * The presentation warm-up notice. The Studio shell shows it only in these modes, so it has no
     * open state to close or restore here.
     */
    WarmUpNotice(setOf(StudioMode.Edit, StudioMode.Review), restoresOnReturn = false),
    ;

    /** Whether this surface may be open in [mode]. */
    fun belongsTo(mode: StudioMode): Boolean = mode in modes
}

/**
 * Closes and restores the [StudioSurface]s when the Studio mode changes. [StudioWorkspaceController]
 * calls [onModeChanged] from its mode setter, so every path into a mode (the App Bar, a shortcut, the
 * Presenter view, a tool that leaves Present) goes through it.
 */
class StudioModeSurfaces {
    private class Binding(val isOpen: () -> Boolean, val setOpen: (Boolean) -> Unit)

    private val bindings = EnumMap<StudioSurface, Binding>(StudioSurface::class.java)
    private val closedByModeChange: MutableSet<StudioSurface> = EnumSet.noneOf(StudioSurface::class.java)

    /** Connects [surface] to its open state. A later call for the same surface replaces the earlier one. */
    fun bind(surface: StudioSurface, isOpen: () -> Boolean, setOpen: (Boolean) -> Unit) {
        bindings[surface] = Binding(isOpen, setOpen)
    }

    /**
     * Whether [surface] may open now, in [mode]. Present opens only its own surfaces. Edit and Review
     * may open any surface on purpose, and the next mode change closes it.
     */
    fun mayOpen(surface: StudioSurface, mode: StudioMode): Boolean =
        mode != StudioMode.Present || surface.belongsTo(StudioMode.Present)

    /**
     * Clean Show Mode: closes every open surface, including the ones that belong to Present. Studio
     * runs it each time it sets the mode to Present, also when it is already in Present. Surfaces that
     * [onModeChanged] closed on the way in keep their place to come back.
     */
    fun cleanShow() {
        for (binding in bindings.values) {
            if (binding.isOpen()) binding.setOpen(false)
        }
    }

    /** Whether a mode change closed [surface] and will open it again in one of its own modes. */
    fun willRestore(surface: StudioSurface): Boolean = surface in closedByModeChange

    /** Closes what does not belong to [to], and opens again what a mode change closed in [to]'s surfaces. */
    fun onModeChanged(from: StudioMode, to: StudioMode) {
        if (from == to) return
        for ((surface, binding) in bindings) {
            if (surface.belongsTo(to)) {
                if (closedByModeChange.remove(surface) && !binding.isOpen()) binding.setOpen(true)
            } else if (binding.isOpen()) {
                binding.setOpen(false)
                if (surface.restoresOnReturn && surface.belongsTo(from)) closedByModeChange += surface
            }
        }
    }
}

/** Connects the [StudioSurface]s that the workspace can open and close to [StudioWorkspaceController.modeSurfaces]. */
internal fun StudioWorkspaceController.bindModeSurfaces() {
    val surfaces = modeSurfaces
    surfaces.bind(StudioSurface.ReviewPanel, { isReviewPanelOpenProvider() }) { open ->
        if (open != isReviewPanelOpenProvider()) onToggleReviewPanel?.invoke()
    }
    surfaces.bind(StudioSurface.DetachedTimeline, { timelineWindow?.detachedWindowVisible == true }) { open ->
        timelineWindow?.detachedWindowVisible = open
    }
    surfaces.bind(StudioSurface.DeckThemeSideWindow, { designSidecarVisibleProvider() }) { setDesignSidecarVisible(it) }
    surfaces.bind(StudioSurface.IssuesSideWindow, { lintSidecarVisibleProvider() }) { setLintSidecarVisible(it) }
    surfaces.bind(StudioSurface.IssuesDock, { issuesDockOpen }) { issuesDockOpen = it }
    surfaces.bind(StudioSurface.DeckThemeDialog, { themeSheetOpen }) { themeSheetOpen = it }
    surfaces.bind(StudioSurface.InsightsSettingsDialog, { insightsSettingsOpen }) { insightsSettingsOpen = it }
    surfaces.bind(StudioSurface.FontSheets, { fontSheets.isOpen }) { open -> if (!open) fontSheets.close() }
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
