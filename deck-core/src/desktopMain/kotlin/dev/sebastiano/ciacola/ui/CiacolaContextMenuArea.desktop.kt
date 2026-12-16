package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.typography

/** Entry in a structured Jewel context menu hosted by [CiacolaContextMenuArea]. */
sealed interface CiacolaContextMenuEntry {
    /** Selectable action row with an optional right-aligned host-OS [shortcutHint]. */
    data class Action(
        val label: String,
        val shortcutHint: String? = null,
        val enabled: Boolean = true,
        val testTag: String? = null,
        val onClick: () -> Unit,
    ) : CiacolaContextMenuEntry

    /** Horizontal section divider rendered via Jewel's `MenuScope.separator()`. */
    data object Divider : CiacolaContextMenuEntry
}

/** Joins non-empty action sections with [CiacolaContextMenuEntry.Divider], avoiding leading/trailing/double dividers. */
fun joinContextMenuSections(sections: List<List<CiacolaContextMenuEntry>>): List<CiacolaContextMenuEntry> = buildList {
    for (section in sections) {
        if (section.isEmpty()) continue
        if (isNotEmpty()) add(CiacolaContextMenuEntry.Divider)
        addAll(section)
    }
}

/**
 * Drop-in replacement for Compose's `ContextMenuArea` that opens the menu when the secondary
 * button is **released**, not when it is pressed.
 *
 * Studio windows render Jewel popups in native `JDialog`s. A focusable dialog popup dismisses
 * itself on any mouse release in its owner window outside the dialog, and a menu opened on press
 * sits right next to the pointer, so the release of the same right-click closed the menu again.
 * Opening on release leaves no pending release for the dialog to see.
 *
 * Trade-off: on macOS, where native context menus open on press, press-drag-release onto an item
 * no longer picks it; the menu appears on release and the item is chosen with a second click.
 */
@Composable
fun CiacolaContextMenuArea(
    items: () -> List<ContextMenuItem>,
    state: ContextMenuState = remember { ContextMenuState() },
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.contextMenuOpenOnRelease(state, enabled),
        propagateMinConstraints = true,
    ) {
        content()
        // Inside the detector box, like Compose's own ContextMenuArea: the menu is anchored to
        // this layout, so the local pointer position maps to the right spot on screen.
        LocalContextMenuRepresentation.current.Representation(state, items)
    }
}

/**
 * Structured overload of [CiacolaContextMenuArea] backed by stock Jewel [PopupMenu] and
 * [MenuScope], supporting section dividers ([CiacolaContextMenuEntry.Divider]) and right-aligned
 * muted shortcut hints ([CiacolaContextMenuEntry.Action.shortcutHint]).
 */
@JvmName("CiacolaContextMenuAreaStructured")
@Composable
fun CiacolaContextMenuArea(
    entries: () -> List<CiacolaContextMenuEntry>,
    state: ContextMenuState = remember { ContextMenuState() },
    enabled: Boolean = true,
    menuModifier: Modifier = Modifier.widthIn(min = 190.dp),
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.contextMenuOpenOnRelease(state, enabled),
        propagateMinConstraints = true,
    ) {
        content()
        CiacolaContextMenuPopup(entries, state, menuModifier)
    }
}

/**
 * The structured Jewel menu of [CiacolaContextMenuArea], shown while [state] is open, at the point
 * the state names (in the parent layout's coordinates). For a surface that decides itself when a
 * right-click opens its menu, such as a stage overlay that only takes clicks on its own handles: it
 * sets [state] to open on the secondary button's release, as [CiacolaContextMenuArea] does.
 */
