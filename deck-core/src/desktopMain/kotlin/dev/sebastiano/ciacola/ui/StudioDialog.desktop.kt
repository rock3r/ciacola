package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import java.awt.GraphicsEnvironment
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Text

/**
 * The Undo and Redo keys of a dialog whose edits go to the deck's undo stack. They are off while a
 * text field in the dialog has focus, so the field's own text undo wins. A text field in the Studio
 * window does not count: it keeps its focus while the modal dialog is open.
 */
class StudioDialogUndoRedo(
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
)

/**
 * `true` draws the Studio dialogs inline in the composition that opens them, not in a window
 * of their own. UI tests set it, so the dialog shares the test's semantics tree and focus.
 */
val LocalStudioDialogsDrawInline = staticCompositionLocalOf { false }

/**
 * A Studio dialog with a Close button or a [footer]: a modal [CiacolaDialogWindow] owned by the
 * Studio window, with [title] as its window title. It takes the keyboard when it opens: its first control gets focus, and `Tab`
 * stays inside it. `Esc` ([StudioActions.Cancel]), [toggleAction], the Close button and the window's
 * close button call [onClose]. When it closes, the Studio window gets the keyboard back where it was.
 *
 * With [LocalStudioDialogsDrawInline] set, with no window to own it, or in a headless JVM,
 * it draws inline, centred in the composition that opens it.
 *
 * [footer] replaces the Close button, for a dialog that ends with a choice such as Cancel and a
 * primary action. [onEscape] runs on `Esc` in place of [onClose], for a dialog whose first `Esc`
 * clears a filter (#513).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun StudioDialog(
    title: String,
    subtitle: String?,
    size: DpSize,
    testTag: String,
    closeTestTag: String,
    onClose: () -> Unit,
    toggleAction: JewelAction? = null,
    undoRedo: StudioDialogUndoRedo? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
    onEscape: () -> Unit = onClose,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable (Modifier) -> Unit = { modifier ->
        StudioDialogBody(subtitle, testTag, closeTestTag, onClose, onEscape, toggleAction, undoRedo, footer, modifier, content)
    }
    if (LocalStudioDialogsDrawInline.current || LocalAwtWindow.current == null || GraphicsEnvironment.isHeadless()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val colors = JewelTheme.globalColors
            // A shortcut host of its own, as in its window: the Studio window's bindings never run on its keys.
            StudioPopupShortcutRoot(Modifier.size(size)) {
                body(Modifier.fillMaxSize().background(colors.panelBackground).border(1.dp, colors.borders.normal))
            }
        }
        return
    }
    CiacolaDialogWindow(title = title, size = size, resizable = true, onCloseRequest = onClose) {
        // The dialog runs in its own window: its keys need a shortcut host of their own.
        StudioPopupShortcutRoot(modifier = Modifier.fillMaxSize()) {
            body(Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun StudioDialogBody(
    subtitle: String?,
    testTag: String,
    closeTestTag: String,
    onClose: () -> Unit,
    onEscape: () -> Unit,
    toggleAction: JewelAction?,
    undoRedo: StudioDialogUndoRedo?,
    footer: (@Composable RowScope.() -> Unit)?,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    // While `true`, the dialog itself can hold focus (see [ParkingFocusManager]).
    var parked by remember { mutableStateOf(false) }
    val outerFocusManager = LocalFocusManager.current
    val focusManager = remember(outerFocusManager) {
        ParkingFocusManager(outerFocusManager) {
            parked = true
            // The dialog reads `parked` in its focus properties: apply it before asking for focus.
            Snapshot.sendApplyNotifications()
            runCatching { focus.requestFocus() }
        }
    }
    // The first control takes focus once the dialog is laid out. It asks again for a few frames if
    // the window takes focus back while it opens.
    LaunchedEffect(focus) {
        var settled = 0
        for (frame in 0 until FOCUS_FRAMES) {
            withFrameNanos {}
            if (hasFocus) {
                if (++settled >= FOCUS_SETTLED_FRAMES) break
            } else {
                settled = 0
                runCatching { focus.requestFocus() }
            }
        }
    }
    // Text fields in the dialog register here, not only in the Studio window's tracker (see [StudioDialogUndoRedo]).
    val textInputs = rememberDialogTextInputTracker()
    val ownKeys = setOfNotNull(
        StudioActions.Cancel,
        toggleAction,
        StudioActions.Undo.takeIf { undoRedo != null },
        StudioActions.Redo.takeIf { undoRedo != null },
    )
    Column(
        modifier = modifier
            .testTag(testTag)
            // Like a modal dialog, it keeps every key from the Studio window's bindings (where it draws
            // inline), except its own: Esc and the toggle key close it once per press.
            .yieldShortcutsToEditor(except = ownKeys)
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = onEscape)
            .then(
                if (toggleAction == null) Modifier
                else Modifier.shortcut(toggleAction, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = onClose),
            )
            .then(
                if (undoRedo == null) Modifier
                else Modifier
                    .shortcut(StudioActions.Undo, enabled = !textInputs.hasFocusedTextInput) { undoRedo.onUndo() }
                    .shortcut(StudioActions.Redo, enabled = !textInputs.hasFocusedTextInput) { undoRedo.onRedo() },
            )
            .onFocusChanged {
                hasFocus = it.hasFocus
                // A control took focus again (Tab, a click): the dialog stops holding it.
                if (it.hasFocus && !it.isFocused) parked = false
            }
            .focusRequester(focus)
            // A focus group: focus enters its first control. Only while parked can it hold focus itself.
            .focusProperties { canFocus = parked }
            .focusTarget(),
    ) {
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        }
        CompositionLocalProvider(
            LocalFocusManager provides focusManager,
            LocalAuthoringTextInputTracker provides textInputs,
        ) {
            Column(modifier = Modifier.weight(1f).fillMaxWidth(), content = content)
        }
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (footer != null) {
                footer()
            } else {
                DefaultButton(onClick = onClose, modifier = Modifier.testTag(closeTestTag)) { Text("Close") }
            }
        }
    }
}

/**
 * A text-input tracker for a dialog's own fields. While one of them has focus, the Studio window's
 * tracker counts it too, so the rest of Studio still knows that text input is active.
 */
@Composable
private fun rememberDialogTextInputTracker(): AuthoringTextInputFocusTracker {
    val outer = LocalAuthoringTextInputTracker.current
    val tracker = remember { AuthoringTextInputFocusTracker() }
    val active = tracker.hasFocusedTextInput
    DisposableEffect(outer, active) {
        if (active) outer?.onFocusAcquired()
        onDispose { if (active) outer?.onFocusReleased() }
    }
    return tracker
}

/**
 * The focus manager of a Studio dialog's content. A field that leaves itself on `Esc` calls
 * [clearFocus]; in a dialog that would leave nothing focused, so the dialog's own keys (`Esc`, its
 * toggle key) would stop working. Instead, [park] moves focus to the dialog itself, and the next `Esc`
 * closes it. Outside dialogs, fields keep the window's own focus manager.
 */
private class ParkingFocusManager(
    private val delegate: FocusManager,
    private val park: () -> Unit,
) : FocusManager {
    override fun clearFocus(force: Boolean) = park()

    override fun moveFocus(focusDirection: FocusDirection): Boolean = delegate.moveFocus(focusDirection)
}

private const val FOCUS_FRAMES = 12
private const val FOCUS_SETTLED_FRAMES = 3
