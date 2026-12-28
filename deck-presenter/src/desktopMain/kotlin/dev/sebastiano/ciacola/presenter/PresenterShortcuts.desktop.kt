@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.document.DeckClipControls
import dev.sebastiano.ciacola.ui.shortcut.ObservedKeyClaim
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.observedKeyClaim
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * The presenter's show-mode keys on the Story window's stage, as keymap bindings: blackout (`B`,
 * `.`) and whiteout (`W`) curtains, restarting (`R`) and pausing (`P`) the slide's animated images,
 * and the quick slide jump (`⌘G` / `Ctrl+G`). While a curtain is down, any other unmodified key
 * only lifts it. `Esc` ([StudioActions.Cancel]) closes the quick slide jump, or else lifts the curtain.
 *
 * Each binding is a node that reads the controller's state itself, so a state change updates the
 * binding without recomposing the window that applies it.
 *
 * Bindings take part only while their subtree has focus: apply this at or above the Story
 * window's fallback focus target, before its `focusable()`.
 */
fun Modifier.presenterStageShortcutBindings(
    controller: PresenterController,
    keymap: StudioKeymap = StudioKeymap.Default,
): Modifier {
    val inputs = PresenterStageKeys(controller, keymap)
    return observedShortcuts(StageBindings, inputs)
        .observedKeyClaim(StageCurtainLift, inputs)
        .observedShortcuts(StageCancelBindings, inputs)
}

/** The inputs of [presenterStageShortcutBindings]; equal inputs keep the binding nodes as they are. */
private data class PresenterStageKeys(val controller: PresenterController, val keymap: StudioKeymap)

// Show mode already excludes a focused text field, a captured keyboard specimen and the jump dialog.
// Curtain and pause keys act once per press: a held key must not blink the curtain.
private val StageBindings: List<ObservedShortcut<PresenterStageKeys>> = listOf(
    ObservedShortcut(
        StudioActions.Blackout,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.controller.isShowModeActive() },
    ) { it.controller.toggleCurtain(StageCurtain.Blackout) },
    ObservedShortcut(
        StudioActions.Whiteout,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.controller.isShowModeActive() },
    ) { it.controller.toggleCurtain(StageCurtain.Whiteout) },
    ObservedShortcut(
        StudioActions.RestartClip,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.controller.isShowModeActive() },
    ) { DeckClipControls.requestRestart() },
    ObservedShortcut(
        StudioActions.ToggleClipPause,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.controller.isShowModeActive() },
    ) { DeckClipControls.requestTogglePause() },
    ObservedShortcut(
        StudioActions.JumpToSlide,
        enabled = { !it.controller.isExternalTextInputActive && !it.controller.isOverviewOpen },
    ) { it.controller.openJumpDialog(JumpDialogHost.Story) },
)

private val StageCurtainLift = ObservedKeyClaim<PresenterStageKeys>(
    enabled = { it.controller.curtain != StageCurtain.None && it.controller.isShowModeActive() },
    matches = { inputs, event -> event.onlyLiftsCurtain(inputs.keymap) },
    onKeyEvent = { inputs, _ -> inputs.controller.clearCurtain() },
)

private val StageCancelBindings: List<ObservedShortcut<PresenterStageKeys>> =
    presenterCancelBindings(controller = { it.controller }, enabled = { true })

/**
 * `Esc`: lifts the curtain, and (the nearer binding) closes the quick slide jump. Once per press, so a
 * held Esc that lifted the curtain does not go on to open the Overview or leave Present.
 */
private fun <I> presenterCancelBindings(
    controller: (I) -> PresenterController,
    enabled: (I) -> Boolean,
): List<ObservedShortcut<I>> = listOf(
    ObservedShortcut(
        StudioActions.Cancel,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { enabled(it) && controller(it).curtain != StageCurtain.None },
    ) { controller(it).clearCurtain() },
    ObservedShortcut(
        StudioActions.Cancel,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { enabled(it) && controller(it).jumpDialogOpen },
    ) { controller(it).closeJumpDialog() },
)

/**
 * The Presenter window's keys, as keymap bindings on its dashboard: build steps (`Page Down` /
 * `Page Up`, arrows, `Backspace`, and `Space` / `Enter` while no button has focus), curtains,
 * animated images (`P`, `Shift+R`), the talk timer (`T`, `R`), the quick slide jump, the notes
 * font size (`⌘-` / `⌘=`) and editing the notes (`N`). While a curtain is down, any other
 * unmodified key only lifts it. `Esc` closes the quick slide jump, or else lifts the curtain.
 *
 * [dashboardFocused] is whether the dashboard itself, not one of its buttons, holds focus: a focused
 * button keeps `Space` and `Enter`. The inline notes editor yields its keys with
 * `yieldShortcutsToEditor`. Each binding is a node that reads the controller's state itself.
 * Apply this before the dashboard's `focusable()`.
 */
fun Modifier.presenterDashboardShortcutBindings(
    controller: PresenterController,
    scope: CoroutineScope,
    dashboardFocused: Boolean,
    keymap: StudioKeymap = StudioKeymap.Default,
): Modifier {
    val inputs = PresenterDashboardKeys(controller, scope, dashboardFocused, keymap)
    return observedShortcuts(DashboardBindings, inputs)
        .observedKeyClaim(DashboardCurtainLift, inputs)
        // While typing notes, Esc belongs to the notes editor (it cancels the edit).
        .observedShortcuts(DashboardCancelBindings, inputs)
}