@Composable
fun CiacolaContextMenuPopup(
    entries: () -> List<CiacolaContextMenuEntry>,
    state: ContextMenuState,
    menuModifier: Modifier = Modifier.widthIn(min = 190.dp),
) {
    val status = state.status
    if (status !is ContextMenuState.Status.Open) return
    val latestEntries by rememberUpdatedState(entries)
    val resolvedEntries by remember(status) {
        derivedStateOf { latestEntries() }
    }
    if (resolvedEntries.none { it is CiacolaContextMenuEntry.Action }) {
        SideEffect { state.status = ContextMenuState.Status.Closed }
        return
    }
    val anchorOffset = IntOffset(status.rect.center.x.roundToInt(), status.rect.center.y.roundToInt())
    // The stage menu is composed inside the slide, whose density is the scene's (2x), not
    // the window's. Jewel gives the popup the density of the place it is composed in.
    ProvideHostWindowDensity {
        val edgeMarginPx = with(LocalDensity.current) { 6.dp.roundToPx() }
        val positionProvider = remember(anchorOffset, edgeMarginPx) {
            ContextMenuPointerPositionProvider(anchorOffset, edgeMarginPx)
        }
        PopupMenu(
            onDismissRequest = {
                state.status = ContextMenuState.Status.Closed
                true
            },
            popupPositionProvider = positionProvider,
            modifier = menuModifier,
            popupProperties = PopupProperties(focusable = true),
        ) {
            renderStructuredEntries(
                entries = resolvedEntries,
                onClose = { state.status = ContextMenuState.Status.Closed },
            )
        }
    }
}

private class ContextMenuPointerPositionProvider(
    private val localOffset: IntOffset,
    private val edgeMarginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val desiredX = anchorBounds.left + localOffset.x
        val desiredY = anchorBounds.top + localOffset.y
        val availableX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val availableY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val minX = edgeMarginPx.coerceAtMost(availableX)
        val minY = edgeMarginPx.coerceAtMost(availableY)
        val maxX = (availableX - edgeMarginPx).coerceAtLeast(minX)
        val maxY = (availableY - edgeMarginPx).coerceAtLeast(minY)
        return IntOffset(
            x = desiredX.coerceIn(minX, maxX),
            y = desiredY.coerceIn(minY, maxY),
        )
    }
}

private fun MenuScope.renderStructuredEntries(
    entries: List<CiacolaContextMenuEntry>,
    onClose: () -> Unit,
) {
    for (entry in entries) {
        when (entry) {
            CiacolaContextMenuEntry.Divider -> separator()
            is CiacolaContextMenuEntry.Action -> selectableItem(
                selected = false,
                enabled = entry.enabled,
                keybinding = entry.shortcutHint?.takeIf { it.isNotBlank() }?.let { setOf(it) },
                onClick = {
                    onClose()
                    entry.onClick()
                },
            ) {
                Text(
                    text = entry.label,
                    style = JewelTheme.typography.regular,
                    modifier = if (entry.testTag != null) Modifier.testTag(entry.testTag) else Modifier,
                )
            }
        }
    }
}

private fun Modifier.contextMenuOpenOnRelease(state: ContextMenuState, enabled: Boolean): Modifier {
    // Like Compose's detector: inactive while this menu is already open.
    if (!enabled || state.status != ContextMenuState.Status.Closed) return this
    return pointerInput(state) {
        awaitEachGesture {
            val press = awaitPointerEvent()
            // A child that already handled the right-click (consumed it) keeps this menu closed.
            if (press.type != PointerEventType.Press || !press.buttons.isSecondaryPressed) return@awaitEachGesture
            if (press.changes.any { it.isConsumed }) return@awaitEachGesture
            val position = press.changes.first().position
            press.changes.forEach { it.consume() }
            while (true) {
                val event = awaitPointerEvent()
                if (event.buttons.isSecondaryPressed) continue
                // The secondary button is up: open only on a real release, never on a later event
                // after a release that was lost (window deactivated, pointer cancelled).
                if (event.type == PointerEventType.Release) {
                    event.changes.forEach { it.consume() }
                    state.status = ContextMenuState.Status.Open(Rect(position, 0f))
                }
                break
            }
        }
    }
}
