@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.HistoryActionNames
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.inspector.element.DocumentMarkOps
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.window.MenuBarScope
import androidx.compose.ui.window.MenuScope
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.timeline.canAddBuildStep
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.welcome.DeckFileCommands
import dev.sebastiano.ciacola.welcome.OpenRecentMenu
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** App-level commands the File and View menus need beyond [StudioWorkspaceController]. */
class StudioMenuActions(
    val onOpenDeck: () -> Unit,
    val onExportPdf: () -> Unit,
    val onExportVideo: () -> Unit,
    /** Saves the slide on stage, at its current build step, as a PNG or JPEG image. */
    val onExportSlideImage: () -> Unit,
    val isExporting: Boolean,
    val reducedMotion: Boolean,
    val onToggleReducedMotion: () -> Unit,
    val ambientLoopsPaused: Boolean,
    val onToggleAmbientLoopsPaused: () -> Unit,
    /** Opens Quick Jump (the App Bar breadcrumb's action); `null` leaves the breadcrumb as plain text. */
    val onOpenQuickJump: (() -> Unit)? = null,
    /** Whether presenting starts with a warm-up; `null` toggle hides the menu item. */
    val presentationWarmUp: Boolean = false,
    val onTogglePresentationWarmUp: (() -> Unit)? = null,
    /** Whether the open deck has a file with recovery copies to list, and no sync action runs. The menu item reads it. */
    val canOpenRecoveryCopy: () -> Boolean = { false },
    val onOpenRecoveryCopy: () -> Unit = {},
    /** New Deck, Open Recent and Close Deck. */
    val deckFiles: DeckFileCommands = DeckFileCommands(),
)

/**
 * Menu items that other windows own (the Story window's Fullscreen and Scale, and each sidecar
 * window's commands). [StudioMenus] places them in its own menus instead of giving each window a
 * top-level menu.
 */
class StudioMenuSections(
    /** Fullscreen and the Scale submenu of the Story window. */
    val stageWindowItems: @Composable MenuScope.() -> Unit,
    /** One radio item per deck. */
    val deckItems: @Composable MenuScope.() -> Unit,
    /** Presenter View, Build Step navigation, Jump to Slide, curtains and displays. */
    val showItems: @Composable MenuScope.() -> Unit,
    /** Timeline docking, the detached Timeline window and Timeline zoom. */
    val timelineItems: @Composable MenuScope.() -> Unit,
    /** Inspect mode, stage pins, the Review panel and the comment queue. */
    val reviewItems: @Composable MenuScope.() -> Unit,
    /** Deck themes, motion and the Theme & Palette inspector. */
    val themeItems: @Composable MenuScope.() -> Unit,
    /** The Deck Linter panel and its checks. */
    val linterItems: @Composable MenuScope.() -> Unit,
    /** The Insights settings sheet. */
    val insightsSettingsItem: @Composable MenuScope.() -> Unit,
    /** One radio item per inspector tab. */
    val inspectorTabItems: @Composable MenuScope.() -> Unit,
)

/** The top-level menus [StudioMenus] adds, in menu bar order. Help is always last. */
val StudioMenuTitles: List<String> = listOf("File", "Edit", "View", "Deck", "Show", "Window", "Help")

/**
 * Studio's whole menu bar: File, Edit, View, Deck, Show, Window and Help, in macOS order. Studio
 * labels and accelerators come from [StudioWorkspaceController.keymap], so every accelerator uses the
 * host OS's primary modifier.
 *
 * The side windows' items in [sections] follow the same rule as Studio's own items: they read
 * [LocalStudioCommandAvailability], which asks [StudioNoUsableDeck.allows] for the open deck.
 */
@Composable
fun MenuBarScope.StudioMenus(
    workspace: StudioWorkspaceController,
    actions: StudioMenuActions,
    sections: StudioMenuSections,
) {
    val availability = remember(workspace) { { action: JewelAction -> workspace.noUsableDeck.allows(action) } }
    CompositionLocalProvider(LocalStudioCommandAvailability provides availability) {
        StudioMenusContent(workspace, actions, sections)
    }
}

