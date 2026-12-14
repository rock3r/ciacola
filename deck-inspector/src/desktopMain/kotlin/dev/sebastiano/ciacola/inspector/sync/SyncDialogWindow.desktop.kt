package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaDialogWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import java.awt.GraphicsEnvironment
import java.awt.Window
import javax.swing.RootPaneContainer
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer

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
 *
 * With a [footer], the dialog fits its height to its content, up to `size.height`. The content
 * scrolls when it is taller than that, and the footer (the action row) always stays visible below
 * it. Without a footer the dialog keeps [size], and [content] handles its own overflow.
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
    footer: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var fittedHeightPx by remember { mutableIntStateOf(0) }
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
            footer = footer,
            onFittedHeight = { fittedHeightPx = it },
            content = content,
        )
    }
    if (LocalSyncDialogsDrawInline.current || GraphicsEnvironment.isHeadless()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val colors = JewelTheme.globalColors
            val sizeModifier = if (footer != null) {
                Modifier.width(size.width).heightIn(max = size.height)
            } else {
                Modifier.size(size)
            }
            body(
                modifier
                    .then(sizeModifier)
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
        if (footer != null) {
            FitDialogWindowHeight(contentHeightPx = fittedHeightPx, maxHeight = size.height)
        }
        stacked()
    }
}

/**
 * Sets the height of the dialog window that composes this to [contentHeightPx] plus its title bar,
 * at most [maxHeight] and the height of its screen. The dialog stays centred where it was.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FitDialogWindowHeight(contentHeightPx: Int, maxHeight: Dp) {
    val window = LocalAwtWindow.current ?: return
    val density = LocalDensity.current.density
    LaunchedEffect(window, contentHeightPx, maxHeight, density) {
        if (contentHeightPx > 0) fitWindowHeight(window, contentHeightPx / density, maxHeight.value)
    }
}

/** AWT window units are the same user-space units as dp. */
internal fun fitWindowHeight(window: Window, contentHeight: Float, maxHeight: Float) {
    val contentPane = (window as? RootPaneContainer)?.contentPane ?: return
    val chrome = (window.height - contentPane.height).coerceAtLeast(0)
    val screen = window.graphicsConfiguration?.bounds
    val screenMax = screen?.height?.let { (it * 0.9f).roundToInt() } ?: Int.MAX_VALUE
    val target = minOf((contentHeight + chrome).roundToInt(), maxHeight.roundToInt() + chrome, screenMax)
    if (target == window.height) return
    var y = window.y - (target - window.height) / 2
    if (screen != null) y = y.coerceIn(screen.y, (screen.y + screen.height - target).coerceAtLeast(screen.y))
    window.setBounds(window.x, y, window.width, target)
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
    footer: (@Composable RowScope.() -> Unit)?,
    onFittedHeight: (Int) -> Unit,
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
        verticalArrangement = Arrangement.spacedBy(DialogSpacing),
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
        if (footer == null) {
            content()
        } else {
            val density = LocalDensity.current
            var contentHeightPx by remember { mutableIntStateOf(0) }
            var footerHeightPx by remember { mutableIntStateOf(0) }
            // The content scrolls when it is taller than the dialog can be. The footer is measured
            // first, so it always keeps its place below the content.
            VerticallyScrollableContainer(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                Column(
                    modifier = Modifier.fillMaxWidth().onSizeChanged { contentHeightPx = it.height },
                    verticalArrangement = Arrangement.spacedBy(DialogSpacing),
                    content = content,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().onSizeChanged { footerHeightPx = it.height },
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = footer,
            )
            if (contentHeightPx > 0 && footerHeightPx > 0) {
                // The focus anchor, the content and the footer, with the spacing between them.
                val fitted = contentHeightPx + footerHeightPx + with(density) { (padding * 2 + DialogSpacing * 2).roundToPx() }
                SideEffect { onFittedHeight(fitted) }
            }
        }
    }
}

private val DialogSpacing = 10.dp
