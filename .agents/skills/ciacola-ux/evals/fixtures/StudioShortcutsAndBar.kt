package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

val StudioMenuShortcuts = mapOf(
    "Edit" to KeyShortcut(Key.E, meta = true, shift = true),
    "Review" to KeyShortcut(Key.R, meta = true, shift = true),
    "Present" to KeyShortcut(Key.P, meta = true, shift = true),
)

val MenuItemLabels = listOf(
    "Deck Theme (F7)",
    "Issues (F8)",
)

@Composable
fun StudioTopToolbar(
    onUndo: () -> Unit,
    onOpenInspector: () -> Unit,
    onOpenPresenter: () -> Unit,
    onOpenOverflow: () -> Unit,
) {
    BoxWithConstraints {
        val compact = maxWidth < 840.dp
        val showInspectorAuto = maxWidth >= 900.dp
        Row {
            Text("Slide 2 · Build 1")
            Spacer(Modifier.width(4.dp))
            Tooltip(
                tooltip = {
                    Row {
                        Text("Undo ")
                        Text("⌘Z")
                    }
                },
            ) {
                IconActionButton(key = AllIconsKeys.Actions.Undo, contentDescription = "Undo", onClick = onUndo)
            }
            if (!compact) {
                IconActionButton(
                    key = AllIconsKeys.Actions.Execute,
                    contentDescription = "Presenter",
                    onClick = onOpenPresenter,
                )
                IconActionButton(
                    key = AllIconsKeys.General.MoreVertical,
                    contentDescription = "More",
                    onClick = onOpenOverflow,
                )
            }
        }
    }
}

fun handleWindowKey(
    event: KeyEvent,
    mode: String,
    hasSelectedElement: Boolean,
    onNudgeElement: (Key) -> Unit,
    onClearSelection: () -> Unit,
    onOpenOverview: () -> Unit,
): Boolean {
    return when (event.key) {
        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> {
            onNudgeElement(event.key)
            true
        }
        Key.Escape -> {
            if (mode == "Present") {
                onOpenOverview()
                true
            } else if (hasSelectedElement) {
                onClearSelection()
                true
            } else {
                onOpenOverview()
                true
            }
        }
        else -> false
    }
}
