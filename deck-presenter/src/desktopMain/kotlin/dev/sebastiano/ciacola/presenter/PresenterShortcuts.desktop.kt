@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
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
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The presenter's show-mode keys on the Story window's stage, as keymap bindings: blackout (`B`,
 * `.`) and whiteout (`W`) curtains, restarting (`R`) and pausing (`P`) the slide's animated images,
 * and the quick slide jump (`⌘G` / `Ctrl+G`). While a curtain is down, any other unmodified key
 * only lifts it. `Esc` ([StudioActions.Cancel]) closes the quick slide jump, or else lifts the curtain.
 *
 * Bindings take part only while their subtree has focus: apply this at or above the Story
 * window's fallback focus target, before its `focusable()`.
 */
fun Modifier.presenterStageShortcutBindings(
    controller: PresenterController,
    keymap: StudioKeymap = StudioKeymap.Default,
): Modifier = composed {
    // Show mode already excludes a focused text field, a captured keyboard specimen and the jump dialog.
    val showMode = controller.isShowModeActive()
    val curtainDown = controller.curtain != StageCurtain.None
    this
        .shortcut(StudioActions.Blackout, enabled = showMode) { controller.toggleCurtain(StageCurtain.Blackout) }
        .shortcut(StudioActions.Whiteout, enabled = showMode) { controller.toggleCurtain(StageCurtain.Whiteout) }
        .shortcut(
            StudioActions.RestartClip,
            enabled = showMode,
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) { DeckClipControls.requestRestart() }
        .shortcut(
            StudioActions.ToggleClipPause,
            enabled = showMode,
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) { DeckClipControls.requestTogglePause() }
        .shortcut(
            StudioActions.JumpToSlide,
            enabled = !controller.isExternalTextInputActive && !controller.isOverviewOpen,
        ) { controller.openJumpDialog(JumpDialogHost.Story) }
        .claimKeyEvent(
            matcher = { event -> event.onlyLiftsCurtain(keymap) },
            enabled = curtainDown && showMode,
        ) { controller.clearCurtain() }
        .presenterCancelBindings(controller, enabled = true)
        .holdEscapeAfterJumpDialog(controller)
}

/**
 * After Esc closed the quick slide jump (a popup the window's keymap does not see), its repeats must
 * not walk on through the Escape chain: the first one is swallowed and latched until release. A
 * quick tap's release is not seen either, so the hold also ends after [EscapeHoldAfterPopupMillis].
 */
private fun Modifier.holdEscapeAfterJumpDialog(controller: PresenterController): Modifier = composed {
    val holding = controller.storyJumpClosedByEscape
    LaunchedEffect(holding) {
        if (holding) {
            delay(EscapeHoldAfterPopupMillis)
            controller.storyJumpClosedByEscape = false
        }
    }
    claimShortcut(EscapeStroke, enabled = holding, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
        controller.storyJumpClosedByEscape = false
    }
}

private val EscapeStroke = JewelKeySequence(JewelKeyStroke(Key.Escape))

/** Longer than the usual key-repeat delay, shorter than a deliberate second press. */
private const val EscapeHoldAfterPopupMillis = 1_000L

/**
 * `Esc`: lifts the curtain, and (the nearer binding) closes the quick slide jump. Once per press, so a
 * held Esc that lifted the curtain does not go on to open the Overview or leave Present.
 */
private fun Modifier.presenterCancelBindings(controller: PresenterController, enabled: Boolean): Modifier = this
    .shortcut(
        StudioActions.Cancel,
        enabled = enabled && controller.curtain != StageCurtain.None,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    ) { controller.clearCurtain() }
    .shortcut(
        StudioActions.Cancel,
        enabled = enabled && controller.jumpDialogOpen,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    ) { controller.closeJumpDialog() }

