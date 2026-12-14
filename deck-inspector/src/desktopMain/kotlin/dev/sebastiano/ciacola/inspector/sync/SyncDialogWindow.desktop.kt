package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaDialogWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import java.awt.GraphicsEnvironment
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme

/**
 * When `true`, the recovery picker and the close guard draw inside the window that composes them,
 * with no native dialog window. UI tests set it, because a test reads only the nodes of its own
 * window. Studio always shows them in native dialog windows.
 */
val LocalSyncDialogsDrawInline = staticCompositionLocalOf { false }

/**
 * A modal sync dialog. In Studio it is a native [CiacolaDialogWindow] owned by the window that
 * composes it: the dialog blocks input to that window, takes the keyboard, and keeps `Tab` inside
 * itself. `Esc` and the window's close button call [onDismissRequest] while [dismissEnabled] is
 * `true`. When it closes, the owner window gets the keyboard back.
 *
 * [stacked] is composed in the dialog's own window, so a second dialog opened from it (the close
 * guard over the recovery picker) is owned by this dialog and opens on top of it.
 */
@Composable
internal fun SyncDialog(
    title: String,
    size: DpSize,
    testTag: String,
    onDismissRequest: () -> Unit,
    initialFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    resizable: Boolean = false,
    isTopModal: Boolean = true,
    dismissEnabled: Boolean = true,
    isBusy: Boolean = false,
    onFocusWrapExit: (FocusDirection) -> Unit = {},
    stacked: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable (Modifier) -> Unit = { bodyModifier ->
        SyncDialogBody(
            testTag = testTag,
            modifier = bodyModifier,
            padding = padding,
            isTopModal = isTopModal,
            dismissEnabled = dismissEnabled,
            isBusy = isBusy,
            onDismissRequest = onDismissRequest,
            initialFocusRequester = initialFocusRequester,
            onFocusWrapExit = onFocusWrapExit,
            content = content,
        )
    }
    if (LocalSyncDialogsDrawInline.current || GraphicsEnvironment.isHeadless()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val colors = JewelTheme.globalColors
            body(
                modifier
                    .size(size)
                    .background(colors.panelBackground)
                    .border(1.dp, colors.borders.normal),
            )
            stacked()
        }
        return
    }
    CiacolaDialogWindow(
        title = title,
        size = size,
        resizable = resizable,
        onCloseRequest = { if (dismissEnabled) onDismissRequest() },
    ) {
        // The dialog runs in its own window: its keys need a shortcut host of their own.
        StudioPopupShortcutRoot(modifier = Modifier.fillMaxSize()) {
            body(modifier.fillMaxSize())
        }
        stacked()
    }
}

@Composable
private fun SyncDialogBody(
    testTag: String,
    modifier: Modifier,
    padding: Dp,
    isTopModal: Boolean,
    dismissEnabled: Boolean,
    isBusy: Boolean,
    onDismissRequest: () -> Unit,
    initialFocusRequester: FocusRequester,
    onFocusWrapExit: (FocusDirection) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val busyFocusRequester = remember { FocusRequester() }

    SideEffect {
        if (isTopModal && isBusy) {
            runCatching { busyFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(isTopModal, isBusy) {
        if (isTopModal) {
            if (isBusy) {
                runCatching { busyFocusRequester.requestFocus() }
            } else {
                runCatching { initialFocusRequester.requestFocus() }
            }
        }
    }

    Column(
        modifier = modifier
            .testTag(testTag)
            // Esc dismisses the dialog when it can be dismissed, once per press, and never reaches the
            // window below.
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                if (dismissEnabled) onDismissRequest()
            }
            .focusProperties {
                onExit = {
                    if (isTopModal) {
                        if (isBusy) {
                            runCatching { busyFocusRequester.requestFocus() }
                            cancelFocusChange()
                        } else if (
                            requestedFocusDirection == FocusDirection.Next ||
                            requestedFocusDirection == FocusDirection.Previous
                        ) {
                            onFocusWrapExit(requestedFocusDirection)
                            cancelFocusChange()
                        }
                    }
                }
            }
            .focusGroup()
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // A focus anchor with no size. It is focusable only while busy, so focus stays in the dialog
        // while its buttons are disabled.
        Box(
            modifier = Modifier
                .size(0.dp)
                .focusRequester(busyFocusRequester)
                .focusProperties { canFocus = isBusy }
                .focusable(),
        )
        content()
    }
}