/** The inputs of [presenterDashboardShortcutBindings]; equal inputs keep the binding nodes as they are. */
private data class PresenterDashboardKeys(
    val controller: PresenterController,
    val scope: CoroutineScope,
    val dashboardFocused: Boolean,
    val keymap: StudioKeymap,
) {
    val free: Boolean get() = !controller.jumpDialogOpen
    val showMode: Boolean get() = free && controller.isShowModeActive()

    fun step(direction: AdvanceDirection) = controller.step(scope, direction)
}

private val DashboardBindings: List<ObservedShortcut<PresenterDashboardKeys>> = listOf(
    ObservedShortcut(StudioActions.NextStep, enabled = { it.free }) { it.step(AdvanceDirection.Forward) },
    ObservedShortcut(StudioActions.PreviousStep, enabled = { it.free }) { it.step(AdvanceDirection.Backward) },
    ObservedShortcut(StudioActions.Advance, enabled = { it.free }) { it.step(AdvanceDirection.Forward) },
    ObservedShortcut(StudioActions.GoBack, enabled = { it.free }) { it.step(AdvanceDirection.Backward) },
    ObservedShortcut(StudioActions.Continue, enabled = { it.free && it.dashboardFocused }) {
        it.step(AdvanceDirection.Forward)
    },
    ObservedShortcut(
        StudioActions.Blackout,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.showMode },
    ) { it.controller.toggleCurtain(StageCurtain.Blackout) },
    ObservedShortcut(
        StudioActions.Whiteout,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.showMode },
    ) { it.controller.toggleCurtain(StageCurtain.Whiteout) },
    ObservedShortcut(
        StudioActions.ToggleClipPause,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.showMode },
    ) { DeckClipControls.requestTogglePause() },
    ObservedShortcut(
        StudioActions.PresenterRestartClip,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.showMode },
    ) { DeckClipControls.requestRestart() },
    ObservedShortcut(
        StudioActions.PresenterTimerToggle,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.free },
    ) { it.controller.timer.togglePlayPause() },
    ObservedShortcut(StudioActions.PresenterTimerReset, enabled = { it.free }) { it.controller.timer.reset() },
    ObservedShortcut(
        StudioActions.EditNotes,
        // Never while the editor is open: beginning again would drop the draft.
        enabled = {
            it.free && it.controller.canEditNotes && !it.controller.isEditingNotes && !it.controller.isExternalTextInputActive
        },
    ) { it.controller.beginEditingNotes() },
    ObservedShortcut(StudioActions.JumpToSlide, enabled = { true }) {
        it.controller.openJumpDialog(JumpDialogHost.Presenter)
    },
    ObservedShortcut(StudioActions.NotesFontSmaller, enabled = { true }) { it.controller.decreaseNotesFontSize() },
    ObservedShortcut(StudioActions.NotesFontLarger, enabled = { true }) { it.controller.increaseNotesFontSize() },
)

private val DashboardCurtainLift = ObservedKeyClaim<PresenterDashboardKeys>(
    enabled = { it.controller.curtain != StageCurtain.None && it.free && !it.controller.isEditingNotes },
    matches = { inputs, event -> event.onlyLiftsCurtain(inputs.keymap) },
    onKeyEvent = { inputs, _ -> inputs.controller.clearCurtain() },
)

private val DashboardCancelBindings: List<ObservedShortcut<PresenterDashboardKeys>> =
    presenterCancelBindings(controller = { it.controller }, enabled = { !it.controller.isEditingNotes })

/**
 * Keys that, while a curtain is down, only lift it (as in PowerPoint and Keynote): an unmodified
 * key-down with no keymap action, or one whose action would also make no sense on a blank screen
 * (animated images, the timer, notes, the timeline's and Review's keys). Curtain keys keep toggling,
 * navigation keys lift the curtain and step, and every other command (`F5`, `F2`…) still runs.
 */
private fun KeyEvent.onlyLiftsCurtain(keymap: StudioKeymap): Boolean {
    if (type != KeyEventType.KeyDown) return false
    if (isCtrlPressed || isMetaPressed || isAltPressed || isShiftPressed) return false
    // Esc lifts the curtain through the Escape chain (StudioActions.Cancel).
    if (key == Key.Escape) return false
    val stroke = JewelKeyStroke.fromKeyDownOrNull(this) ?: return false
    return keymap.keymap.actionIdsFor(JewelKeySequence(stroke)).all { it in CurtainLiftingActions }
}

private val CurtainLiftingActions = setOf(
    StudioActions.RestartClip.id,
    StudioActions.ToggleClipPause.id,
    StudioActions.PresenterTimerToggle.id,
    StudioActions.PresenterTimerReset.id,
    StudioActions.EditNotes.id,
) +
    // Studio's stage authoring and panel keys (C pins a comment, Delete removes elements, K plays the
    // timeline) are off while presenting, so their keys lift the curtain like any unbound key. Enter,
    // Space, the arrows and Backspace also step slides, which keeps them out.
    (StudioActions.StageAuthoring + StudioActions.PanelKeys).map { it.id }