@Composable
private fun MenuBarScope.StudioMenusContent(
    workspace: StudioWorkspaceController,
    actions: StudioMenuActions,
    sections: StudioMenuSections,
) {
    Menu("File") {
        CommandItem(workspace, StudioActions.NewDeck, onClick = actions.deckFiles.onNewDeck)
        CommandItem(workspace, StudioActions.OpenDeck, onClick = actions.onOpenDeck)
        OpenRecentMenu(actions.deckFiles) { action, run -> workspace.runCommand(action, StudioCommandGate.Origin.Menu, run) }
        // Not while an audience sees the slides: it would end the show.
        CommandItem(
            workspace,
            StudioActions.CloseDeck,
            enabled = !workspace.isStageShownToAudience,
            onClick = actions.deckFiles.onCloseDeck,
        )
        CommandItem(
            workspace,
            StudioActions.OpenRecoveryCopy,
            enabled = actions.canOpenRecoveryCopy(),
            onClick = actions.onOpenRecoveryCopy,
        )
        Separator()
        Menu("Export") {
            CommandItem(
                workspace,
                StudioActions.ExportPdf,
                text = "PDF…",
                enabled = !actions.isExporting,
                onClick = actions.onExportPdf,
            )
            CommandItem(
                workspace,
                StudioActions.ExportVideo,
                text = "Video (MP4)…",
                enabled = !actions.isExporting,
                onClick = actions.onExportVideo,
            )
            CommandItem(
                workspace,
                StudioActions.ExportSlideImage,
                text = "Current Slide as Image…",
                enabled = !actions.isExporting,
                onClick = actions.onExportSlideImage,
            )
        }
        actions.deckFiles.onExit?.let { exit ->
            Separator()
            CommandItem(workspace, StudioActions.Exit, onClick = exit)
        }
    }
    Menu("Edit") { EditItems(workspace) }
    Menu("View") { ViewItems(workspace, actions, sections) }
    Menu("Deck") {
        sections.deckItems(this)
        Separator()
        sections.insightsSettingsItem(this)
        Menu("Theme") { sections.themeItems(this) }
        Menu("Check for Issues") { sections.linterItems(this) }
        Menu("Review Comments") { sections.reviewItems(this) }
    }
    Menu("Show") { sections.showItems(this) }
    Menu("Window") {
        sections.timelineItems(this)
        Separator()
        sections.inspectorTabItems(this)
    }
    Menu("Help") {
        CommandItem(
            workspace,
            StudioActions.KeyboardShortcuts,
            withShortcut = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen,
            onClick = { workspace.shortcutsDialogOpen = true },
        )
        Separator()
        CommandItem(workspace, StudioActions.ShowLogFile, onClick = { CiacolaLogging.revealLogFile() })
    }
}