/**
 * The Presenter window's keys, as keymap bindings on its dashboard: build steps (`Page Down` /
 * `Page Up`, arrows, `Backspace`, and `Space` / `Enter` while no button has focus), curtains,
 * animated images (`P`, `Shift+R`), the talk timer (`T`, `R`), the quick slide jump, the notes
 * font size (`⌘-` / `⌘=`) and editing the notes (`N`). While a curtain is down, any other
 * unmodified key only lifts it. `Esc` closes the quick slide jump, or else lifts the curtain.
 *
 * [dashboardFocused] is whether the dashboard itself, not one of its buttons, holds focus: a focused
 * button keeps `Space` and `Enter`. The inline notes editor yields its keys with
 * `yieldShortcutsToEditor`. Apply this before the dashboard's `focusable()`.
 */
fun Modifier.presenterDashboardShortcutBindings(
    controller: PresenterController,
    scope: CoroutineScope,
    dashboardFocused: Boolean,
    keymap: StudioKeymap = StudioKeymap.Default,
): Modifier = composed {
    val free = !controller.jumpDialogOpen
    val showMode = free && controller.isShowModeActive()
    val curtainDown = controller.curtain != StageCurtain.None
    fun step(direction: AdvanceDirection) = controller.step(scope, direction)
    this
        .shortcut(StudioActions.NextStep, enabled = free) { step(AdvanceDirection.Forward) }
        .shortcut(StudioActions.PreviousStep, enabled = free) { step(AdvanceDirection.Backward) }
        .shortcut(StudioActions.Advance, enabled = free) { step(AdvanceDirection.Forward) }
        .shortcut(StudioActions.GoBack, enabled = free) { step(AdvanceDirection.Backward) }
        .shortcut(StudioActions.Continue, enabled = free && dashboardFocused) { step(AdvanceDirection.Forward) }
        .shortcut(StudioActions.Blackout, enabled = showMode) { controller.toggleCurtain(StageCurtain.Blackout) }
        .shortcut(StudioActions.Whiteout, enabled = showMode) { controller.toggleCurtain(StageCurtain.Whiteout) }
        .shortcut(
            StudioActions.ToggleClipPause,
            enabled = showMode,
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) { DeckClipControls.requestTogglePause() }
        .shortcut(
            StudioActions.PresenterRestartClip,
            enabled = showMode,
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) { DeckClipControls.requestRestart() }
        .shortcut(StudioActions.PresenterTimerToggle, enabled = free) { controller.timer.togglePlayPause() }
        .shortcut(StudioActions.PresenterTimerReset, enabled = free) { controller.timer.reset() }
        .shortcut(
            StudioActions.EditNotes,
            enabled = free && controller.canEditNotes && !controller.isExternalTextInputActive,
        ) { controller.beginEditingNotes() }
        .shortcut(StudioActions.JumpToSlide) { controller.openJumpDialog(JumpDialogHost.Presenter) }
        .shortcut(StudioActions.NotesFontSmaller) { controller.decreaseNotesFontSize() }
        .shortcut(StudioActions.NotesFontLarger) { controller.increaseNotesFontSize() }
        .claimKeyEvent(
            matcher = { event -> event.onlyLiftsCurtain(keymap) },
            enabled = curtainDown && free && !controller.isEditingNotes,
        ) { controller.clearCurtain() }
        // While typing notes, Esc belongs to the notes editor (it cancels the edit).
        .presenterCancelBindings(controller, enabled = !controller.isEditingNotes)
}

/**
 * Keys that, while a curtain is down, only lift it (as in PowerPoint and Keynote): an unmodified
 * key-down with no keymap action, or one whose action would also make no sense on a blank screen
 * (animated images, the timer, notes). Curtain keys keep toggling, navigation keys lift the curtain
 * and step, and every other command (`F5`, `F2`…) still runs.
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
    // Studio's stage authoring keys (C pins a comment, Delete removes elements) are off while
    // presenting, so their keys lift the curtain like any unbound key. Enter, Space, the arrows and
    // Backspace also step slides, which keeps them out.
    StudioActions.StageAuthoring.map { it.id }