@Composable
private fun MenuScope.EditItems(workspace: StudioWorkspaceController) {
    // A focused text field owns its own undo stack, so document undo/redo steps aside entirely:
    // no accelerator a native menu bar could consume before the field sees the key. A captured
    // keyboard specimen likewise keeps every key, so the accelerators go away while it holds
    // capture, but an explicit menu click still undoes the document.
    val textEditing = workspace.isTextEditingActive
    val withShortcut = !textEditing && !workspace.isKeyboardCapturedBySpecimen
    // The items name the change they undo or redo ("Undo Move slide"), and read plain "Undo" when disabled.
    val canUndo = workspace.store.canUndo && !textEditing
    val canRedo = workspace.store.canRedo && !textEditing
    CommandItem(
        workspace,
        StudioActions.Undo,
        text = HistoryActionNames.undoTitle(workspace.store.undoLabel.takeIf { canUndo }),
        enabled = canUndo,
        withShortcut = withShortcut,
        onClick = { workspace.undo() },
    )
    CommandItem(
        workspace,
        StudioActions.Redo,
        text = HistoryActionNames.redoTitle(workspace.store.redoLabel.takeIf { canRedo }),
        enabled = canRedo,
        withShortcut = withShortcut,
        onClick = { workspace.redo() },
    )
    Separator()
    ClipboardItems(workspace)
    Separator()
    CommandItem(
        workspace,
        StudioActions.AddBuildStep,
        enabled = workspace.mode == StudioMode.Edit &&
            workspace.timelineController.run { currentPresentedSlideId?.let(::canAddBuildStep) == true },
        withShortcut = withShortcut,
        onClick = { workspace.addBuildStep() },
    )
    CommandItem(
        workspace,
        StudioActions.AddAnimation,
        enabled = workspace.mode == StudioMode.Edit && !workspace.isStageCoveredByOverview && !workspace.store.isReadOnly &&
            workspace.elementController.selectedNodeId != null,
        withShortcut = withShortcut,
        onClick = { workspace.openAddAnimationForNode() },
    )
    CommandItem(
        workspace,
        StudioActions.AddTransition,
        enabled = !textEditing && workspace.canAddTransition,
        withShortcut = withShortcut,
        onClick = { workspace.openAddTransition() },
    )
    for ((action, style) in listOf(StudioActions.AddHighlight to MarkStyles.HIGHLIGHTER, StudioActions.AddUnderline to MarkStyles.UNDERLINE)) {
        CommandItem(
            workspace,
            action,
            enabled = workspace.mode == StudioMode.Edit && !workspace.isStageCoveredByOverview && !textEditing &&
                DocumentMarkOps.canAddMark(workspace.elementController),
            withShortcut = withShortcut,
            onClick = { DocumentMarkOps.addMark(workspace.elementController, style) },
        )
    }
    CommandItem(
        workspace,
        StudioActions.AskAgent,
        enabled = !workspace.isStageShownToAudience,
        withShortcut = withShortcut,
        onClick = { workspace.askAgentAbout() },
    )
    Separator()
    SlideItems(workspace)
}

/**
 * Edit ▸ Slide: the slide operations on the slide on stage, or on the slides selected in the Overview, and a `Skipped Slides` submenu that
 * lists every skipped slide so it can be unskipped.
 */
@Composable
private fun MenuScope.SlideItems(workspace: StudioWorkspaceController) {
    Menu("Slide") {
        val enabled = workspace.canEditSlides && !workspace.isTextEditingActive
        // A text field or a captured keyboard specimen keeps its keys, as in the View menu.
        val withShortcut = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen
        val targets = workspace.slideCommandTargets()
        StudioActions.SlideOperations.forEach {
            // Not `enabled`: a read-only deck can still copy a slide.
            val canRun = !workspace.isTextEditingActive && workspace.canRunSlideOperation(it)
            CommandItem(workspace, it, slideCommandTitle(it, targets), canRun, withShortcut) { workspace.runSlideOperation(it) }
        }
        val skipped = workspace.skippedSlideMenuItems()
        Menu("Skipped Slides", enabled = enabled && skipped.isNotEmpty()) { skipped.forEach { (label, unskip) -> Item(label, onClick = unskip) } }
    }
}

@Composable
private fun MenuScope.ViewItems(
    workspace: StudioWorkspaceController,
    actions: StudioMenuActions,
    sections: StudioMenuSections,
) {
    // Like the window's key handler, View accelerators yield while a text field or a captured
    // keyboard specimen owns the keyboard (a native menu bar would otherwise take keys such as
    // F7 first). The items stay clickable.
    val withShortcut = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen
    StudioMode.entries.forEachIndexed { index, mode ->
        val action = StudioActions.Modes[index]
        RadioButtonItem(
            text = action.title,
            selected = workspace.mode == mode,
            enabled = workspace.noUsableDeck.allows(action),
            shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
            onClick = { workspace.runCommand(action, StudioCommandGate.Origin.Menu) { workspace.switchMode(mode) } },
        )
    }
    Separator()
    // One item per panel, named as in the App Bar. Each panel's own menu no longer lists it.
    ToggleItem(
        workspace,
        StudioActions.Timeline,
        workspace.isTimelineTracksOpen,
        withShortcut,
        workspace::toggleStudioTimeline,
    )
    ToggleItem(
        workspace,
        StudioActions.DetachedTimeline,
        workspace.timelineWindow?.detachedWindowVisible == true,
        withShortcut,
        workspace::toggleDetachedTimeline,
    )
    ToggleItem(
        workspace,
        StudioActions.Inspector,
        workspace.isInspectorVisible,
        withShortcut,
        workspace::toggleInspector,
    )
    ToggleItem(
        workspace,
        StudioActions.DeckTheme,
        // Present shows Deck Theme and Issues as side windows, so the check mark covers both forms.
        workspace.isDesignEditorVisible,
        withShortcut,
        workspace::toggleDesignSystemEditor,
    )
    ToggleItem(workspace, StudioActions.Issues, workspace.isLinterVisible, withShortcut, workspace::toggleDeckLinter)
    ToggleItem(workspace, StudioActions.Overview, workspace.overviewOpen, withShortcut, workspace::toggleOverview)
    Separator()
    WindowToggleItem(workspace, StudioActions.PresenterView, workspace.isPresenterOpenProvider, withShortcut, workspace.onTogglePresenter)
    // A command, not a toggle: Review Mode above already shows the mode with its radio mark.
    CommandItem(
        workspace,
        StudioActions.SwitchReviewEdit,
        enabled = workspace.onToggleReviewInspect != null,
        withShortcut = withShortcut,
    ) { workspace.onToggleReviewInspect?.invoke() }
    WindowToggleItem(workspace, StudioActions.ReviewPanel, workspace.isReviewPanelOpenProvider, withShortcut, workspace.reviewPanelToggle)
    Separator()
    sections.stageWindowItems(this)
    Separator()
    ToggleItem(
        workspace,
        StudioActions.ReducedMotion,
        actions.reducedMotion,
        withShortcut,
        actions.onToggleReducedMotion,
    )
    ToggleItem(
        workspace,
        StudioActions.PauseAmbientLoops,
        actions.ambientLoopsPaused,
        withShortcut,
        actions.onToggleAmbientLoopsPaused,
    )
    actions.onTogglePresentationWarmUp?.let { toggle ->
        CheckboxItem(
            text = "Warm Up Presentation in Background",
            checked = actions.presentationWarmUp,
            onCheckedChange = { toggle() },
        )
    }
}

@Composable
internal fun MenuScope.CommandItem(
    workspace: StudioWorkspaceController,
    action: JewelAction,
    text: String = action.title,
    enabled: Boolean = true,
    withShortcut: Boolean = true,
    onClick: () -> Unit,
) {
    Item(
        text = text,
        // A deck with nothing to show disables what needs a slide (StudioNoUsableDeck.allows).
        enabled = enabled && workspace.noUsableDeck.allows(action),
        shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
        onClick = { workspace.runCommand(action, StudioCommandGate.Origin.Menu, onClick) },
    )
}

/**
 * A toggle whose state another window also changes with its own key binding (the Presenter window
 * closes itself on `F2`). It sets the state the item asks for instead of flipping it, so the item
 * never undoes a change that the other window made a moment before.
 */
@Composable
private fun MenuScope.WindowToggleItem(
    workspace: StudioWorkspaceController,
    action: JewelAction,
    isOn: () -> Boolean,
    withShortcut: Boolean,
    onToggle: (() -> Unit)?,
) {
    CheckboxItem(
        text = action.title,
        checked = isOn(),
        enabled = onToggle != null && workspace.noUsableDeck.allows(action),
        shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
        onCheckedChange = { wanted ->
            workspace.runCommand(action, StudioCommandGate.Origin.Menu) {
                if (isOn() != wanted) onToggle?.invoke()
            }
        },
    )
}

@Composable
private fun MenuScope.ToggleItem(
    workspace: StudioWorkspaceController,
    action: JewelAction,
    checked: Boolean,
    withShortcut: Boolean,
    onToggle: () -> Unit,
) {
    CheckboxItem(
        text = action.title,
        checked = checked,
        enabled = workspace.noUsableDeck.allows(action),
        shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
        onCheckedChange = { workspace.runCommand(action, StudioCommandGate.Origin.Menu, onToggle) },
    )
}
